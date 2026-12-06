package dev.yorozu.atomic.plugin

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import dev.yorozu.atomic.transformer.AnalysisReport
import dev.yorozu.atomic.transformer.Domains
import dev.yorozu.atomic.transformer.SiteType
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import dev.yorozu.atomic.log.AppLog

/** Guarda los plugins como JSON en el almacenamiento privado de la app. */
object PluginRepository {
    val installed = mutableStateListOf<PluginManifest>()
    private var dir: File? = null

    fun init(context: Context) {
        if (dir != null) return
        dir = File(context.filesDir, "plugins").apply { mkdirs() }
        installed.clear()
        AppLog.d("Plugins", "Cargando plugins de ${dir!!.path}")
        dir!!.listFiles { f -> f.extension == "json" }?.forEach { f ->
            runCatching { fromJson(JSONObject(f.readText())) }.getOrNull()?.let { installed += it }
        }
    }

    fun buildFrom(report: AnalysisReport, baseUrl: String): PluginManifest {
        val site = Domains.site(report.host)
        val actions = LinkedHashMap<PluginManifest.Action, Endpoint>()
        // APIs primero; páginas HTML rellenan lo que falte
        // lo corregido por el usuario va primero para que no lo tape una deducción
        (report.endpoints + report.pages).sortedBy { if (it.note?.startsWith("Corregido") == true || it.note == "Añadido por ti") 0 else 1 }.forEach { e ->
            val isImage = Regex("""\.(jpe?g|png|webp|gif|avif)(\?|$)""", RegexOption.IGNORE_CASE).containsMatchIn(e.template)
            e.actions.forEach { a ->
                // una imagen solo puede ser una página del lector
                if (isImage && a != PluginManifest.Action.PAGES) { AppLog.w("Plugins", "Se descarta ${a.name} para una imagen: ${e.template}"); return@forEach }
                if (a !in actions) {
                    val sel = e.selectors.filterKeys { k ->
                        when (a) {
                            PluginManifest.Action.PAGES -> k.startsWith("pages") || k == "text"
                            PluginManifest.Action.CHAPTERS -> k == "chapters"
                            PluginManifest.Action.DETAILS -> k == "title" || k == "cover"
                            PluginManifest.Action.VIDEO_SOURCES -> k == "video"
                            PluginManifest.Action.SEARCH, PluginManifest.Action.POPULAR,
                            PluginManifest.Action.LATEST -> k == "items"
                            else -> false
                        }
                    }
                    actions[a] = Endpoint(e.method, e.template, selectors = sel)
                }
            }
        }
        report.videoSources.firstOrNull()?.let {
            actions.putIfAbsent(PluginManifest.Action.VIDEO_SOURCES, Endpoint("GET", it))
        }
        return PluginManifest(
            id = site.replace('.', '_'),
            name = site.substringBefore('.').replaceFirstChar { it.uppercase() },
            baseUrl = baseUrl,
            type = report.type,
            mode = if (report.endpoints.isNotEmpty()) PluginManifest.Mode.API else PluginManifest.Mode.HTML,
            actions = actions,
            iframeHosts = report.iframes.map { Domains.host(it) }.distinct()
        )
    }

    fun install(p: PluginManifest) {
        val existing = installed.indexOfFirst { it.id == p.id }
        val toSave = if (existing >= 0) p.copy(version = installed[existing].version + 1, design = p.design ?: installed[existing].design) else p
        File(dir, "${p.id}.json").writeText(toJson(toSave).toString(2))
        if (existing >= 0) installed[existing] = toSave else installed += toSave
    }

    fun updateDesign(id: String, d: SiteDesign) {
        val i = installed.indexOfFirst { it.id == id }
        if (i < 0) return
        val p = installed[i].copy(design = d, name = d.name?.takeIf { it.length in 2..24 && !it.contains("http") } ?: installed[i].name)
        File(dir, "${p.id}.json").writeText(toJson(p).toString(2))
        installed[i] = p
    }

    fun uninstall(p: PluginManifest) {
        AppLog.i("Plugins", "Desinstalado ${p.name}")
        File(dir, "${p.id}.json").delete()
        installed.removeAll { it.id == p.id }
    }

    fun toJson(p: PluginManifest): JSONObject = JSONObject().apply {
        put("id", p.id); put("name", p.name); put("baseUrl", p.baseUrl)
        put("type", p.type.name); put("version", p.version); put("mode", p.mode.name)
        put("requiresAccount", p.requiresAccount)
        p.script?.let { put("script", it) }
        put("iframeHosts", JSONArray(p.iframeHosts))
        p.design?.let { put("design", it.toJson()) }
        put("actions", JSONObject().apply {
            p.actions.forEach { (a, e) ->
                put(a.name, JSONObject().apply {
                    put("method", e.method); put("url", e.urlTemplate)
                    put("headers", JSONObject(e.headers)); put("selectors", JSONObject(e.selectors))
                })
            }
        })
    }

    private fun JSONObject.toStringMap(): Map<String, String> =
        keys().asSequence().associateWith { optString(it) }

    fun fromJson(j: JSONObject): PluginManifest {
        val acts = j.optJSONObject("actions")
        val actions = LinkedHashMap<PluginManifest.Action, Endpoint>()
        acts?.keys()?.forEach { k ->
            val a = runCatching { PluginManifest.Action.valueOf(k) }.getOrNull() ?: return@forEach
            val e = acts.getJSONObject(k)
            actions[a] = Endpoint(
                e.optString("method", "GET"), e.optString("url"),
                e.optJSONObject("headers")?.toStringMap() ?: emptyMap(),
                e.optJSONObject("selectors")?.toStringMap() ?: emptyMap()
            )
        }
        val hosts = j.optJSONArray("iframeHosts")
        return PluginManifest(
            id = j.getString("id"), name = j.optString("name"), baseUrl = j.optString("baseUrl"),
            type = runCatching { SiteType.valueOf(j.optString("type")) }.getOrDefault(SiteType.UNKNOWN),
            version = j.optInt("version", 1),
            mode = runCatching { PluginManifest.Mode.valueOf(j.optString("mode")) }.getOrDefault(PluginManifest.Mode.API),
            actions = actions,
            script = if (j.has("script")) j.getString("script") else null,
            requiresAccount = j.optBoolean("requiresAccount"),
            iframeHosts = (0 until (hosts?.length() ?: 0)).map { hosts!!.getString(it) },
            design = SiteDesign.fromJson(j.optJSONObject("design"))
        )
    }
}
