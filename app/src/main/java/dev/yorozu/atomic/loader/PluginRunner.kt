package dev.yorozu.atomic.loader

import android.net.Uri
import dev.yorozu.atomic.plugin.Endpoint
import dev.yorozu.atomic.plugin.PluginManifest
import dev.yorozu.atomic.plugin.PluginManifest.Action
import dev.yorozu.atomic.transformer.Domains
import org.json.JSONArray
import dev.yorozu.atomic.log.AppLog
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

/**
 * Ejecuta un plugin declarativo: rellena plantillas, descarga con la sesión del sitio
 * y extrae datos con los selectores detectados o con heurísticas genéricas.
 */
class PluginRunner(val plugin: PluginManifest) {
    private val base = plugin.baseUrl
    private val site = Domains.site(plugin.baseUrl)
    private val origin = Uri.parse(base).let { "${it.scheme}://${it.host}" }

    /** Prefijo de las páginas de detalle (ej. "/series/"), sacado de la plantilla DETAILS. */
    private val detailPrefix: String? = plugin.actions[Action.DETAILS]?.urlTemplate
        // solo una página HTML del propio sitio sirve de molde (no una API, un JSON ni una imagen)
        ?.takeIf { t -> !Regex("""/api/|/wp-json/|\.json|__data|\.(jpe?g|png|webp|gif)(\?|$)""", RegexOption.IGNORE_CASE).containsMatchIn(t) &&
            Domains.sameSite(t, plugin.baseUrl) }
        ?.let { t -> Uri.parse(t).pathSegments.firstOrNull()?.takeIf { '{' !in it }?.let { "/$it/" } }

    private val design get() = dev.yorozu.atomic.plugin.PluginRepository.installed.firstOrNull { it.id == plugin.id }?.design ?: plugin.design

    private fun fill(template: String, query: String = "", page: Int = 1, id: String = ""): String =
        template.replace("{query}", URLEncoder.encode(query, "UTF-8"))
            .replace("{page}", page.toString())
            .replace("{id}", id)

    /** HTML de una página: OkHttp primero; si hay Cloudflare o la página se arma con JS, WebView invisible. */
    private suspend fun fetchHtml(url: String, extra: Map<String, String> = emptyMap(), ready: String? = null): String {
        val body = try {
            Http.get(url, referer = base, extra = extra)
        } catch (e: java.io.IOException) {
            val m = e.message.orEmpty()
            if ("HTTP 403" in m || "HTTP 503" in m || "HTTP 429" in m) return WebFetcher.render(url, ready)
            throw e
        }
        val t = body.trimStart()
        if (t.startsWith("{") || t.startsWith("[")) return body
        return if (WebFetcher.needsBrowser(body)) WebFetcher.render(url, ready) else body
    }

    private fun abs(href: String, from: String = base): String =
        runCatching { java.net.URL(java.net.URL(from), href).toString() }.getOrDefault(href)

    // ------------------------------------------------------------ listados
    suspend fun popular(page: Int = 1) = list(plugin.actions[Action.POPULAR] ?: plugin.actions[Action.LATEST], page = page)
    suspend fun latest(page: Int = 1) = list(plugin.actions[Action.LATEST] ?: plugin.actions[Action.POPULAR], page = page)

