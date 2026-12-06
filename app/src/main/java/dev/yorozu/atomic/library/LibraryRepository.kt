package dev.yorozu.atomic.library

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class LibraryEntry(
    val pluginId: String,
    val title: String,
    val url: String,
    val cover: String?,
    val lastChapterUrl: String? = null,
    val lastChapterName: String? = null,
    val lastPage: Int = 0,
    val updatedAt: Long = System.currentTimeMillis()
)

/** Biblioteca local en JSON (pasará a Room cuando sincronicemos con las cuentas). */
object LibraryRepository {
    val entries = mutableStateListOf<LibraryEntry>()
    private var file: File? = null

    fun init(context: Context) {
        if (file != null) return
        file = File(context.filesDir, "library.json")
        entries.clear()
        runCatching {
            val arr = JSONArray(file!!.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                entries += LibraryEntry(
                    o.getString("pluginId"), o.getString("title"), o.getString("url"),
                    o.optString("cover").ifEmpty { null },
                    o.optString("lastChapterUrl").ifEmpty { null },
                    o.optString("lastChapterName").ifEmpty { null },
                    o.optInt("lastPage"), o.optLong("updatedAt")
                )
            }
        }
        entries.sortByDescending { it.updatedAt }
    }

    fun contains(url: String) = entries.any { it.url == url }
    fun get(url: String) = entries.firstOrNull { it.url == url }

    fun toggle(entry: LibraryEntry) {
        if (contains(entry.url)) entries.removeAll { it.url == entry.url } else entries.add(0, entry)
        save()
    }

    fun saveProgress(url: String, chapterUrl: String, chapterName: String, page: Int) {
        val i = entries.indexOfFirst { it.url == url }
        if (i < 0) return
        val e = entries.removeAt(i).copy(lastChapterUrl = chapterUrl, lastChapterName = chapterName,
            lastPage = page, updatedAt = System.currentTimeMillis())
        entries.add(0, e)
        save()
    }

    private fun save() {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(JSONObject().apply {
                put("pluginId", e.pluginId); put("title", e.title); put("url", e.url)
                put("cover", e.cover ?: ""); put("lastChapterUrl", e.lastChapterUrl ?: "")
                put("lastChapterName", e.lastChapterName ?: ""); put("lastPage", e.lastPage)
                put("updatedAt", e.updatedAt)
            })
        }
        file?.writeText(arr.toString())
    }
}
