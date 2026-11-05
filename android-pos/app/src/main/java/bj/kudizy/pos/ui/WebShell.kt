package bj.kudizy.pos.ui

import android.annotation.SuppressLint
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader

/**
 * Full-screen WebView hosting the till.
 * - Android back goes to the previous page of the till instead of closing the app.
 * - A failed page load shows [OfflineScreen] with a retry button.
 *
 * @param onWebViewCreated called once, before the first load (install the bridge there).
 */
@SuppressLint("SetJavaScriptEnabled") // The till is a JavaScript app.
@Composable
fun WebShell(
    startUrl: String,
    assetLoader: WebViewAssetLoader,
    onWebViewCreated: (WebView) -> Unit,
    modifier: Modifier = Modifier,
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    var loadFailed by remember { mutableStateOf(false) }

    BackHandler(enabled = canGoBack) { webView?.goBack() }

    Box(modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest,
                        ): WebResourceResponse? = assetLoader.shouldInterceptRequest(request.url)

                        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                            canGoBack = view.canGoBack()
                        }

                        override fun onReceivedError(
                            view: WebView,
                            request: WebResourceRequest,
                            error: WebResourceError,
                        ) {
                            // Only the page itself matters; a missing image must not hide the till.
                            if (request.isForMainFrame) loadFailed = true
                        }
                    }
                    onWebViewCreated(this)
                    loadUrl(startUrl)
                    webView = this
                }
            },
        )
        if (loadFailed) {
            OfflineScreen(onRetry = {
                loadFailed = false
                webView?.reload()
            })
        }
    }
}
