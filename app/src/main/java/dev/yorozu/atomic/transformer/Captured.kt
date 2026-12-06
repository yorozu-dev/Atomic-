package dev.yorozu.atomic.transformer

/** Tipo de recurso detectado en una petición. */
enum class Kind { VIDEO_STREAM, VIDEO_FILE, IFRAME, IMAGE, API_JSON, DOCUMENT, SCRIPT, OTHER }

/** Una petición o recurso capturado mientras el usuario navega. */
data class Captured(
    val url: String,
    val method: String,
    val kind: Kind,
    val mainFrame: Boolean,
    val source: String,              // "intercept", "fetch", "xhr", "dom"
    val headers: Map<String, String> = emptyMap(),
    val contentType: String? = null,
    val bodyPreview: String? = null, // primeros KB de respuestas JSON
    val time: Long = System.currentTimeMillis()
)

object Classifier {
    private val img = Regex("""\.(jpe?g|png|webp|avif|gif)(\?|$)""", RegexOption.IGNORE_CASE)
    private val videoFile = Regex("""\.(mp4|webm|mkv)(\?|$)""", RegexOption.IGNORE_CASE)

    fun classify(url: String, contentType: String?, hint: String?): Kind {
        val u = url.lowercase()
        val ct = contentType?.lowercase().orEmpty()
        return when {
            ".m3u8" in u || ".mpd" in u || "mpegurl" in ct || "dash+xml" in ct -> Kind.VIDEO_STREAM
            videoFile.containsMatchIn(u) || ct.startsWith("video/") || hint == "video" -> Kind.VIDEO_FILE
            hint == "iframe" -> Kind.IFRAME
            img.containsMatchIn(u) || ct.startsWith("image/") || hint == "img" -> Kind.IMAGE
            "json" in ct || hint == "fetch" || hint == "xhr" -> Kind.API_JSON
            ct.startsWith("text/html") || hint == "document" -> Kind.DOCUMENT
            u.substringBefore('?').endsWith(".js") || hint == "script" -> Kind.SCRIPT
            else -> Kind.OTHER
        }
    }
}
