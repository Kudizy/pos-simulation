package bj.kudizy.pos.bridge

import android.util.Log
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import bj.kudizy.pos.bridge.BridgeProtocol.Method
import bj.kudizy.pos.printing.PrintQueue
import bj.kudizy.pos.printing.PrinterService
import bj.kudizy.pos.printing.bluetooth.BluetoothPrinterScanner
import bj.kudizy.pos.printing.model.PrintOutcome
import bj.kudizy.pos.printing.model.PrinterException
import bj.kudizy.pos.printing.model.StatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Connects the till (web page) to the printing layer.
 *
 * Uses `addWebMessageListener` rather than `addJavascriptInterface`:
 * - messages are asynchronous, so the page never freezes during a search or a print;
 * - only pages from [allowedOrigins] get the `KudizyPrint` object (a third-party page
 *   loaded by mistake cannot print).
 *
 * @param scope a main-thread scope tied to the screen; `JavaScriptReplyProxy` must be
 *   used on the main thread.
 */
class PrintBridge(
    private val service: PrinterService,
    private val scanner: BluetoothPrinterScanner,
    private val queue: PrintQueue,
    private val prompts: HostPrompts,
    private val scope: CoroutineScope,
) {
    /** Reply channel of the current page, reused to push status events. */
    private var pageChannel: JavaScriptReplyProxy? = null

    /** Installs `window.KudizyPrint` in [webView]. Returns false if the WebView is too old. */
    fun attach(webView: WebView, allowedOrigins: Set<String>): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            Log.e(TAG, "WebView too old for addWebMessageListener: update Android System WebView")
            return false
        }
        WebViewCompat.addWebMessageListener(webView, BridgeProtocol.JS_OBJECT_NAME, allowedOrigins) { _, message, _, isMainFrame, reply ->
            if (!isMainFrame) return@addWebMessageListener // iframes are never trusted
            pageChannel = reply
            scope.launch { reply.postMessage(handle(message.data.orEmpty())) }
        }
        pushStatusEvents()
        return true
    }

    /** Forwards printer and Bluetooth changes to the page so it updates without polling. */
    private fun pushStatusEvents() {
        scope.launch {
            queue.printerStatus.filterNotNull().collect { push(it) }
        }
        scope.launch {
            // Bluetooth switched from the phone settings: send the full status so the page
            // also updates its Bluetooth line, not only the main state.
            scanner.enabledChanges().collect {
                pageChannel?.postMessage(BridgeProtocol.statusEvent(service.status()))
            }
        }
    }

    private fun push(code: StatusCode) {
        pageChannel?.postMessage(BridgeProtocol.statusEvent(code))
    }

    /** Runs one request and returns the JSON response. Never throws. */
    private suspend fun handle(raw: String): String {
        var id: Any? = null
        return try {
            val request = BridgeProtocol.parseRequest(raw)
            id = request.id
            when (request.method) {
                Method.STATUS -> BridgeProtocol.success(id, BridgeProtocol.toJson(service.status()))
                Method.REQUEST_PERMISSION ->
                    BridgeProtocol.success(id, JSONObject().put("granted", prompts.requestBluetoothPermissions()))
                Method.ENABLE_BLUETOOTH ->
                    BridgeProtocol.success(id, JSONObject().put("enabled", prompts.requestEnableBluetooth()))
                Method.LIST_PRINTERS -> {
                    val list = service.listPrinters(discover = request.params.optBoolean("discover", false))
                    BridgeProtocol.success(id, BridgeProtocol.toJson(list))
                }
                Method.SELECT_PRINTER -> {
                    val status = service.selectPrinter(BridgeProtocol.printerConfigFrom(request.params))
                    BridgeProtocol.success(id, BridgeProtocol.toJson(status))
                }
                Method.PRINT -> print(id, request.params)
                else -> BridgeProtocol.failure(id, StatusCode.INVALID_REQUEST)
            }
        } catch (e: PrinterException) {
            BridgeProtocol.failure(id, e.code)
        } catch (e: Exception) {
            Log.e(TAG, "Bridge request failed", e)
            BridgeProtocol.failure(id, StatusCode.PRINT_FAILED)
        }
    }

    private suspend fun print(id: Any?, params: JSONObject): String {
        val jobId = JSONObject().put("job_id", params.optString("job_id"))
        return when (val outcome = service.print(TicketParser.parse(params))) {
            is PrintOutcome.Printed -> BridgeProtocol.success(id, jobId.put("duplicate", outcome.duplicate))
            is PrintOutcome.Failed -> BridgeProtocol.failure(id, outcome.code, jobId)
        }
    }

    private companion object {
        const val TAG = "PrintBridge"
    }
}
