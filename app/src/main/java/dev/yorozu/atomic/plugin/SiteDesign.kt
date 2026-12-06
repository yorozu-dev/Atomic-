package dev.yorozu.atomic.plugin

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import dev.yorozu.atomic.loader.WebFetcher
import dev.yorozu.atomic.log.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * El diseño de un sitio, leído de su DOM ya pintado: colores, logo, cómo son sus tarjetas,
 * dónde está su buscador. Cada plugin se viste con esto y lo usa para navegar como un humano
 * (escribir en el buscador, abrir el modal de episodios) cuando no hay endpoint visible.
 */
data class SiteDesign(
    val name: String? = null,
    val icon: String? = null,
    val background: Long? = null,
    val surface: Long? = null,
    val text: Long? = null,
    val accent: Long? = null,
    val dark: Boolean = true,
    val font: String? = null,
    val radius: Int = 12,
    val coverRatio: Float = 0.7f,     // ancho / alto de las portadas
    val columns: Int = 0,             // tarjetas por fila en el móvil; 0 = adaptable
    val titleOverlay: Boolean = false,
    val cardSelector: String? = null, // contenedor repetido de tarjetas en la portada
    val searchInput: String? = null,  // <input> del buscador
    val searchTrigger: String? = null,// botón/lupa que lo muestra
    val searchInstant: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        name?.let { put("name", it) }; icon?.let { put("icon", it) }
        background?.let { put("background", it) }; surface?.let { put("surface", it) }
        text?.let { put("text", it) }; accent?.let { put("accent", it) }
        put("dark", dark); font?.let { put("font", it) }; put("radius", radius)
        put("coverRatio", coverRatio.toDouble()); put("columns", columns); put("titleOverlay", titleOverlay)
        cardSelector?.let { put("cardSelector", it) }; searchInput?.let { put("searchInput", it) }
        searchTrigger?.let { put("searchTrigger", it) }; put("searchInstant", searchInstant)
    }

    fun summary(): String = buildString {
        append("fondo ${hex(background)}, acento ${hex(accent)}, texto ${hex(text)}, ${if (dark) "oscuro" else "claro"}")
        append(", portadas ${"%.2f".format(coverRatio)}, ${if (columns > 0) "$columns columnas" else "columnas adaptables"}, radio ${radius}dp")
        font?.let { append(", fuente $it") }
        icon?.let { append(", logo $it") }
        cardSelector?.let { append("\n    tarjetas: $it") }
        searchInput?.let { append("\n    buscador: $it" + (searchTrigger?.let { t -> " (se abre con $t)" } ?: "") + if (searchInstant) " · instantáneo" else "") }
    }

    companion object {
        private fun hex(c: Long?) = c?.let { "#%06X".format(it and 0xFFFFFF) } ?: "?"

        fun fromJson(j: JSONObject?): SiteDesign? = j?.let {
            fun color(k: String) = if (it.has(k)) it.optLong(k) else null
            SiteDesign(
                name = it.optString("name").ifBlank { null }, icon = it.optString("icon").ifBlank { null },
                background = color("background"), surface = color("surface"), text = color("text"), accent = color("accent"),
                dark = it.optBoolean("dark", true), font = it.optString("font").ifBlank { null },
                radius = it.optInt("radius", 12), coverRatio = it.optDouble("coverRatio", 0.7).toFloat(),
                columns = it.optInt("columns", 0), titleOverlay = it.optBoolean("titleOverlay"),
                cardSelector = it.optString("cardSelector").ifBlank { null },
                searchInput = it.optString("searchInput").ifBlank { null },
                searchTrigger = it.optString("searchTrigger").ifBlank { null },
                searchInstant = it.optBoolean("searchInstant")
            )
        }

        /** "rgb(12, 34, 56)" / "rgba(...)" → 0xFFRRGGBB; null si es transparente. */
        private fun parseCss(s: String?): Long? {
            if (s.isNullOrBlank()) return null
            val n = Regex("""[\d.]+""").findAll(s).map { it.value.toDouble() }.toList()
            if (n.size < 3) return null
            if (n.size >= 4 && n[3] < 0.5) return null
            return (0xFF000000L or (n[0].toLong() shl 16) or (n[1].toLong() shl 8) or n[2].toLong())
        }

        fun fromScrape(raw: String): SiteDesign? = runCatching {
            val j = JSONObject(raw)
            val bg = parseCss(j.optString("bg"))
            val dark = bg?.let { Color(it.toInt()).luminance() < 0.4f } ?: true
            SiteDesign(
                name = j.optString("name").ifBlank { null }?.take(40),
                icon = j.optString("icon").ifBlank { null },
                background = bg,
                surface = parseCss(j.optString("surface")),
                text = parseCss(j.optString("text")),
                accent = parseCss(j.optString("accent")),
                dark = dark,
                font = j.optString("font").ifBlank { null }?.substringBefore(',')?.trim('"', '\'', ' '),
                radius = j.optInt("radius", 12).coerceIn(0, 28),
                coverRatio = j.optDouble("ratio", 0.7).toFloat().takeIf { it in 0.4f..1.9f } ?: 0.7f,
                columns = j.optInt("columns", 0).coerceIn(0, 4),
                titleOverlay = j.optBoolean("overlay"),
                cardSelector = j.optString("cards").ifBlank { null },
                searchInput = j.optString("searchInput").ifBlank { null },
                searchTrigger = j.optString("searchTrigger").ifBlank { null },
                searchInstant = j.optBoolean("instant")
            )
        }.onFailure { AppLog.w("Diseño", "No se pudo leer el diseño", it) }.getOrNull()
    }
}