    suspend fun search(query: String, page: Int = 1): List<MangaItem> {
        val e = plugin.actions[Action.SEARCH]
        // catálogo completo sin {query} (el sitio filtra en el navegador): se descarga y se filtra aquí
        if (e != null && "{query}" !in e.urlTemplate) {
            val all = runCatching { list(e, "", page) }.getOrDefault(emptyList())
            val hits = filterLocal(all, query)
            AppLog.i("Plugin", "Búsqueda local en el catálogo (${all.size}): ${hits.size} coinciden con \"$query\"")
            if (hits.isNotEmpty()) return hits
        } else if (e != null) {
            val r = runCatching { list(e, query, page) }.onFailure { AppLog.w("Plugin", "La búsqueda por endpoint falló", it) }.getOrDefault(emptyList())
            if (r.isNotEmpty()) return r
        }
        // sin endpoint visible: se escribe en el buscador del sitio como lo haría una persona
        val d = design
        if (d?.searchInput != null) {
            val (html, finalUrl) = WebFetcher.typeSearch(base, d.searchInput, d.searchTrigger, query)
            val doc = Jsoup.parse(html, finalUrl)
            val sameUrl = finalUrl.substringBefore('#').trimEnd('/') == base.substringBefore('#').trimEnd('/')
            // resultados instantáneos: solo los enlaces nuevos; si navegó, toda la página de resultados
            if (sameUrl) doc.select("a[data-atomic-old]").remove()
            else AppLog.i("Plugin", "El buscador llevó a $finalUrl (se puede enseñar como Búsqueda)")
            val items = itemsFromHtml(doc, emptyMap()).ifEmpty { itemsFromHtml(doc, emptyMap(), loose = true) }
            logItems("buscador del sitio", items)
            if (items.isNotEmpty()) return filterLocal(items, query).ifEmpty { items }
        }
        if (e == null) return list(Endpoint("GET", "$origin/?s={query}"), query, page)
        return emptyList()
    }

