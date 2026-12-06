package dev.yorozu.atomic.transformer

import dev.yorozu.atomic.log.AppLog
import dev.yorozu.atomic.plugin.PluginManifest.Action

enum class SiteType(val label: String) {
    ANIME("Anime"), MOVIE("Película"), MANGA("Manga"), MANHWA("Manhwa"),
    NOVEL("Novela"), UNKNOWN("Desconocido")
}

data class DetectedEndpoint(
    val actions: Set<Action>,
    val method: String,
    val template: String,     // URL normalizada: ids -> {id}, búsqueda -> {query}
    val sample: String,       // URL real capturada
    val isJson: Boolean,
    val bodyPreview: String?,
    val selectors: Map<String, String> = emptyMap(),
    val note: String? = null,
    val match: String = template   // plantilla original del analizador (para reconocer correcciones)
) {
    val action: Action? get() = actions.firstOrNull()
}

data class AnalysisReport(
    val host: String,
    val type: SiteType,
    val viability: Int,
    val counts: Map<Kind, Int>,
    val endpoints: List<DetectedEndpoint>,
    val pages: List<DetectedEndpoint>,   // documentos HTML del sitio (modo scraping)
    val videoSources: List<String>,
    val iframes: List<String>,
    val missing: List<String>,
    val inlineReader: Boolean = false
) {
    val installable: Boolean get() = type != SiteType.UNKNOWN && (endpoints.isNotEmpty() || pages.isNotEmpty())
}

object SiteAnalyzer {
    private val animeWords = listOf("anime", "episod", "/ver/", "ep-")
    private val movieWords = listOf("pelicula", "movie", "film")
    private val manhwaWords = listOf("manhwa", "webtoon", "manhua")
    private val novelWords = listOf("novel", "novela", "lightnovel")
    private val staticExt = Regex("""\.(js|css|woff2?|ttf|svg|ico|map)(\?|$)""", RegexOption.IGNORE_CASE)

    private val actionRules: List<Pair<Action, Regex>> = listOf(
        Action.SEARCH to Regex("""search|buscar|busqueda|[?&](q|query|keyword|s)=|[?&](title|titulo|name)=[^&]""", RegexOption.IGNORE_CASE),
        Action.VIDEO_SOURCES to Regex("""m3u8|/source|/sources|/player|/embed|/stream|/video|/servers?|/watch/|/ver/""", RegexOption.IGNORE_CASE),
        Action.PAGES to Regex("""/pages?|/images|/reader|/read/|/leer""", RegexOption.IGNORE_CASE),
        Action.EPISODES to Regex("""episod""", RegexOption.IGNORE_CASE),
        Action.CHAPTERS to Regex("""chapter|capitulo|/chap""", RegexOption.IGNORE_CASE),
        Action.POPULAR to Regex("""popular|trending|top|ranking""", RegexOption.IGNORE_CASE),
        Action.LATEST to Regex("""latest|recent|nuevo|new|updates|ultimos|schedule|horario|calendar|airing""", RegexOption.IGNORE_CASE),
        Action.DETAILS to Regex("""/manga/|/anime/|/series/|/title/|/comic/|/novel/|/detail|/info|/obra""", RegexOption.IGNORE_CASE),
        Action.LOGIN to Regex("""login|signin|/auth(/|\?|$)|/session""", RegexOption.IGNORE_CASE),
        Action.LIBRARY_SYNC to Regex("""bookmark|favorit|library|biblioteca|follow|history""", RegexOption.IGNORE_CASE)
    )

    /** Endpoints que registran visitas o métricas: no devuelven contenido y no sirven al plugin. */
    private val trackingApi = Regex(
        """/views?(/|\?|$)|/view-?count|/hits?(/|\?|$)|/counter|/stats?(/|\?|$)|/track|/log(/|\?|$)|/ping|/heartbeat|/reactions?(/|\?|$)|/comments?(/|\?|$)|/likes?(/|\?|$)|/auth/check|/notifications?|admin-ajax\.php.*action=.*(view|count|visit)""",
        RegexOption.IGNORE_CASE)

    private val numberedImage = Regex("""^(.*/)([^/]*?)(\d+)\.(jpe?g|png|webp|avif|gif)$""", RegexOption.IGNORE_CASE)