/** Lee el diseño del sitio con el WebView invisible y lo guarda en el plugin. */
object DesignScraper {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun scrapeInto(pluginId: String, url: String) = scope.launch {
        val raw = runCatching { WebFetcher.runScript(url, SCRIPT) }
            .onFailure { AppLog.w("Diseño", "Falló la lectura de $url", it) }.getOrNull() ?: return@launch
        val d = SiteDesign.fromScrape(raw) ?: return@launch
        AppLog.i("Diseño", "Diseño de $url: ${d.summary()}")
        PluginRepository.updateDesign(pluginId, d)
    }

    /** JS que corre en la página ya pintada y devuelve un JSON con su diseño. */
    val SCRIPT = """
(function(){
  function cs(e){ return e ? getComputedStyle(e) : null; }
  function solid(c){ return c && !/rgba\(\s*0,\s*0,\s*0,\s*0\s*\)|transparent/.test(c); }
  function bgOf(e){ while(e){ var c = cs(e).backgroundColor; if (solid(c)) return c; e = e.parentElement; } return 'rgb(0,0,0)'; }
  function rgb(c){ var m = (c||'').match(/[\d.]+/g); return m ? m.map(Number) : [0,0,0]; }
  function sat(c){ var a = rgb(c), mx = Math.max(a[0],a[1],a[2]), mn = Math.min(a[0],a[1],a[2]); return mx === 0 ? 0 : (mx - mn) / mx * (mx / 255); }
  function path(e){
    var p = [];
    while (e && e.nodeType === 1 && e !== document.body && p.length < 5) {
      var s = e.tagName.toLowerCase();
      if (e.id && !/\d{3,}/.test(e.id)) { p.unshift('#' + CSS.escape(e.id)); break; }
      var cl = [].slice.call(e.classList).filter(function(c){ return /^[a-zA-Z_-][\w-]*$/.test(c) && !/\d{3,}|active|hover|open|show|lazy|loaded/.test(c); }).slice(0,2);
      if (cl.length) s += '.' + cl.join('.');
      p.unshift(s); e = e.parentElement;
    }
    return p.join(' > ');
  }
  var out = {};
  out.name = (document.querySelector('meta[property="og:site_name"]')||{}).content || document.title.split(/[|\-–·]/).pop().trim();
  var icons = [].slice.call(document.querySelectorAll('link[rel~="apple-touch-icon"], link[rel~="icon"], link[rel="shortcut icon"]'))
    .map(function(l){ var s = parseInt((l.getAttribute('sizes')||'0').split('x')[0]) || (/apple/.test(l.rel) ? 180 : 16); return {u: l.href, s: s}; })
    .sort(function(a,b){ return b.s - a.s; });
  out.icon = icons.length ? icons[0].u : (location.origin + '/favicon.ico');
  var theme = (document.querySelector('meta[name="theme-color"]')||{}).content;
  var main = document.querySelector('main') || document.body;
  out.bg = bgOf(main);
  out.text = cs(main).color;
  out.font = cs(document.body).fontFamily;
  // superficie: el fondo de las tarjetas o del header si difiere del fondo
  var header = document.querySelector('header, nav, .navbar, [class*="header"]');
  // acento: el color saturado más usado en botones, enlaces activos y etiquetas, pesado por área
  var votes = {};
  [].slice.call(document.querySelectorAll('button, a, [class*="btn"], [class*="badge"], [class*="tag"], [class*="active"], [class*="primary"]')).slice(0, 600).forEach(function(e){
    var st = cs(e), r = e.getBoundingClientRect(), area = Math.min(r.width * r.height, 20000) || 50;
    [st.backgroundColor, st.color, st.borderTopColor].forEach(function(c, i){
      if (!solid(c) || sat(c) < 0.35) return;
      var k = rgb(c).slice(0,3).join(','); votes[k] = (votes[k]||0) + (i === 0 ? area : area / 6);
    });
  });
  var best = Object.keys(votes).sort(function(a,b){ return votes[b] - votes[a]; })[0];
  out.accent = theme && sat(theme) > 0.3 ? theme : (best ? 'rgb(' + best + ')' : theme || '');
  if (/^#/.test(out.accent)) { var h = out.accent.replace('#',''); if (h.length === 3) h = h.replace(/./g,'$&$&'); out.accent = 'rgb(' + parseInt(h.substr(0,2),16) + ',' + parseInt(h.substr(2,2),16) + ',' + parseInt(h.substr(4,2),16) + ')'; }
  // tarjetas: el contenedor con más hijos que son (o contienen) un enlace con imagen
  var best2 = null, bestN = 0;
  [].slice.call(document.querySelectorAll('div, ul, section, ol')).forEach(function(c){
    var n = 0; for (var i = 0; i < c.children.length; i++) { var k = c.children[i]; if ((k.matches('a[href]') || k.querySelector('a[href]')) && k.querySelector('img, [style*="background-image"]')) n++; }
    if (n > bestN) { bestN = n; best2 = c; }
  });
  if (best2 && bestN >= 4) {
    out.cards = path(best2) + ' a[href]';
    var kids = [].slice.call(best2.children).filter(function(k){ return k.querySelector('img'); }).slice(0, 12);
    var ratios = [], rad = [], tops = {};
    kids.forEach(function(k){
      var img = k.querySelector('img'); var r = img.getBoundingClientRect();
      var w = r.width || img.naturalWidth || +img.getAttribute('width'), h = r.height || img.naturalHeight || +img.getAttribute('height');
      if (w > 20 && h > 20) ratios.push(w / h);
      rad.push(parseFloat(cs(img).borderTopLeftRadius) || parseFloat(cs(k).borderTopLeftRadius) || 0);
      tops[Math.round(k.getBoundingClientRect().top)] = (tops[Math.round(k.getBoundingClientRect().top)]||0) + 1;
      var t = k.querySelector('h1,h2,h3,h4,h5,[class*="title"],[class*="name"]');
      if (t && r.height > 20) { var tr = t.getBoundingClientRect(); if (tr.top >= r.top && tr.bottom <= r.bottom + 2) out.overlay = true; }
      var kb = cs(k).backgroundColor; if (solid(kb) && !out.surface) out.surface = kb;
    });
    ratios.sort(); rad.sort(function(a,b){return a-b;});
    if (ratios.length) out.ratio = ratios[Math.floor(ratios.length / 2)];
    if (rad.length) out.radius = Math.round(rad[Math.floor(rad.length / 2)] / (window.devicePixelRatio > 1 ? 1 : 1));
    var perRow = Object.keys(tops).map(function(t){ return tops[t]; }).sort(function(a,b){return b-a;})[0];
    if (perRow) out.columns = perRow;
  }
  if (!out.surface && header && solid(cs(header).backgroundColor)) out.surface = cs(header).backgroundColor;
  // buscador
  var inp = document.querySelector('input[type="search"], input[name="q"], input[name="s"], input[name="search"], input[name="query"], input[name="buscar"], input[placeholder*="usca" i], input[placeholder*="earch" i], input[aria-label*="usca" i], input[aria-label*="earch" i]');
  if (inp) {
    out.searchInput = path(inp);
    var form = inp.closest('form');
    out.instant = !form || !form.getAttribute('action') || form.getAttribute('action') === '#';
  }
  var trig = [].slice.call(document.querySelectorAll('button, a, [role="button"], svg')).filter(function(e){
    var t = ((e.getAttribute('aria-label')||'') + ' ' + (e.getAttribute('title')||'') + ' ' + (e.className && e.className.baseVal !== undefined ? e.className.baseVal : e.className||'') + ' ' + (e.innerText||'')).toLowerCase();
    return /search|busca|lupa|magnif/.test(t) && t.length < 200;
  })[0];
  if (trig) { var tb = trig.closest('button, a, [role="button"]') || trig; out.searchTrigger = path(tb); }
  return JSON.stringify(out);
})()
""".trimIndent()
}

