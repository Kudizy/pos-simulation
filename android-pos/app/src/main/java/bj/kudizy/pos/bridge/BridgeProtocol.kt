package bj.kudizy.pos.bridge

import bj.kudizy.pos.printing.escpos.CodePage
import bj.kudizy.pos.printing.model.BluetoothPrinter
import bj.kudizy.pos.printing.model.PrinterConfig
import bj.kudizy.pos.printing.model.PrinterException
import bj.kudizy.pos.printing.model.PrinterList
import bj.kudizy.pos.printing.model.PrinterStatus
import bj.kudizy.pos.printing.model.StatusCode
import bj.kudizy.pos.printing.model.TransportType
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Wire format of the bridge (documented in BRIDGE.md). Keeps every JSON name in one
 * place so the contract with the till is easy to review and evolve.
 *
 * Request:  `{ id, method, params }`
 * Response: `{ id, ok: true, ...result }` or `{ id, ok: false, error: CODE, message }`
 * Event:    `{ event: "status", state, message }` (pushed without request)
 */
internal object BridgeProtocol {

    /** Name of the JavaScript object injected in the page: `window.KudizyPrint`. */
    const val JS_OBJECT_NAME = "KudizyPrint"

    object Method {
        const val STATUS = "status"
        const val REQUEST_PERMISSION = "requestPermission"
        const val ENABLE_BLUETOOTH = "enableBluetooth"
        const val LIST_PRINTERS = "listPrinters"
        const val SELECT_PRINTER = "selectPrinter"
        const val PRINT = "print"
    }

    class Request(val id: Any?, val method: String, val params: JSONObject)

    fun parseRequest(raw: String): Request = try {
        val json = JSONObject(raw)
        Request(
            id = json.opt("id"),
            method = json.getString("method"),
            params = json.optJSONObject("params") ?: JSONObject(),
        )
    } catch (e: JSONException) {
        throw PrinterException(StatusCode.INVALID_REQUEST, e)
    }

    fun success(id: Any?, result: JSONObject = JSONObject()): String =
        result.put("id", id ?: JSONObject.NULL).put("ok", true).toString()

    fun failure(id: Any?, code: StatusCode, extra: JSONObject = JSONObject()): String =
        extra.put("id", id ?: JSONObject.NULL)
            .put("ok", false)
            .put("error", code.name)
            .put("message", code.message)
            .toString()

    fun statusEvent(code: StatusCode): String =
        JSONObject().put("event", "status").put("state", code.name).put("message", code.message).toString()

    /** Full status event (Bluetooth, permission, printer), same fields as the `status` reply. */
    fun statusEvent(status: PrinterStatus): String = toJson(status).put("event", "status").toString()

    fun toJson(status: PrinterStatus): JSONObject = JSONObject()
        .put("state", status.code.name)
        .put("message", status.code.message)
        .put(
            "bluetooth",
            JSONObject()
                .put("available", status.bluetoothAvailable)
                .put("enabled", status.bluetoothEnabled)
                .put("permission", status.permissionGranted),
        )
        .put("printer", status.printer?.let(::toJson) ?: JSONObject.NULL)

    fun toJson(list: PrinterList): JSONObject = JSONObject()
        .put("paired", toJson(list.paired))
        .put("found", toJson(list.found))

    private fun toJson(printers: List<BluetoothPrinter>) = JSONArray().apply {
        printers.forEach {
            put(JSONObject().put("name", it.name).put("address", it.address).put("transport", it.transport.wireName))
        }
    }

    private fun toJson(config: PrinterConfig): JSONObject = JSONObject()
        .put("name", config.name)
        .put("address", config.address)
        .put("transport", config.transport.wireName)
        .put("codepage", config.codePage.name)
        .put("codepage_number", config.codePageNumber)

    /** `{ address, transport: "bt" | "ble" | "tcp", name?, codepage?, codepage_number? }` */
    fun printerConfigFrom(params: JSONObject): PrinterConfig {
        val address = params.optString("address").trim()
        val transport = TransportType.fromWire(params.optString("transport", TransportType.BLUETOOTH.wireName))
        val codePage = CodePage.entries.firstOrNull { it.name == params.optString("codepage") } ?: CodePage.PC858
        if (address.isEmpty() || transport == null) throw PrinterException(StatusCode.INVALID_REQUEST)
        return PrinterConfig(
            address = address,
            name = params.optString("name").ifBlank { address },
            transport = transport,
            codePage = codePage,
            codePageNumber = params.optInt("codepage_number", codePage.defaultEscPosNumber).coerceIn(0, 255),
        )
    }
}
