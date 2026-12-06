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
    private val _profiles = MutableSharedFlow<PageProfile>(extraBufferCapacity = 64)
    val profiles: SharedFlow<PageProfile> = _profiles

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
                if (j.optString("src") == "profile") {
                    parseProfile(j)?.let { _profiles.tryEmit(it) }
                    return@addWebMessageListener
                }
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

    private fun parseProfile(j: JSONObject): PageProfile? = runCatching {
        val sample = j.optJSONArray("sample")
        PageProfile(
            url = j.getString("url"),
            title = j.optString("title"),
            readerImages = j.optInt("readerImages"),
            readerSelector = j.optString("readerSelector").ifEmpty { null },
            readerSample = (0 until (sample?.length() ?: 0)).map { sample!!.getString(it) },
            sequential = j.optBoolean("sequential"),
            tallRatio = j.optDouble("tallRatio", 0.0),
            chapterLinks = j.optInt("chapterLinks"),
            chapterSelector = j.optString("chapterSelector").ifEmpty { null },
            videos = j.optInt("videos"),
            iframes = j.optInt("iframes"),
            textLength = j.optInt("textLength"),
            textSelector = j.optString("textSelector").ifEmpty { null },
            readerModes = j.optBoolean("readerModes"),
            cardLinks = j.optInt("cardLinks"),
            cardSelector = j.optString("cardSelector").ifEmpty { null },
            sameDir = j.optDouble("sameDir", 0.0)
        )
    }.getOrNull()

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

  // ---- Perfil de la página (solo frame principal): qué ES la página por su contenido ----
  if (window.top !== window) return;
  const sel = el => {
    const parts = [];
    let e = el, depth = 0;
    while (e && e.nodeType === 1 && depth < 4) {
      if (e.id && !/\d{3,}/.test(e.id)) { parts.unshift('#' + CSS.escape(e.id)); break; }
      let p = e.tagName.toLowerCase();
      const cls = Array.from(e.classList).filter(c => !/\d{3,}|active|show|open/.test(c)).slice(0, 2);
      if (cls.length) p += '.' + cls.map(c => CSS.escape(c)).join('.');
      parts.unshift(p);
      e = e.parentElement; depth++;
    }
    return parts.join(' > ');
  };
  const imgSrc = i => i.currentSrc || i.src || i.getAttribute('data-src') || i.getAttribute('data-lazy-src') || i.getAttribute('data-original') || '';
  const chapterRe = /chapter|cap[ií]tulo|\bcap\.?\s*\d|\bch\.?\s*\d|episod|\bep\.?\s*\d/i;
  const profile = () => {
    try {
      const imgs = Array.from(document.images).filter(i => {
        const r = i.getBoundingClientRect();
        const w = i.naturalWidth || r.width, h = i.naturalHeight || r.height;
        const src = imgSrc(i);
        if (!src || src.startsWith('data:') || w < 250 || !(h >= 350 || h / Math.max(w, 1) > 1.2)) return false;
        // una imagen dentro de un enlace a otra página es una portada/tarjeta, no una página del lector
        const a = i.closest('a[href]');
        if (a) { const href = a.href.split('#')[0]; if (href && href !== location.href.split('#')[0]) return false; }
        return true;
      });
      const groups = new Map();
      imgs.forEach(i => {
        let p = i.parentElement;
        for (let k = 0; k < 3 && p && p.children.length < 3; k++) p = p.parentElement;
        if (!p) return;
        if (!groups.has(p)) groups.set(p, []);
        groups.get(p).push(i);
      });
      let best = null, bestList = [];
      groups.forEach((list, el) => { if (list.length > bestList.length) { best = el; bestList = list; } });
      const srcs = bestList.map(imgSrc);
      const nums = srcs.map(s => { const m = s.split('?')[0].match(/(\d+)\.(?:jpe?g|png|webp|avif|gif)$/i); return m ? parseInt(m[1], 10) : null; }).filter(n => n !== null);
      let seq = nums.length >= 3;
      for (let k = 1; k < nums.length && seq; k++) if (nums[k] < nums[k - 1]) seq = false;
      const dirs = new Map();
      srcs.forEach(s => { const d = s.split('?')[0].replace(/[^/]*$/, ''); dirs.set(d, (dirs.get(d) || 0) + 1); });
      const sameDir = srcs.length ? Math.max(...dirs.values()) / srcs.length : 0;
      const ratios = bestList.map(i => { const w = i.naturalWidth || 1, h = i.naturalHeight || 0; return h / w; }).filter(r => r > 0);
      const tall = ratios.length ? ratios.reduce((a, b) => a + b, 0) / ratios.length : 0;

      const links = Array.from(document.querySelectorAll('a[href]')).filter(a =>
        chapterRe.test(a.textContent || '') || chapterRe.test(a.getAttribute('href') || ''));
      const lparents = new Map();
      links.forEach(a => { const p = a.closest('ul,ol,table,section,div'); if (p) lparents.set(p, (lparents.get(p) || 0) + 1); });
      let chapEl = null, chapN = 0;
      lparents.forEach((n, el) => { if (n > chapN) { chapN = n; chapEl = el; } });

      let textEl = null, textLen = 0;
      document.querySelectorAll('article, main, section, div').forEach(el => {
        const ps = el.querySelectorAll(':scope > p');
        if (ps.length < 5) return;
        let len = 0; ps.forEach(p => len += (p.textContent || '').length);
        if (len > textLen) { textLen = len; textEl = el; }
      });

      // tarjetas: enlaces con imagen hacia páginas distintas (listados, búsqueda, portada)
      const cards = Array.from(document.querySelectorAll('a[href]')).filter(a => a.querySelector('img') && a.href.split('#')[0] !== location.href.split('#')[0]);
      const cardHrefs = new Set(cards.map(a => a.href.split('#')[0]));
      const cparents = new Map();
      cards.forEach(a => { let p = a.parentElement; for (let k = 0; k < 4 && p && p.querySelectorAll('a[href] img').length < 4; k++) p = p.parentElement; if (p) cparents.set(p, (cparents.get(p) || 0) + 1); });
      let cardEl = null, cardN = 0;
      cparents.forEach((n, el) => { if (n > cardN) { cardN = n; cardEl = el; } });
      // iframes que parecen reproductor: grandes y visibles
      const bigIframes = Array.from(document.querySelectorAll('iframe')).filter(f => { const r = f.getBoundingClientRect(); return r.width >= 280 && r.height >= 150; }).length;

      const bodyText = (document.body && document.body.innerText || '').toLowerCase();
      const modes = /(paginad|paged|page by page|una p[aá]gina|single page)/.test(bodyText) &&
                    /(cascada|vertical|long strip|webtoon|scroll)/.test(bodyText);

      send({
        src: 'profile', url: location.href,
        title: (document.querySelector('h1') || {}).textContent || document.title || '',
        readerImages: bestList.length, readerSelector: best ? sel(best) + ' img' : '',
        sample: srcs.slice(0, 3), sequential: seq, tallRatio: Math.round(tall * 100) / 100,
        chapterLinks: chapN, chapterSelector: chapEl ? sel(chapEl) + ' a[href]' : '',
        videos: document.querySelectorAll('video').length,
        iframes: bigIframes,
        cardLinks: cardHrefs.size, cardSelector: cardEl ? sel(cardEl) + ' a[href]:has(img)' : '',
        textLength: textLen, textSelector: textEl ? sel(textEl) + ' > p' : '',
        readerModes: modes, sameDir: Math.round(sameDir * 100) / 100
      });
    } catch (e) {}
  };
  let timer = null;
  const later = () => { clearTimeout(timer); timer = setTimeout(profile, 1200); };
  window.addEventListener('load', later);
  window.addEventListener('scroll', later, { passive: true });
  setTimeout(profile, 3000);
})();
""".trimIndent()
    }
}