    /** Clave de grupo para imágenes: misma carpeta + nombre numerado = misma serie (páginas de un capítulo). */
    fun imageGroup(url: String): String {
        val u = url.substringBefore('?')
        val m = numberedImage.find(u) ?: return u
        return m.groupValues[1] + m.groupValues[2] + "{n}." + m.groupValues[4]
    }

    /** Acción por la URL: primero lo que el usuario enseñó, luego las reglas fijas por palabra. */
    fun detectAction(url: String): Action? =
        LearnedRules.keywordAction(url)?.firstOrNull() ?: actionRules.firstOrNull { it.second.containsMatchIn(url) }?.first

    /** Normaliza la URL para usarla como plantilla. */
    fun template(url: String): String {
        val searchParam = Regex("""([?&](?:q|query|keyword|s|search)=)[^&]*""", RegexOption.IGNORE_CASE)
        val pageParam = Regex("""([?&]page=)\d+""", RegexOption.IGNORE_CASE)
        val epParam = Regex("""([?&](?:ep|episode|episodio|e)=)\d+""", RegexOption.IGNORE_CASE)
        return url
            .replace(Regex("""([?&])_=\d+&?"""), "$1").trimEnd('?', '&')
            .replace(searchParam, "$1{query}")
            .replace(pageParam, "$1{page}")
            .replace(epParam, "$1{ep}")
            .replace(Regex("""/\d+(?=/|\?|$)"""), "/{id}")
            .replace(Regex("""/[0-9a-f]{16,}(?=/|\?|$)""", RegexOption.IGNORE_CASE), "/{id}")
            // ids opacos de letras y números (miruro: /info/XD8XPqao7ASRqQ.../titulo)
            .replace(Regex("""/(?=[A-Za-z0-9_-]{16,}(?:/|\?|$))(?=[^/?]*\d)(?=[^/?]*[A-Z])[A-Za-z0-9_-]{16,}(?=/|\?|$)"""), "/{id}")
            // el título legible que va después de un id: /{id}/kimetsu-no-yaiba -> /{id}/{slug}
            .replace(Regex("""/\{id\}/[a-z0-9]+(?:-[a-z0-9]+)+(?=/|\?|$)"""), "/{id}/{slug}")
    }

