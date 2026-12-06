package dev.yorozu.atomic.transformer

import android.webkit.WebView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/**
 * Estado del análisis fuera de la pantalla: sobrevive al cambiar de pestaña, así que no hay que
 * volver a mapear el sitio. Las peticiones iguales (misma plantilla) se agrupan con un contador.
 */
object TransformerSession {
    /** Grupos distintos que se conservan (nivel intermedio). */
    const val MAX_GROUPS = 600
    private const val MAX_SAMPLES = 80

    val captured = mutableStateListOf<Captured>()     // un elemento por grupo, el más reciente primero
    val profiles = mutableStateListOf<PageProfile>()
    private val index = HashMap<String, Captured>()

    var input by mutableStateOf("https://")
    var loadedUrl by mutableStateOf<String?>(null)
    var siteHost by mutableStateOf("")
    var blockedCount by mutableIntStateOf(0)
    var total by mutableIntStateOf(0)                  // peticiones vistas en total (con repetidas)

    var webView: WebView? = null
    var sniffer: NetworkSniffer? = null

    private val scope = MainScope()

    /** Crea (una sola vez) el WebView con su capturador; luego se reutiliza entre pestañas. */
    fun webViewFor(ctx: android.content.Context, onBlocked: (String) -> Unit): WebView {
        webView?.let { wv ->
            (wv.parent as? android.view.ViewGroup)?.removeView(wv)
            (wv.context as? android.content.MutableContextWrapper)?.baseContext = ctx
            blockedListener = onBlocked
            return wv
        }
        val wv = WebView(android.content.MutableContextWrapper(ctx))
        val s = NetworkSniffer(wv)
        s.attach()
        s.siteHost = siteHost
        s.onPageStarted = { url -> if (url.startsWith("http")) input = url }
        s.onBlockedNavigation = { url -> wv.post { blockedCount++; blockedListener?.invoke(url) } }
        blockedListener = onBlocked
        scope.launch { s.events.collect { add(it) } }
        scope.launch { s.profiles.collect { addProfile(it) } }
        webView = wv
        sniffer = s
        return wv
    }
    private var blockedListener: ((String) -> Unit)? = null

    fun key(c: Captured): String = c.kind.name + " " + c.method.uppercase() + " " +
        if (c.kind == Kind.IMAGE) SiteAnalyzer.imageGroup(c.url) else SiteAnalyzer.template(c.url)

    private fun priority(k: Kind) = when (k) {
        Kind.DOCUMENT, Kind.API_JSON, Kind.VIDEO_STREAM, Kind.VIDEO_FILE, Kind.IFRAME -> 2
        Kind.IMAGE -> 1
        else -> 0
    }

    fun add(c: Captured) {
        total++
        val k = key(c)
        val old = index[k]
        if (old != null) {
            val samples = if (c.kind == Kind.IMAGE && c.url !in old.samples && old.samples.size < MAX_SAMPLES)
                old.samples + c.url else old.samples
            val merged = old.copy(
                count = old.count + 1, samples = samples,
                bodyPreview = old.bodyPreview ?: c.bodyPreview,
                contentType = old.contentType ?: c.contentType
            )
            index[k] = merged
            val i = captured.indexOf(old)
            if (i >= 0) captured[i] = merged
            return
        }
        val fresh = if (c.kind == Kind.IMAGE) c.copy(samples = listOf(c.url)) else c
        index[k] = fresh
        captured.add(0, fresh)
        while (captured.size > MAX_GROUPS) {
            // se descarta primero lo menos útil y más viejo (scripts, luego imágenes sueltas)
            val victim = (0..2).firstNotNullOfOrNull { p ->
                captured.indices.reversed().firstOrNull { priority(captured[it].kind) == p && captured[it].count == 1 }
                    ?: captured.indices.reversed().firstOrNull { priority(captured[it].kind) == p }
            } ?: captured.lastIndex
            index.remove(key(captured[victim]))
            captured.removeAt(victim)
        }
    }

    fun addProfile(p: PageProfile) {
        val i = profiles.indexOfFirst { it.url == p.url }
        if (i >= 0) {
            val old = profiles[i]
            // conserva el perfil más completo (el lector puede cargar con scroll)
            if (p.readerImages + p.chapterLinks + p.cardLinks >= old.readerImages + old.chapterLinks + old.cardLinks) profiles[i] = p
        } else {
            profiles += p
            if (profiles.size > 200) profiles.removeAt(0)
        }
    }

    fun reset() {
        captured.clear(); profiles.clear(); index.clear(); total = 0; blockedCount = 0
    }
}