    private fun norm(t: String) = java.text.Normalizer.normalize(t.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(Regex("""\p{M}+"""), "").replace(Regex("""[^a-z0-9 ]"""), " ")

    private fun filterLocal(items: List<MangaItem>, query: String): List<MangaItem> {
        val words = norm(query).split(' ').filter { it.isNotBlank() }
        return items.filter { m -> val t = norm(m.title); words.all { it in t } }
    }

    private suspend fun list(e: Endpoint?, query: String = "", page: Int = 1): List<MangaItem> {
        val url = if (e != null) fill(e.urlTemplate, query, page) else base
        AppLog.i("Plugin", "${plugin.name}: listado ${if (query.isNotEmpty()) "búsqueda \"$query\" " else ""}pág $page → $url")
        val body = try {
            fetchHtml(url, e?.headers ?: emptyMap(), e?.selectors?.get("items"))
        } catch (err: java.io.IOException) {
            // una API que falla (contador, endpoint caducado): se usa la portada en HTML
            if (e == null || url == base || query.isNotEmpty()) { AppLog.e("Plugin", "Listado falló: $url", err); throw err }
            AppLog.w("Plugin", "El listado $url falló; se usa la portada", err)
            return itemsFromHtml(Jsoup.parse(fetchHtml(base), base), emptyMap()).also { logItems("portada", it) }
        }
        val trimmed = body.trimStart()
        val isJson = trimmed.startsWith("{") || trimmed.startsWith("[")
        val items = if (isJson) itemsFromJson(trimmed)
        else itemsFromHtml(Jsoup.parse(body, url), e?.selectors ?: emptyMap()).ifEmpty {
            // las tarjetas que el extractor de diseño vio en el sitio
            design?.cardSelector?.let { cs -> itemsFromHtml(Jsoup.parse(body, url), mapOf("items" to cs)) }.orEmpty()
        }
        logItems(if (isJson) "JSON" else "HTML", items)
        if (items.isNotEmpty()) return items
        if (isJson) {
            // JSON sin enlaces utilizables (ej. ids de AniList que el sitio no usa en sus URLs):
            // se leen los títulos de la portada ya renderizada, con sus enlaces reales
            AppLog.w("Plugin", "El JSON no trae enlaces a fichas; se renderiza la portada $base")
            return itemsFromHtml(Jsoup.parse(WebFetcher.render(base), base), emptyMap()).also { logItems("portada renderizada", it) }
        }
        // HTML sin títulos: puede ser una app JS que OkHttp no ve; se renderiza de verdad
        val rendered = WebFetcher.render(url, e?.selectors?.get("items"))
        return itemsFromHtml(Jsoup.parse(rendered, url), e?.selectors ?: emptyMap()).also { logItems("HTML renderizado", it) }
    }

    private fun logItems(from: String, items: List<MangaItem>) {
        AppLog.i("Plugin", "${items.size} títulos desde $from" + items.take(3).joinToString("") { "\n    · ${it.title} → ${it.url}" })
    }

    private fun itemsFromHtml(doc: Document, selectors: Map<String, String>, loose: Boolean = false): List<MangaItem> {
        val custom = selectors["items"]
        val anchors: List<Element> = if (custom != null) runCatching { doc.select(custom).toList() }.getOrDefault(emptyList()) else doc.select("a[href]").filter { a ->
            val href = a.absUrl("href")
            Domains.sameSite(href, site) && (isDetailLink(href) || loose && Uri.parse(href).pathSegments.size >= 2) &&
                (a.selectFirst("img") != null || a.text().length > 2)
        }
        val seen = LinkedHashMap<String, MangaItem>()
        anchors.forEach { a ->
            val href = a.absUrl("href").ifEmpty { abs(a.attr("href")) }.substringBefore('#')
            val img = a.selectFirst("img") ?: a.parent()?.selectFirst("img")
            val heading = a.selectFirst("h1,h2,h3,h4,h5,[class*=title],[class*=name]")?.text().orEmpty()
            val title = listOf(a.attr("title"), heading, img?.attr("alt").orEmpty(), a.attr("aria-label"), a.text())
                .map { it.trim() }.firstOrNull { isTitle(it) } ?: return@forEach
            val cover = img?.let { imageUrl(it) }
            val prev = seen[href]
            if (prev == null || (prev.cover == null && cover != null) || prev.title.length < title.length && cover != null)
                seen[href] = MangaItem(title, href, cover ?: prev?.cover)
        }
        return seen.values.toList()
    }

    /** Un título real: no vacío, no solo números ("36", "Ep 12", "24 min"), no un rótulo de botón. */
    private fun isTitle(t: String): Boolean {
        if (t.length < 2) return false
        if (Regex("""^[\d\s.,:/#+\-]+$""").matches(t)) return false
        if (Regex("""^(ep|episode|episodio|cap|chapter|cap[ií]tulo)?\.?\s*\d+(\s*(min|m|eps?))?$""", RegexOption.IGNORE_CASE).matches(t)) return false
        return true
    }

    private fun isChapterUrl(u: String) = Regex("""cap[ií]tulo|chapter|/ch?-?\d|view_uploads|/read/|/ver/|/viewer""", RegexOption.IGNORE_CASE).containsMatchIn(u)

    private fun isDetailLink(href: String): Boolean {
        val path = Uri.parse(href).path.orEmpty()
        if (detailPrefix != null) return path.startsWith(detailPrefix) && path.trimEnd('/').length > detailPrefix.length
        return Regex("/(manga|manhwa|series|comic|anime|novel|title|obra)/[^/]+").containsMatchIn(path)
    }

    private fun imageUrl(img: Element): String? =
        listOf("data-src", "data-lazy-src", "data-original", "data-cfsrc", "src")
            .map { img.absUrl(it).ifEmpty { img.attr(it) } }
            .firstOrNull { it.startsWith("http") && !it.startsWith("data:") }

    /** Receta para armar el enlace a la ficha desde un objeto JSON: prefijo/sufijo tomados de otro campo. */
    private var recipe: Pair<String?, Boolean>? = null   // (campo, va antes del slug)

    private suspend fun itemsFromJson(body: String): List<MangaItem> {
        val root = JSONTokener(body).nextValue()
        val arr = biggestObjectArray(root) ?: return emptyList()
        val raw = itemsFromJsonRaw(arr)
        if (raw.isEmpty() || detailPrefix == null) return raw
        // se comprueba que el enlace armado exista; si no, se prueba "campo-slug" con los demás campos
        if (recipe == null) {
            val o = (0 until arr.length()).firstNotNullOfOrNull { arr.optJSONObject(it)?.takeIf { j -> j.has("slug") } }
            val slug = o?.optString("slug").orEmpty()
            recipe = null to true
            if (o != null && slug.isNotBlank() && !Http.exists(abs(detailPrefix + slug, origin + "/"), origin + "/")) {
                val found = o.keys().asSequence().filter { k -> k != "slug" }.mapNotNull { k ->
                    (o.opt(k) as? String)?.takeIf { v -> Regex("""^[a-z0-9_-]{2,20}$""", RegexOption.IGNORE_CASE).matches(v) }?.let { k to it }
                }.take(8).firstNotNullOfOrNull { (k, v) ->
                    when {
                        Http.exists(abs("$detailPrefix$v-$slug", origin + "/"), origin + "/") -> k to true
                        Http.exists(abs("$detailPrefix$slug-$v", origin + "/"), origin + "/") -> k to false
                        else -> null
                    }
                }
                if (found != null) { recipe = found; AppLog.i("Plugin", "Enlace de ficha = $detailPrefix{${found.first}}-{slug}" + if (found.second) "" else " (al revés)") }
            }
        }
        val (field, before) = recipe ?: return raw
        if (field == null) return raw
        val bySlug = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.associateBy { it.optString("slug") }
        return raw.map { m ->
            val slug = m.url.trimEnd('/').substringAfterLast('/')
            val v = bySlug[slug]?.optString(field).orEmpty()
            if (v.isBlank()) m else m.copy(url = abs(detailPrefix + if (before) "$v-$slug" else "$slug-$v", origin + "/"))
        }
    }

    private fun itemsFromJsonRaw(arr: JSONArray): List<MangaItem> {
        val detailTpl = plugin.actions[Action.DETAILS]?.urlTemplate?.takeIf { detailPrefix != null }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val title = pick(o, *TITLE_KEYS)?.takeIf { isTitle(it) } ?: return@mapNotNull null
            val id = pick(o, "slug", "anilistId", "anilist_id", "malId", "id")
            val link = pick(o, "url", "link", "href", "permalink")?.takeIf { !it.matches(Regex("\\d+")) }
                ?: id?.takeIf { detailTpl == null || !("{id}" in detailTpl && "{slug}" in detailTpl) }?.let { v ->
                    // /info/{id}/{slug} necesita el id propio del sitio, que el JSON no trae
                    if (detailTpl != null && "{id}" in detailTpl) fill(detailTpl, id = v)
                    else if (detailTpl != null && "{slug}" in detailTpl) detailTpl.replace("{slug}", v)
                    else (detailPrefix ?: "/manga/") + v
                }
                ?: return@mapNotNull null
            val cover = pick(o, *COVER_KEYS)
            MangaItem(title, abs(link, origin + "/"), cover?.let { abs(it, origin + "/") })
        }
    }

