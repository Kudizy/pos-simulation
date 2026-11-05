package bj.kudizy.pos.ui

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewAssetLoader
import bj.kudizy.pos.KudizyPosApp
import bj.kudizy.pos.bridge.HostPrompts
import bj.kudizy.pos.bridge.PrintBridge
import bj.kudizy.pos.ui.theme.KudizyPOSTheme
import kotlinx.coroutines.CompletableDeferred

/**
 * Single screen of the app: the till in a WebView, plus the system dialogs (permissions,
 * Bluetooth activation) the bridge may need.
 */
class MainActivity : ComponentActivity(), HostPrompts {

    private val container get() = (application as KudizyPosApp).container

    private var pendingPermission: CompletableDeferred<Boolean>? = null
    private var pendingEnable: CompletableDeferred<Boolean>? = null

    // Launchers must be registered before the Activity is started, hence fields.
    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            pendingPermission?.complete(result.values.all { it })
        }

    private val enableBluetoothLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            pendingEnable?.complete(container.scanner.isEnabled)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Lets chrome://inspect debug the page on debug builds only.
        WebView.setWebContentsDebuggingEnabled(applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        val bridge = PrintBridge(
            service = container.printerService,
            scanner = container.scanner,
            queue = container.printQueue,
            prompts = this,
            scope = lifecycleScope,
        )

        setContent {
            KudizyPOSTheme {
                WebShell(
                    startUrl = WebConfig.START_URL,
                    assetLoader = assetLoader,
                    onWebViewCreated = { bridge.attach(it, WebConfig.BRIDGE_ORIGINS) },
                    modifier = Modifier.fillMaxSize().safeDrawingPadding(),
                )
            }
        }
    }

    override suspend fun requestBluetoothPermissions(): Boolean {
        val scanner = container.scanner
        if (scanner.hasPermissions()) return true
        val result = CompletableDeferred<Boolean>().also { pendingPermission = it }
        permissionLauncher.launch(scanner.requiredPermissions)
        return result.await()
    }

    override suspend fun requestEnableBluetooth(): Boolean {
        val scanner = container.scanner
        if (scanner.isEnabled) return true
        // The system dialog itself requires BLUETOOTH_CONNECT on Android 12+.
        if (!scanner.isAvailable || !scanner.hasConnectPermission()) return false
        val result = CompletableDeferred<Boolean>().also { pendingEnable = it }
        enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        return result.await()
    }
}
