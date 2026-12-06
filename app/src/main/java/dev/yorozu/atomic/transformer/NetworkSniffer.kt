package dev.yorozu.atomic.transformer

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.os.Message
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import org.json.JSONObject

/**
 * Capturador de red en tres capas:
 * 1. shouldInterceptRequest: todas las peticiones, incluidos iframes (sin cuerpo de POST).
 * 2. Script document-start en TODOS los frames: espía fetch, XHR y el DOM (iframes, video, img).
 * 3. Classifier: decide si cada recurso es stream, iframe, imagen, API, etc.
 */
class NetworkSniffer(private val webView: WebView) {
    private val _events = MutableSharedFlow<Captured>(extraBufferCapacity = 1024)
    val events: SharedFlow<Captured> = _events

    var onPageStarted: ((String) -> Unit)? = null
    /** Se llama cuando se bloquea una redirección a otro sitio o un popup. */
    var onBlockedNavigation: ((String) -> Unit)? = null

    /** Sitio objetivo (host del plugin). Navegaciones fuera de él se bloquean. */
    @Volatile var siteHost: String = ""
    /** Sitios que el usuario permitió explícitamente. */
    val allowedSites = mutableSetOf<String>()
    @Volatile var blockedAds = 0
        private set

    private fun allowedMainFrame(url: String): Boolean {
        if (siteHost.isEmpty()) return true
        return Domains.sameSite(url, siteHost) || Domains.site(url) in allowedSites
    }

    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    fun attach() {
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.mediaPlaybackRequiresUserGesture = false
        // Popups: se aceptan como "ventanas" pero nunca se abren
        webView.settings.setSupportMultipleWindows(true)
        webView.settings.javaScriptCanOpenWindowsAutomatically = false
        webView.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                onBlockedNavigation?.invoke("popup")
                return false
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                val url = req.url.toString()
                if (url.startsWith("data:") || url.startsWith("blob:")) return null
                // Anuncios y rastreadores: se bloquean y no se registran
                if (Domains.isAd(url) && !Domains.sameSite(url, siteHost)) {
                    blockedAds++
                    return WebResourceResponse("text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0)))
                }
                val accept = req.requestHeaders["Accept"]
                val hint = if (req.isForMainFrame) "document" else null
                _events.tryEmit(
                    Captured(
                        url = url,
                        method = req.method,
                        kind = Classifier.classify(url, accept, hint),
                        mainFrame = req.isForMainFrame,
                        source = "intercept",
                        headers = req.requestHeaders
                    )
                )
                return null // el WebView sigue cargando normal
            }

            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val url = req.url.toString()
                val scheme = req.url.scheme?.lowercase()
                // intent://, market://, etc. nunca
                if (scheme != "http" && scheme != "https") {
                    onBlockedNavigation?.invoke(url); return true
                }
                if (!req.isForMainFrame) return false
                if (!allowedMainFrame(url)) {
                    // redirección tramposa: se bloquea y se aprende el dominio
                    if (!req.hasGesture() || Domains.isAd(url)) Domains.learned += Domains.site(url)
                    onBlockedNavigation?.invoke(url)
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                // Redirecciones de servidor (3xx) no pasan por shouldOverrideUrlLoading
                if (url.startsWith("http") && !allowedMainFrame(url)) {
                    view.stopLoading()
                    Domains.learned += Domains.site(url)
                    onBlockedNavigation?.invoke(url)
                    if (view.canGoBack()) view.goBack()
                    return
                }
                onPageStarted?.invoke(url)
            }
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        ) {
            WebViewCompat.addWebMessageListener(webView, "atomicSniffer", setOf("*")) { _, msg, _, isMain, _ ->
                val data = msg.data ?: return@addWebMessageListener
                val j = runCatching { JSONObject(data) }.getOrNull() ?: return@addWebMessageListener
                val url = j.optString("url")
                if (url.isEmpty()) return@addWebMessageListener
                val ct = j.optString("ct").ifEmpty { null }
                val hint = j.optString("hint")
                _events.tryEmit(
                    Captured(
                        url = url,
                        method = j.optString("method", "GET"),
                        kind = Classifier.classify(url, ct, hint),
                        mainFrame = isMain,
                        source = j.optString("src"),
                        contentType = ct,
                        bodyPreview = j.optString("body").ifEmpty { null }
                    )
                )
            }
            WebViewCompat.addDocumentStartJavaScript(webView, HOOK_JS, setOf("*"))
        }
    }

    /** Retrocede saltando entradas del historial de otros sitios. Devuelve false si no hay a dónde ir. */
    fun goBackSafely(): Boolean {
        val list = webView.copyBackForwardList()
        var i = list.currentIndex - 1
        while (i >= 0) {
            val u = list.getItemAtIndex(i)?.url.orEmpty()
            if (u.startsWith("http") && allowedMainFrame(u)) {
                webView.goBackOrForward(i - list.currentIndex)
                return true
            }
            i--
        }
        return false
    }

    fun cookiesFor(url: String): String? = CookieManager.getInstance().getCookie(url)

    companion object {
        private val HOOK_JS = """
(() => {
  if (window.__atomic) return; window.__atomic = true;
  try { window.open = function () { return null; }; } catch (e) {}
  const send = o => { try { atomicSniffer.postMessage(JSON.stringify(o)); } catch (e) {} };
  const abs = u => { try { return new URL(u, location.href).href; } catch (e) { return String(u); } };

  const of = window.fetch;
  if (of) window.fetch = async function (input, init) {
    const url = abs(input && input.url ? input.url : input);
    const method = (init && init.method) || (input && input.method) || 'GET';
    const res = await of.apply(this, arguments);
    try {
      const ct = res.headers.get('content-type') || '';
      let body = '';
      if (ct.includes('json')) { try { body = (await res.clone().text()).slice(0, 4000); } catch (e) {} }
      send({ src: 'fetch', hint: 'fetch', url, method, ct, body });
    } catch (e) {}
    return res;
  };

  const oo = XMLHttpRequest.prototype.open, os = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open = function (m, u) { this.__m = m; this.__u = abs(u); return oo.apply(this, arguments); };
  XMLHttpRequest.prototype.send = function () {
    this.addEventListener('load', () => {
      try {
        const ct = this.getResponseHeader('content-type') || '';
        let body = '';
        if (ct.includes('json') && (this.responseType === '' || this.responseType === 'text')) body = String(this.responseText).slice(0, 4000);
        send({ src: 'xhr', hint: 'xhr', url: this.__u, method: this.__m, ct, body });
      } catch (e) {}
    });
    return os.apply(this, arguments);
  };

  const scanEl = el => {
    const tag = el.tagName && el.tagName.toLowerCase();
    if (!['iframe', 'video', 'source', 'img'].includes(tag)) return;
    const src = el.currentSrc || el.src || el.getAttribute('data-src') || el.getAttribute('src');
    if (!src || src.startsWith('blob:') || src.startsWith('data:')) return;
    const hint = tag === 'iframe' ? 'iframe' : (tag === 'img' ? 'img' : 'video');
    send({ src: 'dom', hint, url: abs(src) });
  };
  const scan = n => {
    if (!(n instanceof Element)) return;
    scanEl(n);
    n.querySelectorAll('iframe,video,source,img').forEach(scanEl);
  };
  const start = () => {
    scan(document.documentElement);
    new MutationObserver(ms => ms.forEach(m => {
      m.addedNodes.forEach(scan);
      if (m.type === 'attributes') scanEl(m.target);
    })).observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['src', 'data-src'] });
  };
  if (document.documentElement) start(); else document.addEventListener('DOMContentLoaded', start);
})();
""".trimIndent()
    }
}