    companion object {
        private val TITLE_KEYS = arrayOf("title", "name", "titulo", "nombre", "english", "romaji", "userPreferred")
        private val COVER_KEYS = arrayOf("coverImage", "cover", "coverUrl", "cover_url", "poster", "posterImage",
            "thumbnail", "thumb", "image", "images", "img", "banner")
        private val NESTED_KEYS = arrayOf("english", "userPreferred", "romaji", "en", "es", "default",
            "extraLarge", "large", "medium", "original", "url", "src", "jpg", "webp", "image_url", "native")
    }

    private fun pick(o: JSONObject, vararg keys: String): String? {
        for (k in keys) {
            val v = o.opt(k) ?: continue
            when (v) {
                is String -> if (v.isNotBlank()) return v
                is Number -> return v.toString()
                is JSONObject -> pick(v, *NESTED_KEYS)?.let { return it }
                is JSONArray -> (0 until v.length()).firstNotNullOfOrNull { i ->
                    when (val x = v.opt(i)) { is String -> x.takeIf { it.isNotBlank() }; is JSONObject -> pick(x, *NESTED_KEYS); else -> null }
                }?.let { return it }
            }
        }
        return null
    }

    private fun biggestObjectArray(v: Any?): JSONArray? {
        var best: JSONArray? = null
        fun walk(x: Any?) {
            when (x) {
                is JSONArray -> {
                    val first = x.opt(0) as? JSONObject
                    val titled = first != null && TITLE_KEYS.any { first.has(it) }
                    val bestTitled = (best?.opt(0) as? JSONObject)?.let { b -> TITLE_KEYS.any { b.has(it) } } == true
                    if (first != null && (titled && !bestTitled || titled == bestTitled && x.length() > (best?.length() ?: 0))) best = x
                    for (i in 0 until x.length()) walk(x.opt(i))
                }
                is JSONObject -> x.keys().forEach { walk(x.opt(it)) }
            }
        }
        walk(v)
        return best
    }

