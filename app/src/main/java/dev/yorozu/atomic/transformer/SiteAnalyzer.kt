package dev.yorozu.atomic.transformer

enum class SiteType(val label: String) {
    ANIME("Anime"), MOVIE("Película"), MANGA("Manga"), MANHWA("Manhwa"),
    NOVEL("Novela"), UNKNOWN("Desconocido")
}

data class AnalysisReport(
    val type: SiteType,
    val viability: Int,          // 0..100
    val counts: Map<Kind, Int>,
    val apiEndpoints: List<String>,
    val videoSources: List<String>,
    val iframes: List<String>,
    val missing: List<String>
)

/** Heurísticas v1: se refinarán con la detección de acciones (fase 4). */
object SiteAnalyzer {
    private val animeWords = listOf("anime", "episod", "capitulo", "ep-")
    private val movieWords = listOf("pelicula", "movie", "film")
    private val manhwaWords = listOf("manhwa", "webtoon", "manhua")
    private val novelWords = listOf("novel", "novela", "chapter-text", "lightnovel")

    fun analyze(host: String, items: List<Captured>): AnalysisReport {
        val counts = items.groupingBy { it.kind }.eachCount()
        val urls = items.joinToString(" ") { it.url.lowercase() } + " " + host.lowercase()
        val apis = items.filter { it.kind == Kind.API_JSON }.map { it.url.substringBefore('?') }.distinct()
        val videos = items.filter { it.kind == Kind.VIDEO_STREAM || it.kind == Kind.VIDEO_FILE }.map { it.url }.distinct()
        val iframes = items.filter { it.kind == Kind.IFRAME }.map { it.url }.distinct()
        val images = counts[Kind.IMAGE] ?: 0
        val hasVideo = videos.isNotEmpty() || iframes.isNotEmpty()

        val type = when {
            hasVideo && movieWords.any { it in urls } -> SiteType.MOVIE
            hasVideo -> SiteType.ANIME
            manhwaWords.any { it in urls } -> SiteType.MANHWA
            novelWords.any { it in urls } -> SiteType.NOVEL
            images >= 15 -> SiteType.MANGA
            animeWords.any { it in urls } -> SiteType.ANIME
            else -> SiteType.UNKNOWN
        }

        val missing = buildList {
            if (apis.isEmpty()) add("No se vio API JSON: el plugin usará scraping HTML")
            if (type in listOf(SiteType.ANIME, SiteType.MOVIE) && videos.isEmpty())
                add("Aún no se capturó el stream: abre un episodio y dale play")
            if (type in listOf(SiteType.MANGA, SiteType.MANHWA) && images < 5)
                add("Abre un capítulo para detectar las páginas")
            if (type == SiteType.UNKNOWN) add("Navega más: busca, abre un título y un capítulo")
        }

        var score = 20
        if (apis.isNotEmpty()) score += 30
        if (type != SiteType.UNKNOWN) score += 20
        if (videos.isNotEmpty() || images >= 5) score += 30
        score -= missing.size * 5

        return AnalysisReport(type, score.coerceIn(0, 100), counts, apis.take(30), videos.take(20), iframes.take(20), missing)
    }
}
