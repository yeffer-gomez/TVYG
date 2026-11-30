package com.example.tvyg.extract

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

/**
 * Fallback de [HttpExtractor] para embeds protegidos con JavaScript.
 *
 * Páginas como Streamwish/Vidhide (y sus mirrors vibuxer.com, callistanise.com)
 * no traen el `.m3u8` en el HTML en bruto: lo descifran en tiempo de ejecución,
 * así que un GET + regex no llega al stream. Este extractor crea un [WebView]
 * off-screen, deja que la página ejecute su JS y captura la URL `.m3u8` real
 * interceptando las peticiones de recursos y sondeando el elemento `<video>`.
 * Solo debe usarse cuando el extractor HTTP devuelve null.
 */
object WebViewExtractor {

    private const val POLL_INTERVAL_MS = 700L

    /**
     * Carga [url] en un [WebView] y devuelve la primera URL `.m3u8` que el embed
     * resuelve, o null si no se consiguió antes de [timeoutMs].
     */
    suspend fun m3u8(
        context: Context,
        url: String,
        timeoutMs: Long = 15000L
    ): String? = withContext(Dispatchers.Main) {
        val captured = AtomicReference<String?>(null)

        val webView = WebView(context)
        webView.setBackgroundColor(Color.TRANSPARENT)
        val settings: WebSettings = webView.settings
        settings.javaScriptEnabled = true
        settings.javaScriptCanOpenWindowsAutomatically = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                capture(request?.url?.toString())
                return null
            }

            @Deprecated("Deprecated in Java")
            override fun shouldInterceptRequest(view: WebView?, requestUrl: String?): WebResourceResponse? {
                capture(requestUrl)
                return null
            }

            override fun onPageFinished(view: WebView?, pageUrl: String?) {
                probeSource(webView, captured)
            }

            private fun capture(candidate: String?) {
                if (candidate != null && isDesired(candidate)) {
                    captured.compareAndSet(null, sanitize(candidate))
                }
            }
        }

        webView.loadUrl(url)

        val deadline = System.currentTimeMillis() + timeoutMs
        val result = withTimeoutOrNull(timeoutMs) {
            while (captured.get() == null && System.currentTimeMillis() < deadline) {
                probeSource(webView, captured)
                delay(POLL_INTERVAL_MS)
            }
            captured.get()
        }

        webView.stopLoading()
        webView.destroy()
        result
    }

    /** Sonda el elemento `<video>` de la página por si ya expone el `.m3u8`. */
    private fun probeSource(webView: WebView, captured: AtomicReference<String?>) {
        if (captured.get() != null) return
        val js = "try{" +
            "(document.querySelector('video') && " +
            "(document.querySelector('video').currentSrc || document.querySelector('video').src)) " +
            "|| ''}catch(e){''}"
        webView.evaluateJavascript(js) { value ->
            val candidate = value.trim().trim('"')
            if (candidate.isNotBlank() && isDesired(candidate)) {
                captured.compareAndSet(null, sanitize(candidate))
            }
        }
    }

    private fun isDesired(url: String): Boolean = url.lowercase().contains(".m3u8")

    private fun sanitize(raw: String): String {
        val hash = raw.indexOf('#')
        return if (hash >= 0) raw.substring(0, hash) else raw
    }
}