    fun analyze(host: String, items: List<Captured>, profiles: List<PageProfile> = emptyList()): AnalysisReport {
        val clean = items.filter { !Domains.isAd(it.url) }
        val firstParty = clean.filter { Domains.sameSite(it.url, host) }
        val counts = clean.groupingBy { it.kind }.eachCount()

        // APIs: solo del sitio (incluye subdominios como api.sitio.com), sin estáticos
        val endpoints0 = firstParty
            .filter { it.kind == Kind.API_JSON && !staticExt.containsMatchIn(it.url) && !trackingApi.containsMatchIn(it.url) }
            .sortedByDescending { it.bodyPreview != null }
            .distinctBy { it.method + template(it.url) }
            .map {
                // un POST no se puede repetir como lectura: se lista pero sin acción de contenido
                val a = detectAction(it.url)?.takeIf { a -> it.method.equals("GET", true) || a == Action.LOGIN || a == Action.LIBRARY_SYNC }
                DetectedEndpoint(setOfNotNull(a), it.method, template(it.url), it.url,
                    it.contentType?.contains("json") == true || it.bodyPreview != null, it.bodyPreview)
            }
            .take(60)

        // Páginas HTML: se clasifican por su CONTENIDO (perfil del DOM), no solo por la URL
        val docUrls0 = (firstParty.filter { it.kind == Kind.DOCUMENT && !staticExt.containsMatchIn(it.url) }.map { it.url } +
            profiles.filter { Domains.sameSite(it.url, host) }.map { it.url }).distinct()
        val tpl = pageTemplates(docUrls0)
        // por plantilla se guarda el perfil más rico (todas las fichas de manga cuentan como una sola)
        val siteProfiles = profiles.filter { Domains.sameSite(it.url, host) }
            .groupBy { tpl[it.url] ?: template(it.url) }
            .mapValues { (_, list) -> list.maxBy { it.readerImages + it.chapterLinks + it.textLength / 1000 } }
        val pages0 = docUrls0
            .groupBy { tpl[it] ?: template(it) }
            .map { (t, urls) ->
                val prof = siteProfiles[t]
                classifyPage(prof?.url ?: urls.first(), prof).copy(template = t)
            }
        val imagePattern = detectImagePattern(clean, docUrls0)
        val pages1 = if (imagePattern != null && "{slug}" in imagePattern.template) {
            // las páginas salen del slug del título: la ficha ES el capítulo (uno por título)
            val hasChapterList = pages0.any { Action.CHAPTERS in it.actions && it.selectors["chapters"] != "@self" }
            pages0.map { e ->
                val listing = e.actions.any { it == Action.SEARCH || it == Action.POPULAR || it == Action.LATEST }
                if ("{slug}" !in e.template || listing) e
                else e.copy(
                    actions = linkedSetOf(Action.DETAILS) + (if (hasChapterList) e.actions - Action.PAGES else setOf(Action.CHAPTERS)),
                    selectors = e.selectors.filterKeys { !it.startsWith("pages") } + mapOf("title" to "h1", "cover" to "meta[property=og:image]@content") +
                        (if (hasChapterList) emptyMap() else mapOf("chapters" to "@self")),
                    note = if (hasChapterList) e.note else "Ficha: cada título es un capítulo; sus páginas se generan con el patrón"
                )
            }
        } else pages0
        // un capítulo con selector de capítulos (dropdown) no es la ficha si existe una ficha de verdad
        val realDetails = pages1.any { Action.CHAPTERS in it.actions && Action.PAGES !in it.actions &&
            it.actions.none { a -> a == Action.SEARCH || a == Action.POPULAR || a == Action.LATEST } }
        val pages1b = if (!realDetails) pages1 else pages1.map { e ->
            if (Action.PAGES in e.actions && Action.DETAILS in e.actions && e.selectors["chapters"] != "@self")
                e.copy(actions = linkedSetOf(Action.PAGES) + (e.actions - Action.DETAILS - Action.CHAPTERS),
                    selectors = e.selectors.filterKeys { it.startsWith("pages") || it == "text" },
                    note = "Capítulo (su lista de capítulos es solo el selector del lector)")
            else e
        }
        val pages2 = (listOfNotNull(imagePattern) + pages1b).take(40)

        // lo que el usuario corrigió a mano pesa más que cualquier deducción
        val siteRules = LearnedRules.siteRules(host)
        val used = HashSet<LearnedRules.Rule>()
        fun applyRules(list: List<DetectedEndpoint>): List<DetectedEndpoint> = list.mapNotNull { e ->
            val r = LearnedRules.forSite(host, e.method, e.template) ?: return@mapNotNull e
            used += r
            if (r.ignore) null
            else e.copy(actions = r.actions, template = r.template ?: e.template, match = r.match, note = "Corregido por ti" + (e.note?.let { " · $it" } ?: ""))
        }
        // reglas que no encajaron con nada visto ahora (ej. una petición que asignaste desde la lista)
        fun extra(api: Boolean) = siteRules.filter { it !in used && !it.ignore && it.api == api && it.actions.isNotEmpty() }.map { r ->
            DetectedEndpoint(r.actions, r.method, r.template ?: r.match, r.match, api, null, emptyMap(), "Añadido por ti", r.match)
        }
        val e1 = applyRules(endpoints0)
        val p1 = applyRules(pages2)
        val endpoints = (e1 + extra(true)).distinctBy { it.method + it.template }
        val pages = (p1 + extra(false)).distinctBy { it.method + it.template }
        val readerProfiles = siteProfiles.values.filter { isReader(it) }
        val avgTall = readerProfiles.map { it.tallRatio }.average().takeIf { !it.isNaN() } ?: 0.0

        // Video e iframes sí pueden ser de servidores externos (no anuncios)
        val videos = clean.filter { it.kind == Kind.VIDEO_STREAM || it.kind == Kind.VIDEO_FILE }.map { it.url }.distinct()
        val iframes = clean.filter { it.kind == Kind.IFRAME && !Domains.sameSite(it.url, host) }.map { it.url }.distinct()
        val images = firstParty.filter { it.kind == Kind.IMAGE }.sumOf { it.count } +
            clean.filter { it.kind == Kind.IMAGE && !Domains.sameSite(it.url, host) && "cdn" in it.url }.sumOf { it.count }
        // un iframe suelto (anuncio, comentarios) no convierte un sitio en anime: debe verse un reproductor
        // un video decorativo (promo de la portada) tampoco: si hay lectores de imágenes y ningún
        // stream real (m3u8/mpd), el sitio es de lectura
        val streams = clean.count { it.kind == Kind.VIDEO_STREAM }
        val promo = Regex("""promo|novedad|banner|intro|hero|background|bg[-_.]|trailer|teaser|loop""", RegexOption.IGNORE_CASE)
        val realVideos = videos.filter { !promo.containsMatchIn(it.substringAfterLast('/')) }
        val readingSite = readerProfiles.isNotEmpty() && streams == 0
        val hasVideo = !readingSite && (realVideos.isNotEmpty() ||
            siteProfiles.values.any { (it.videos > 0 || it.iframes > 0) && !isReader(it) && it.cardLinks < 8 })
        if (readingSite && videos.isNotEmpty()) AppLog.d("Analizador", "Video ignorado (sitio de lectura): ${videos.first()}")
        val urls = firstParty.joinToString(" ") { it.url.lowercase() } + " " + host.lowercase()

        val type = when {
            hasVideo && movieWords.any { it in urls } -> SiteType.MOVIE
            hasVideo -> SiteType.ANIME
            manhwaWords.any { it in urls } -> SiteType.MANHWA
            readerProfiles.isNotEmpty() && avgTall > 2.5 -> SiteType.MANHWA
            readerProfiles.isNotEmpty() || imagePattern != null -> SiteType.MANGA
            siteProfiles.values.any { it.textLength >= 3000 } -> SiteType.NOVEL
            novelWords.any { it in urls } -> SiteType.NOVEL
            images >= 15 -> SiteType.MANGA
            animeWords.any { it in urls } -> SiteType.ANIME
            movieWords.any { it in urls } -> SiteType.MOVIE
            else -> SiteType.UNKNOWN
        }

        val found = (endpoints + pages).flatMap { it.actions }.toSet()
        val inlineReader = pages.any { Action.PAGES in it.actions && Action.DETAILS in it.actions }
        val missing = buildList {
            if (endpoints.isEmpty()) add("No se vio API JSON del sitio: el plugin usará scraping HTML")
            if (Action.SEARCH !in found) add("Falta búsqueda: usa el buscador del sitio")
            when (type) {
                SiteType.ANIME, SiteType.MOVIE -> {
                    if (Action.EPISODES !in found && type == SiteType.ANIME) add("Falta lista de episodios: abre un título")
                    if (videos.isEmpty()) add("Aún no se capturó el stream: abre un episodio y dale play")
                }
                SiteType.MANGA, SiteType.MANHWA, SiteType.NOVEL -> {
                    if (Action.CHAPTERS !in found && !inlineReader) add("Falta lista de capítulos: abre un título")
                    if (Action.PAGES !in found && type != SiteType.NOVEL && images < 5) add("Abre un capítulo para detectar las páginas")
                }
                SiteType.UNKNOWN -> add("No se pudo identificar el tipo: navega más")
            }
        }

        var score = 10
        if (endpoints.isNotEmpty()) score += 25 else if (pages.isNotEmpty()) score += 10
        if (type != SiteType.UNKNOWN) score += 15
        score += found.size * 6
        if (videos.isNotEmpty() || images >= 5) score += 15
        score -= missing.size * 4

        AppLog.i("Analizador", "Análisis de $host: ${type.label}, viabilidad ${score.coerceIn(0, 100)}%, " +
            "${items.size} grupos, ${profiles.size} perfiles, ${used.size} reglas tuyas aplicadas")
        (endpoints.map { "API" to it } + pages.map { "HTML" to it }).forEach { (k, e) ->
            AppLog.d("Analizador", "$k ${e.actions.joinToString("+").ifEmpty { "?" }} ${e.method} ${e.template}" + (e.note?.let { " · $it" } ?: ""))
        }
        missing.forEach { AppLog.d("Analizador", "Falta: $it") }
        return AnalysisReport(host, type, score.coerceIn(0, 100), counts, endpoints, pages,
            videos.take(20), iframes.take(20), missing, inlineReader)
    }