    // ------------------------------------------------------------ ficha
    suspend fun details(item0: MangaItem): MangaDetails {
        val ready = plugin.actions[Action.CHAPTERS]?.selectors?.get("chapters")?.takeIf { it != "@self" }
        var item = item0
        var doc = Jsoup.parse(fetchHtml(item.url, ready = ready), item.url)
        // la portada a veces enlaza a un capítulo (últimos subidos): se salta a su ficha real
        val dTpl = plugin.actions[Action.DETAILS]?.urlTemplate
        val looksLikeChapter = readerImages(doc).size >= 3 ||
            plugin.actions[Action.PAGES]?.urlTemplate?.let { dev.yorozu.atomic.transformer.LearnedRules.sameShape(it, item.url) } == true
        val tplOk = dTpl != null && detailPrefix != null
        if (tplOk && !dev.yorozu.atomic.transformer.LearnedRules.sameShape(dTpl!!, item.url) || !tplOk && looksLikeChapter) {
            val ficha = doc.select("a[href]").map { it.absUrl("href").substringBefore('#') }
                .firstOrNull { it.isNotEmpty() && it != item.url && Domains.sameSite(it, site) &&
                    (if (tplOk) dev.yorozu.atomic.transformer.LearnedRules.sameShape(dTpl!!, it)
                     else Regex("/(library|manga|manhwa|manhua|series|comic|obra|novel)/[^/]+/?").containsMatchIn(Uri.parse(it).path.orEmpty()) && !isChapterUrl(it)) }
            if (ficha != null) {
                AppLog.i("Plugin", "${item.url} es un capítulo; se abre su ficha $ficha")
                item = item.copy(url = ficha)
                doc = Jsoup.parse(fetchHtml(ficha, ready = ready), ficha)
            }
        }
        val dSel = plugin.actions[Action.DETAILS]?.selectors ?: emptyMap()
        val ogTitle = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
        val title = listOf(doc.selectFirst(dSel["title"] ?: "h1")?.text(), ogTitle?.substringBefore(" - ")?.substringBefore(" | "), item.title)
            .map { it?.trim().orEmpty() }.firstOrNull { isTitle(it) } ?: item.title
        val cover = doc.selectFirst("meta[property=og:image]")?.attr("content")?.takeIf { it.isNotBlank() } ?: item.cover
        val desc = doc.selectFirst("meta[property=og:description], meta[name=description]")?.attr("content")

        val cSel = plugin.actions[Action.CHAPTERS]?.selectors?.get("chapters")
        val chapters = when {
            cSel == "@self" -> listOf(Chapter("Capítulo único", item.url))
            cSel != null -> doc.select(cSel).map { Chapter(it.text().trim().ifEmpty { "Capítulo" }, it.absUrl("href")) }
            else -> emptyList()
        }.ifEmpty { guessChapters(doc, item.url) }.distinctBy { it.url }.ifEmpty {
            // lista oculta (modal de episodios, "ver todos"): se abre como lo haría una persona
            if (plugin.type == dev.yorozu.atomic.transformer.SiteType.ANIME || plugin.type == dev.yorozu.atomic.transformer.SiteType.MOVIE ||
                Regex("""[?&](ep|episode)=\d""").containsMatchIn(item.url)) {
                val ex = Jsoup.parse(WebFetcher.expandList(item.url), item.url)
                guessChapters(ex, item.url)
            } else emptyList()
        }

        AppLog.i("Plugin", "Ficha \"$title\": ${chapters.size} capítulos" + (if (cSel != null) " (selector $cSel)" else " (deducidos)") +
            chapters.take(3).joinToString("") { "\n    · ${it.name} → ${it.url}" })
        return MangaDetails(MangaItem(title, item.url, cover), desc, chapters)
    }

