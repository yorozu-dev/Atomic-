package dev.yorozu.atomic.transformer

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
    val note: String? = null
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
        Action.SEARCH to Regex("""search|buscar|busqueda|[?&](q|query|keyword|s)=""", RegexOption.IGNORE_CASE),
        Action.VIDEO_SOURCES to Regex("""m3u8|/source|/sources|/player|/embed|/stream|/video|/servers?""", RegexOption.IGNORE_CASE),
        Action.PAGES to Regex("""/pages?|/images|/reader|/read/|/leer""", RegexOption.IGNORE_CASE),
        Action.EPISODES to Regex("""episod""", RegexOption.IGNORE_CASE),
        Action.CHAPTERS to Regex("""chapter|capitulo|/chap""", RegexOption.IGNORE_CASE),
        Action.POPULAR to Regex("""popular|trending|top|ranking""", RegexOption.IGNORE_CASE),
        Action.LATEST to Regex("""latest|recent|nuevo|new|updates|ultimos""", RegexOption.IGNORE_CASE),
        Action.DETAILS to Regex("""/manga/|/anime/|/series/|/title/|/comic/|/novel/|/detail|/info|/obra""", RegexOption.IGNORE_CASE),
        Action.LOGIN to Regex("""login|signin|auth|session""", RegexOption.IGNORE_CASE),
        Action.LIBRARY_SYNC to Regex("""bookmark|favorit|library|biblioteca|follow|history""", RegexOption.IGNORE_CASE)
    )

    fun detectAction(url: String): Action? = actionRules.firstOrNull { it.second.containsMatchIn(url) }?.first

    /** Normaliza la URL para usarla como plantilla. */
    fun template(url: String): String {
        val searchParam = Regex("""([?&](?:q|query|keyword|s|search)=)[^&]*""", RegexOption.IGNORE_CASE)
        val pageParam = Regex("""([?&]page=)\d+""", RegexOption.IGNORE_CASE)
        return url
            .replace(searchParam, "$1{query}")
            .replace(pageParam, "$1{page}")
            .replace(Regex("""/\d+(?=/|\?|$)"""), "/{id}")
            .replace(Regex("""/[0-9a-f]{16,}(?=/|\?|$)""", RegexOption.IGNORE_CASE), "/{id}")
    }

    fun analyze(host: String, items: List<Captured>, profiles: List<PageProfile> = emptyList()): AnalysisReport {
        val clean = items.filter { !Domains.isAd(it.url) }
        val firstParty = clean.filter { Domains.sameSite(it.url, host) }
        val counts = clean.groupingBy { it.kind }.eachCount()

        // APIs: solo del sitio (incluye subdominios como api.sitio.com), sin estáticos
        val endpoints = firstParty
            .filter { it.kind == Kind.API_JSON && !staticExt.containsMatchIn(it.url) }
            .sortedByDescending { it.bodyPreview != null }
            .distinctBy { it.method + template(it.url) }
            .map { DetectedEndpoint(setOfNotNull(detectAction(it.url)), it.method, template(it.url), it.url,
                it.contentType?.contains("json") == true || it.bodyPreview != null, it.bodyPreview) }
            .take(40)

        // Páginas HTML: se clasifican por su CONTENIDO (perfil del DOM), no solo por la URL
        val siteProfiles = profiles.filter { Domains.sameSite(it.url, host) }
            .groupBy { template(it.url) }
            .mapValues { (_, list) -> list.maxBy { it.readerImages + it.chapterLinks + it.textLength / 1000 } }
        val docUrls = firstParty.filter { it.kind == Kind.DOCUMENT }.map { it.url } + siteProfiles.values.map { it.url }
        val pages = docUrls
            .distinctBy { template(it) }
            .map { url -> classifyPage(url, siteProfiles[template(url)]) }
            .take(20)
        val readerProfiles = siteProfiles.values.filter { it.readerImages >= 3 }
        val avgTall = readerProfiles.map { it.tallRatio }.average().takeIf { !it.isNaN() } ?: 0.0

        // Video e iframes sí pueden ser de servidores externos (no anuncios)
        val videos = clean.filter { it.kind == Kind.VIDEO_STREAM || it.kind == Kind.VIDEO_FILE }.map { it.url }.distinct()
        val iframes = clean.filter { it.kind == Kind.IFRAME && !Domains.sameSite(it.url, host) }.map { it.url }.distinct()
        val images = firstParty.count { it.kind == Kind.IMAGE } +
            clean.count { it.kind == Kind.IMAGE && !Domains.sameSite(it.url, host) && "cdn" in it.url }
        // un iframe suelto (anuncio, comentarios) no convierte un sitio en anime: debe verse un reproductor
        val hasVideo = videos.isNotEmpty() ||
            siteProfiles.values.any { (it.videos > 0 || it.iframes > 0) && it.readerImages < 3 && it.cardLinks < 8 }
        val urls = firstParty.joinToString(" ") { it.url.lowercase() } + " " + host.lowercase()

        val type = when {
            hasVideo && movieWords.any { it in urls } -> SiteType.MOVIE
            hasVideo -> SiteType.ANIME
            manhwaWords.any { it in urls } -> SiteType.MANHWA
            readerProfiles.isNotEmpty() && avgTall > 2.5 -> SiteType.MANHWA
            readerProfiles.isNotEmpty() -> SiteType.MANGA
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

        return AnalysisReport(host, type, score.coerceIn(0, 100), counts, endpoints, pages,
            videos.take(20), iframes.take(20), missing, inlineReader)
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
        val isListing = isSearch || byUrl == Action.POPULAR || byUrl == Action.LATEST ||
            (p.cardLinks >= 8 && p.readerImages < 3 && p.textLength < 3000 && p.videos == 0)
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

        val hasReader = p.readerImages >= 3
        val hasChapters = p.chapterLinks >= 2
        val hasText = p.textLength >= 3000
        val hasVideo = p.videos > 0 || p.iframes > 0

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