    /** Un lector real: 3+ imágenes grandes numeradas en orden o servidas desde una misma carpeta. */
    fun isReader(p: PageProfile): Boolean =
        p.readerImages >= 3 && (p.sequential || p.sameDir >= 0.7) && !(p.cardLinks >= 8 && !p.sequential)

    /**
     * Agrupa URLs con la misma forma: /manga/slug-a/ y /manga/slug-b/ -> /manga/{slug}/.
     * Así las fichas o capítulos visitados se suman en una sola entrada en vez de desplazar a las demás.
     */
    fun pageTemplates(urls: List<String>): Map<String, String> {
        data class Shape(val origin: String, val segs: List<String>, val query: String)
        val shapes = urls.associateWith { u ->
            val t = template(u)
            val uri = android.net.Uri.parse(t)
            Shape("${uri.scheme}://${uri.host}", uri.pathSegments.filter { it.isNotBlank() }, uri.encodedQuery.orEmpty())
        }
        val out = HashMap<String, String>()
        shapes.entries.groupBy { (_, sh) ->
            // misma cantidad de segmentos, mismo primer segmento (salvo raíz /slug/) y mismos parámetros
            val q = sh.query.split('&').map { it.substringBefore('=') }.sorted().joinToString("&")
            "${sh.origin}|${sh.segs.size}|${if (sh.segs.size >= 2) sh.segs.first() else ""}|$q"
        }.forEach { (_, group) ->
            val segLists = group.map { it.value.segs }
            val n = segLists.first().size
            val distinct = group.map { it.key }.distinct().size
            val merged = (0 until n).map { i ->
                val values = segLists.map { it[i] }.distinct()
                if (values.size > 1 && distinct >= 2 && !(i == 0 && n >= 2)) "{slug}" else values.first()
            }
            group.forEach { (url, sh) ->
                val path = if (merged.isEmpty()) "/" else merged.joinToString("/", "/", if (url.substringBefore('?').endsWith("/")) "/" else "")
                out[url] = sh.origin + path + (if (sh.query.isNotEmpty()) "?" + sh.query else "")
            }
        }
        return out
    }