    private fun guessChapters(doc: Document, pageUrl: String): List<Chapter> {
        val re = Regex("chapter|cap[ií]tulo|\\bcap\\.?\\s*\\d|\\bch\\.?\\s*\\d|episod|\\bep\\.?\\s*\\d|[?&]ep=\\d", RegexOption.IGNORE_CASE)
        val links = doc.select("a[href]").filter { re.containsMatchIn(it.text()) || re.containsMatchIn(it.attr("href")) }
            .filter { Domains.sameSite(it.absUrl("href"), site) }
            .map { Chapter(it.text().trim().ifEmpty { "Capítulo" }, it.absUrl("href")) }
        // anime sin lista en el HTML (se arma con JS): la URL del episodio dice cuál es; se generan 1..N
        val ep = Regex("""([?&](?:ep|episode)=)(\d+)""").find(pageUrl)
        if (links.isEmpty() && ep != null) {
            // el total sale del modal abierto (meta atomic-episodes) o de los datos embebidos de la página
            val html = doc.outerHtml()
            val total = listOfNotNull(
                doc.selectFirst("meta[name=atomic-episodes]")?.attr("content")?.toIntOrNull(),
                Regex(""""?(?:totalEpisodes|episodeCount|total_episodes|episodes|episodios)"?\s*[:=]\s*(\d{1,4})""").findAll(html)
                    .mapNotNull { it.groupValues[1].toIntOrNull() }.filter { it in 1..3000 }.maxOrNull()
            ).maxOrNull() ?: 0
            val n = maxOf(ep.groupValues[2].toInt(), total).coerceIn(1, 3000)
            AppLog.d("Plugin", "Sin lista de episodios en el HTML; se generan 1..$n desde la URL")
            return (n downTo 1).map { i -> Chapter("Episodio $i", pageUrl.replaceRange(ep.groups[2]!!.range, i.toString())) }
        }
        // sin lista: si la propia página tiene lector, es un capítulo único
        return links.ifEmpty {
            if (readerImages(doc).size >= 3) listOf(Chapter("Capítulo único", pageUrl)) else emptyList()
        }
    }

    // ------------------------------------------------------------ páginas
    suspend fun pages(chapter: Chapter): List<String> {
        val pSel = plugin.actions[Action.PAGES]?.selectors ?: emptyMap()
        pSel["pages.pattern"]?.let { pattern ->
            val fromPattern = pagesFromPattern(pattern, chapter.url, pSel["pages.pad"]?.toIntOrNull() ?: 0,
                pSel["pages.start"]?.toIntOrNull() ?: 1)
            if (fromPattern.isNotEmpty()) {
                AppLog.i("Plugin", "${fromPattern.size} páginas por patrón para ${chapter.url}: ${fromPattern.first()} … ${fromPattern.last()}")
                return fromPattern
            }
            AppLog.w("Plugin", "El patrón $pattern no dio páginas para ${chapter.url}; se lee el HTML")
        }
        val html = fetchHtml(chapter.url)
        val doc = Jsoup.parse(html, chapter.url)
        val sel = plugin.actions[Action.PAGES]?.selectors?.get("pages")
        val fromSel = sel?.let { s -> doc.select(s).mapNotNull { imageUrl(it) } }.orEmpty()
        return fromSel.ifEmpty { readerImages(doc) }.distinct().also {
            AppLog.i("Plugin", "${it.size} páginas desde HTML (${if (fromSel.isNotEmpty()) "selector $sel" else "heurística"}) para ${chapter.url}" +
                (it.firstOrNull()?.let { f -> ": $f …" } ?: ""))
        }
    }

