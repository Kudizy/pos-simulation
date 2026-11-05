package bj.kudizy.pos.ui

/** What the WebView loads, and which pages may use the printer bridge. */
object WebConfig {

    /** Virtual host serving the APK assets over https (see WebViewAssetLoader). */
    const val ASSETS_ORIGIN = "https://appassets.androidplatform.net"

    /**
     * Page opened at launch. Test phase: the print test page bundled in the APK (works
     * offline). Later: the till URL.
     */
    const val START_URL = "$ASSETS_ORIGIN/assets/print-test/index.html"

    /** Only these origins get `window.KudizyPrint`. Add the till origin when it is hosted. */
    val BRIDGE_ORIGINS = setOf(ASSETS_ORIGIN, "https://kudizy.github.io")
}