    /**
     * Páginas servidas por patrón: .../mangas/{slug}/01.jpg, 02.jpg... Si la carpeta coincide con el
     * slug de una ficha visitada, el plugin genera las URLs de las páginas sin leer el HTML.
     */
    fun detectImagePattern(items: List<Captured>, pageUrls: List<String>): DetectedEndpoint? {
        val slugs = pageUrls.flatMap { android.net.Uri.parse(it).pathSegments.filter { s -> s.length > 3 } }.toSet()
        data class Cand(val dir: String, val prefix: String, val ext: String, val nums: List<String>, val sample: String)
        val cands = items.filter { it.kind == Kind.IMAGE }
            .flatMap { c -> (c.samples.ifEmpty { listOf(c.url) }) }
            .mapNotNull { u -> numberedImage.find(u.substringBefore('?'))?.let { m -> m to u } }
            .groupBy { (m, _) -> m.groupValues[1] + "|" + m.groupValues[2] + "|" + m.groupValues[4] }
            .mapNotNull { (_, list) ->
                val m = list.first().first
                val nums = list.map { it.first.groupValues[3] }.distinct()
                if (nums.size < 3) null else Cand(m.groupValues[1], m.groupValues[2], m.groupValues[4], nums, list.first().second)
            }
        if (cands.isEmpty()) return null
        fun dirSlug(c: Cand) = c.dir.trimEnd('/').substringAfterLast('/')
        val best = cands.filter { dirSlug(it) in slugs }.maxByOrNull { it.nums.size }
            ?: cands.maxBy { it.nums.size }.takeIf { it.nums.size >= 5 } ?: return null
        val slug = dirSlug(best)
        val bySlug = slug in slugs || slugs.any { it.length > 5 && (slug in it || it in slug) }
        // la carpeta con nombre de título se vuelve variable: cada título tiene la suya
        val looksLikeSlug = Regex("""[a-z]""", RegexOption.IGNORE_CASE).containsMatchIn(slug) && slug.length >= 4 &&
            !Regex("""^(uploads?|images?|img|wp-content|files|media|\d{4})$""", RegexOption.IGNORE_CASE).matches(slug)
        val dirTpl = if (bySlug || looksLikeSlug) best.dir.trimEnd('/').substringBeforeLast('/') + "/{slug}/" else best.dir
        val widths = best.nums.map { it.length }.distinct()
        val pad = if (widths.size == 1 && best.nums.any { it.startsWith("0") }) widths.first() else 0
        val start = best.nums.minOf { it.toInt() }.coerceAtMost(1)
        val pattern = dirTpl + best.prefix + "{n}." + best.ext
        return DetectedEndpoint(setOf(Action.PAGES), "GET", pattern, best.sample, false, null,
            mapOf("pages.pattern" to pattern, "pages.pad" to pad.toString(), "pages.start" to start.toString()),
            if ("{slug}" in dirTpl) "Imágenes del lector: cada título usa su carpeta {slug} + número; el plugin lee la carpeta en la ficha"
            else "Imágenes del lector con patrón fijo")
    }