    /**
     * Páginas por patrón de URL (ej. .../mangas/{slug}/{n}.jpg): el slug sale de la URL del
     * capítulo/título y se prueba 01, 02, 03... hasta que el servidor responda error.
     */
    private suspend fun pagesFromPattern(pattern: String, chapterUrl: String, pad: Int, start: Int): List<String> {
        val segs = Uri.parse(chapterUrl).pathSegments.filter { it.isNotBlank() }
        // la carpeta real del título se busca en su propia página (portada o primera imagen),
        // porque no siempre coincide con el slug de la URL
        val prefix = pattern.substringBefore("{slug}")
        val fromHtml = if ("{slug}" in pattern) runCatching {
            val html = fetchHtml(chapterUrl)
            Regex(Regex.escape(prefix) + "([^/\"'?#\\s]+)/").findAll(html.replace("\\/", "/"))
                .map { it.groupValues[1] }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        }.getOrNull() else null
        val slug = fromHtml ?: segs.lastOrNull() ?: return emptyList()
        AppLog.d("Plugin", "Carpeta del título: $slug (${if (fromHtml != null) "leída de la ficha" else "de la URL"})")
        val parent = segs.dropLast(1).lastOrNull().orEmpty()
        val out = mutableListOf<String>()
        var n = start
        var misses = 0
        while (out.size < 500) {
            val num = n.toString().padStart(pad, '0')
            val url = pattern.replace("{slug}", slug).replace("{parent}", parent).replace("{n}", num)
            if (Http.exists(url, referer = origin + "/")) { out += url; misses = 0 }
            else if (out.isEmpty() && n == start && start == 1 && misses == 0) { misses++ } // puede empezar en 00 o 02
            else break
            n++
        }
        if (out.isEmpty() && start == 1) {
            val zero = pattern.replace("{slug}", slug).replace("{parent}", parent).replace("{n}", "0".padStart(pad, '0'))
            if (Http.exists(zero, referer = origin + "/")) return pagesFromPattern(pattern, chapterUrl, pad, 0)
        }
        return out
    }

    // ------------------------------------------------------------ novelas
    suspend fun text(chapter: Chapter): List<String> {
        AppLog.i("Plugin", "Texto de ${chapter.url}")
        val html = fetchHtml(chapter.url)
        val doc = Jsoup.parse(html, chapter.url)
        val sel = plugin.actions[Action.PAGES]?.selectors?.get("text")
        val fromSel = sel?.let { s -> doc.select(s).map { it.text().trim() } }.orEmpty().filter { it.isNotEmpty() }
        if (fromSel.size >= 3) return fromSel
        // heurística: el contenedor con más texto en <p> directos
        val best = doc.select("article, main, section, div").maxByOrNull { el ->
            el.children().filter { it.tagName() == "p" }.sumOf { it.text().length }
        }
        return best?.children()?.filter { it.tagName() == "p" }?.map { it.text().trim() }?.filter { it.isNotEmpty() }.orEmpty()
    }

    /** Heurística: el contenedor con más <img> de contenido es el lector. */
    private fun readerImages(doc: Document): List<String> {
        val groups = doc.select("img").groupBy { img ->
            var p = img.parent()
            var k = 0
            while (p != null && p.childrenSize() < 3 && k < 3) { p = p.parent(); k++ }
            p
        }
        val best = groups.filterKeys { it != null }.maxByOrNull { it.value.size }?.value.orEmpty()
        return best.mapNotNull { imageUrl(it) }.filter { !it.contains("logo", true) && !it.contains("avatar", true) }
    }

    fun refererFor(url: String) = origin + "/"
}
