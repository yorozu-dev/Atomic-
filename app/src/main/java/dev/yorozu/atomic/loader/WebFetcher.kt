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
        // sin tamaño, un WebView suelto no calcula layout: se le da el de la pantalla (diseño móvil)
        val dm = app!!.resources.displayMetrics
        wv.measure(android.view.View.MeasureSpec.makeMeasureSpec(dm.widthPixels, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(dm.heightPixels, android.view.View.MeasureSpec.EXACTLY))
        wv.layout(0, 0, dm.widthPixels, dm.heightPixels)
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
        withContext(Dispatchers.Main) { load(url, ready, timeoutMs) }
    }

    /** Carga y espera a que la página se estabilice; devuelve el HTML. Llamar dentro del lock y en Main. */
    private suspend fun load(url: String, ready: String? = null, timeoutMs: Long = 25_000): String {
        run {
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
            return html
        }
    }

    /** Carga la página y corre un script que devuelve un texto (ej. el JSON del diseño). */
    suspend fun runScript(url: String, script: String, ready: String? = null): String = lock.withLock {
        withContext(Dispatchers.Main) {
            load(url, ready)
            eval(webView(), script)
        }
    }

    /**
     * Búsqueda como un humano: abre la página, muestra el buscador si está oculto, escribe la
     * consulta y espera los resultados instantáneos (o pulsa Enter). Devuelve el HTML con los
     * enlaces que ya estaban marcados con data-atomic-old, para quedarse solo con los nuevos,
     * y la URL final (si navegó a una página de resultados, eso es un endpoint).
     */
    suspend fun typeSearch(url: String, input: String, trigger: String?, query: String): Pair<String, String> = lock.withLock {
        withContext(Dispatchers.Main) {
            val wv = webView()
            if (wv.url?.substringBefore('#') != url.substringBefore('#')) load(url) else delay(300)
            val q = org.json.JSONObject.quote(query)
            val res = eval(wv, """
                (function(){
                  document.querySelectorAll('a[href]').forEach(function(a){ a.setAttribute('data-atomic-old','1'); });
                  var inp = document.querySelector(${org.json.JSONObject.quote(input)});
                  var vis = inp && inp.offsetParent !== null;
                  if (!vis) { var t = ${trigger?.let { org.json.JSONObject.quote(it) } ?: "null"}; var b = t && document.querySelector(t); if (b) b.click(); }
                  return inp ? 'ok' : 'noinput';
                })()
            """.trimIndent())
            AppLog.d("WebFetcher", "Buscador ($input): $res")
            delay(500)
            eval(wv, """
                (function(){
                  var inp = document.querySelector(${org.json.JSONObject.quote(input)}) || document.querySelector('input[type=search], input[name=q], input[name=s]');
                  if (!inp) return 'noinput';
                  inp.focus();
                  var set = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
                  set.call(inp, $q);
                  ['input','keyup','change'].forEach(function(t){ inp.dispatchEvent(new Event(t, {bubbles:true})); });
                  return 'typed';
                })()
            """.trimIndent())
            // resultados instantáneos: se espera a que aparezcan enlaces nuevos
            var fresh = 0
            for (i in 0 until 12) {
                delay(500)
                fresh = eval(wv, "String(document.querySelectorAll('a[href]:not([data-atomic-old])').length)").toIntOrNull() ?: 0
                if (fresh >= 2 && i >= 2) break
            }
            if (fresh < 2) {
                AppLog.d("WebFetcher", "Sin resultados instantáneos; se pulsa Enter")
                eval(wv, """
                    (function(){
                      var inp = document.querySelector(${org.json.JSONObject.quote(input)}) || document.querySelector('input[type=search], input[name=q], input[name=s]');
                      if (!inp) return '';
                      ['keydown','keypress','keyup'].forEach(function(t){ inp.dispatchEvent(new KeyboardEvent(t, {key:'Enter', code:'Enter', keyCode:13, which:13, bubbles:true})); });
                      if (inp.form) { if (inp.form.requestSubmit) inp.form.requestSubmit(); else inp.form.submit(); }
                      return '';
                    })()
                """.trimIndent())
                delay(800)
                // si navegó, se espera a que la nueva página cargue
                var stable = 0; var last = -1
                for (i in 0 until 20) {
                    delay(600)
                    val len = eval(wv, "String(document.body ? document.body.innerHTML.length : 0)").toIntOrNull() ?: 0
                    if (len == last && len > 0) stable++ else stable = 0
                    last = len
                    if (stable >= 2) break
                }
            }
            val html = eval(wv, "document.documentElement.outerHTML")
            val finalUrl = eval(wv, "location.href")
            AppLog.i("WebFetcher", "Búsqueda escrita \"$query\" en $url → $finalUrl ($fresh enlaces nuevos)")
            html to finalUrl
        }
    }

    /**
     * Abre la lista oculta de episodios/capítulos (un modal o un "ver todos") pulsando el botón que
     * la muestra, y anota en el DOM cuántos hay aunque sean botones sin enlace.
     */
    suspend fun expandList(url: String): String = lock.withLock {
        withContext(Dispatchers.Main) {
            val wv = webView()
            load(url)
            val clicked = eval(wv, """
                (function(){
                  var re = /episod|cap[ií]tulos|chapters|lista|ver todos|show all|all ep|more ep|cambiar|change ep|select ep/i;
                  var c = [].slice.call(document.querySelectorAll('button, [role="button"], a[href="#"], a:not([href]), summary, [class*="episode"] [class*="btn"]'))
                    .filter(function(e){ var t = (e.innerText || e.getAttribute('aria-label') || e.title || '').trim(); return t.length < 40 && re.test(t + ' ' + (e.getAttribute('aria-label')||'')); });
                  c.slice(0, 3).forEach(function(e){ e.click(); });
                  return String(c.length);
                })()
            """.trimIndent())
            delay(1500)
            eval(wv, """
                (function(){
                  var n = 0;
                  document.querySelectorAll('button, li, a, [role="option"], [role="button"], div, span').forEach(function(e){
                    if (e.children.length > 1) return;
                    var m = (e.innerText || '').trim().match(/^(?:ep(?:isode|isodio)?\.?\s*)?(\d{1,4})$/i);
                    if (m) n = Math.max(n, +m[1]);
                  });
                  var meta = document.createElement('meta'); meta.name = 'atomic-episodes'; meta.content = String(n);
                  document.head.appendChild(meta);
                  return String(n);
                })()
            """.trimIndent())
            val html = eval(wv, "document.documentElement.outerHTML")
            AppLog.i("WebFetcher", "Lista expandida en $url: $clicked botones pulsados")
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
