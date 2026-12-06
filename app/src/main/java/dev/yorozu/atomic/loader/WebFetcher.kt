package dev.yorozu.atomic.loader

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener
import dev.yorozu.atomic.log.AppLog

/**
 * Descarga una página con un WebView invisible, para sitios que OkHttp no puede leer:
 * Cloudflare ("Just a moment...", 403/503) o apps de una sola página (React/Vue) cuyo HTML
 * llega vacío y se arma con JavaScript. Devuelve el DOM ya renderizado.
 */
object WebFetcher {
    private var app: Context? = null
    private val lock = Mutex()
    private var view: WebView? = null

    fun init(context: Context) { app = context.applicationContext }

    @SuppressLint("SetJavaScriptEnabled")
    private fun webView(): WebView = view ?: WebView(app!!).also { wv ->
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.settings.userAgentString = Http.userAgent
        wv.settings.blockNetworkImage = true
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        wv.webViewClient = WebViewClient()
        view = wv
    }

    private suspend fun eval(wv: WebView, js: String): String = kotlin.coroutines.suspendCoroutine { c ->
        wv.evaluateJavascript(js) { raw ->
            val s = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
            c.resumeWith(Result.success(s))
        }
    }

    /**
     * @param ready selector CSS que indica que el contenido ya cargó (opcional).
     */
    suspend fun render(url: String, ready: String? = null, timeoutMs: Long = 25_000): String = lock.withLock {
        withContext(Dispatchers.Main) {
            val wv = webView()
            val t0 = System.currentTimeMillis()
            var sawCf = false
            AppLog.i("WebFetcher", "Render invisible: $url" + (ready?.let { " (esperando $it)" } ?: ""))
            wv.loadUrl(url)
            var html = ""
            withTimeoutOrNull(timeoutMs) {
                var stable = 0
                var lastLen = -1
                while (true) {
                    delay(700)
                    val state = eval(wv, """
                        (function(){
                          var t = document.title || '';
                          var cf = /just a moment|un momento|checking your browser|attention required/i.test(t) || !!document.querySelector('#challenge-form, #cf-challenge-running');
                          var ok = ${if (ready != null) "!!document.querySelector(" + org.json.JSONObject.quote(ready) + ")" else "true"};
                          return (cf ? 'cf' : (ok ? 'ok' : 'wait')) + '|' + (document.body ? document.body.innerHTML.length : 0) + '|' + document.readyState;
                        })()
                    """.trimIndent())
                    val parts = state.split('|')
                    if (parts.firstOrNull() == "cf") { if (!sawCf) AppLog.d("WebFetcher", "Cloudflare: esperando el reto"); sawCf = true; stable = 0; continue }
                    val len = parts.getOrNull(1)?.toIntOrNull() ?: 0
                    // el contenido deja de crecer: la app ya pintó
                    if (parts.getOrNull(2) == "complete" && len > 0 && len == lastLen) stable++ else stable = 0
                    lastLen = len
                    if ((parts.firstOrNull() == "ok" && stable >= 2) || stable >= 4) break
                }
            }
            html = eval(wv, "document.documentElement.outerHTML")
            AppLog.i("WebFetcher", "Render listo: ${html.length} car. en ${System.currentTimeMillis() - t0} ms" + (if (sawCf) " (pasó Cloudflare)" else ""))
            CookieManager.getInstance().flush()
            html
        }
    }

    /** true si el HTML es un muro de Cloudflare o el cascarón vacío de una app JavaScript. */
    fun needsBrowser(html: String): Boolean {
        val head = html.take(4000).lowercase()
        if ("just a moment" in head || "cf-challenge" in head || "challenge-platform" in html) return true
        val body = html.substringAfter("<body", "").lowercase()
        val text = Regex("<script[\\s\\S]*?</script>|<style[\\s\\S]*?</style>|<[^>]+>").replace(body, " ")
        return text.trim().length < 200 && ("id=\"root\"" in body || "id=\"app\"" in body || "id=\"__next\"" in body || "<script" in body)
    }
}