    /** Roles de una página según lo que contiene. Una página puede ser info + lector a la vez. */
    fun classifyPage(url: String, p: PageProfile?): DetectedEndpoint {
        val actions = linkedSetOf<Action>()
        val selectors = linkedMapOf<String, String>()
        var note: String? = null
        val byUrl = detectAction(url)
        if (p == null) {
            return DetectedEndpoint(setOfNotNull(byUrl), "GET", template(url), url, false, null)
        }
        // Listados (búsqueda, portada, populares): solo su acción + selector de tarjetas.
        // Sus tarjetas traen textos "Chapter N" e iframes de anuncios que NO son de esta página.
        val path = android.net.Uri.parse(url).path.orEmpty().trim('/')
        val isSearch = byUrl == Action.SEARCH
        val isListing = isSearch || path.isEmpty() || byUrl == Action.POPULAR || byUrl == Action.LATEST ||
            Regex("""^(page/\d+|category/.*|tag/.*|genre/.*|genero/.*)$""").matches(path) ||
            (p.cardLinks >= 8 && !isReader(p) && p.textLength < 3000 && (p.videos == 0 || (p.cardLinks >= 20 && p.chapterLinks < 20)))
        if (isListing) {
            when {
                byUrl != null && byUrl != Action.DETAILS -> actions += byUrl
                path.isEmpty() -> { actions += Action.POPULAR; actions += Action.LATEST }
                else -> actions += Action.LATEST
            }
            p.cardSelector?.let { selectors["items"] = it }
            return DetectedEndpoint(actions, "GET", template(url), url, false, null, selectors,
                "Listado: ${p.cardLinks} títulos")
        }

        val hasReader = isReader(p)
        val hasChapters = p.chapterLinks >= 2
        val hasText = p.textLength >= 3000
        // el <video> de una página con lector o lista de capítulos suele ser decorativo
        val hasVideo = p.iframes > 0 && !hasReader || p.videos > 0 && !hasReader && p.chapterLinks < 20

        if (byUrl == Action.DETAILS || (hasChapters && hasReader) || (hasReader && p.title.isNotBlank() && byUrl != Action.PAGES)) {
            actions += Action.DETAILS
            selectors["title"] = "h1"
            selectors["cover"] = "meta[property=og:image]@content"
        }
        if (hasChapters) {
            actions += Action.CHAPTERS
            p.chapterSelector?.let { selectors["chapters"] = it }
        }
        if (hasReader) {
            actions += Action.PAGES
            p.readerSelector?.let { selectors["pages"] = it }
            selectors["pages.attr"] = "src|data-src|data-lazy-src|data-original"
            if (!hasChapters) {
                // capítulo único (oneshot) mostrado en la misma página de info
                actions += Action.CHAPTERS
                selectors["chapters"] = "@self"
                note = "Lector incrustado: la página de info contiene el capítulo" +
                    (if (p.readerModes) " (modos paginado y cascada)" else "")
            }
        }
        if (hasText && !hasReader) {
            actions += Action.PAGES
            p.textSelector?.let { selectors["text"] = it }
        }
        if (hasVideo) {
            actions += Action.VIDEO_SOURCES
            selectors["video"] = "video source[src], video[src], iframe[src]"
        }
        if (actions.isEmpty() && byUrl != null) actions += byUrl
        return DetectedEndpoint(actions, "GET", template(url), url, false, null, selectors, note)
    }
}