val LocalSiteDesign = staticCompositionLocalOf<SiteDesign?> { null }

/** Viste las pantallas del plugin con los colores y formas del sitio. */
@Composable
fun PluginTheme(plugin: PluginManifest, content: @Composable () -> Unit) {
    val d = PluginRepository.installed.firstOrNull { it.id == plugin.id }?.design ?: plugin.design
    if (d == null) { content(); return }
    val base = MaterialTheme.colorScheme
    fun c(v: Long?) = v?.let { Color(it.toInt()) }
    val bg = c(d.background) ?: base.background
    val txt = c(d.text) ?: if (d.dark) Color.White else Color.Black
    val surface = c(d.surface)?.takeIf { it != bg } ?: if (d.dark) Color(0xFF1C1C1E).compositeOver(bg) else Color(0xFFF2F2F7)
    val accent = c(d.accent) ?: base.primary
    val scheme = (if (d.dark) darkColorScheme() else lightColorScheme()).copy(
        primary = accent, onPrimary = if (accent.luminance() > 0.5f) Color.Black else Color.White,
        background = bg, onBackground = txt, surface = surface, onSurface = txt,
        surfaceVariant = surface, onSurfaceVariant = txt.copy(alpha = 0.65f), secondaryContainer = accent.copy(alpha = 0.25f)
    )
    val r = d.radius.coerceIn(4, 24).dp
    MaterialTheme(colorScheme = scheme, shapes = Shapes(small = RoundedCornerShape(r), medium = RoundedCornerShape(r), large = RoundedCornerShape(r + 6.dp))) {
        CompositionLocalProvider(LocalSiteDesign provides d, content = content)
    }
}

private fun Color.compositeOver(bg: Color): Color =
    if (bg.luminance() < 0.05f) this else Color(
        red = (bg.red * 0.85f + 0.15f).coerceAtMost(1f), green = (bg.green * 0.85f + 0.15f).coerceAtMost(1f),
        blue = (bg.blue * 0.85f + 0.15f).coerceAtMost(1f)
    )
