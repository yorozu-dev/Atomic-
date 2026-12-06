package dev.yorozu.atomic.transformer

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.mutableStateListOf
import dev.yorozu.atomic.log.AppLog
import dev.yorozu.atomic.plugin.PluginManifest.Action
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Lo que el usuario le enseña al analizador.
 *  - Regla de sitio: "en este sitio, esta plantilla es LATEST" (o se ignora, o cambia su plantilla).
 *  - Palabra global: "una URL con /uploads/ suele ser LATEST" — se usa como pista en cualquier sitio,
 *    pero lo que se ve en el DOM y las reglas del propio sitio pesan más.
 */
object LearnedRules {
    data class Rule(
        val site: String,
        val method: String,
        val match: String,            // plantilla que generó el analizador
        val actions: Set<Action>,
        val ignore: Boolean = false,
        val template: String? = null, // plantilla corregida a mano
        val api: Boolean = false,     // vino de una API JSON (va con los endpoints, no con las páginas)
        val time: Long = System.currentTimeMillis()
    )
    data class Keyword(val word: String, val actions: Set<Action>, val time: Long = System.currentTimeMillis())

    val rules = mutableStateListOf<Rule>()
    val keywords = mutableStateListOf<Keyword>()
    private var file: File? = null

    /** Segmentos que no dicen nada del contenido y no sirven como palabra clave. */
    private val boring = setOf("wp-content", "wp-json", "wp-includes", "api", "v1", "v2", "v3", "v4", "en", "es",
        "public", "static", "assets", "cdn", "www", "index.php", "ajax", "graphql", "rest", "app")

    fun init(context: Context) {
        if (file != null) return
        file = File(context.filesDir, "learned_rules.json")
        runCatching {
            val j = JSONObject(file!!.readText())
            j.optJSONArray("rules")?.let { a -> (0 until a.length()).forEach { i -> ruleFrom(a.getJSONObject(i))?.let { rules += it } } }
            j.optJSONArray("keywords")?.let { a ->
                (0 until a.length()).forEach { i ->
                    val o = a.getJSONObject(i)
                    keywords += Keyword(o.getString("word"), actions(o.optJSONArray("actions")), o.optLong("time"))
                }
            }
        }
        // limpieza: una palabra global que dice "ficha/capítulos/páginas" rompe otros sitios, y una
        // imagen nunca es ficha ni listado
        val img = Regex("""\.(jpe?g|png|webp|gif|avif)(\?|$)""", RegexOption.IGNORE_CASE)
        val structural = setOf(Action.DETAILS, Action.CHAPTERS, Action.PAGES, Action.LIBRARY_SYNC, Action.VIDEO_SOURCES)
        val badK = keywords.filter { k -> k.actions.any { it in structural } }
        val badR = rules.filter { r -> img.containsMatchIn(r.template ?: r.match) && r.actions.any { it != Action.PAGES } && !r.ignore }
        if (badK.isNotEmpty() || badR.isNotEmpty()) {
            keywords.removeAll(badK); rules.removeAll(badR)
            AppLog.w("Reglas", "Se quitaron ${badK.size} palabras globales y ${badR.size} reglas incompatibles: " +
                (badK.map { "/${it.word}/" } + badR.map { it.match }).joinToString())
            save()
        }
        AppLog.i("Reglas", "Cargadas ${rules.size} reglas de sitio y ${keywords.size} palabras aprendidas")
    }

    /** ¿La plantilla del analizador encaja con la de la regla? Variables {x} encajan con cualquier segmento. */
    fun sameShape(a: String, b: String): Boolean {
        if (a.equals(b, true)) return true
        val ua = Uri.parse(a); val ub = Uri.parse(b)
        if (!ua.host.equals(ub.host, true)) return false
        val sa = ua.pathSegments.filter { it.isNotBlank() }; val sb = ub.pathSegments.filter { it.isNotBlank() }
        if (sa.size != sb.size) return false
        val qa = ua.queryParameterNames.sorted(); val qb = ub.queryParameterNames.sorted()
        if (qa != qb) return false
        return sa.indices.all { i ->
            val x = sa[i]; val y = sb[i]
            x.equals(y, true) || (x.startsWith("{") && x.endsWith("}")) || (y.startsWith("{") && y.endsWith("}")) ||
                // nombre de archivo numerado: {n}.jpg encaja con 02.jpg
                Regex("""\{\w+\}""").replace(x, "\\\\d+").let { r -> runCatching { Regex(r).matches(y) }.getOrDefault(false) } ||
                Regex("""\{\w+\}""").replace(y, "\\\\d+").let { r -> runCatching { Regex(r).matches(x) }.getOrDefault(false) }
        }
    }

    fun forSite(host: String, method: String, template: String): Rule? {
        val site = Domains.site(host)
        return rules.lastOrNull { it.site == site && it.method.equals(method, true) && sameShape(it.match, template) }
    }

    fun siteRules(host: String): List<Rule> = Domains.site(host).let { s -> rules.filter { it.site == s } }

    /** Palabra clave más distintiva de una plantilla: el primer segmento literal con contenido. */
    fun keywordOf(template: String): String? =
        Uri.parse(template).pathSegments.map { it.lowercase() }.firstOrNull { s ->
            s.isNotBlank() && '{' !in s && s !in boring && !Regex("""^\d+$""").matches(s) && '.' !in s && s.length in 2..30
        }

    /** Pista global aprendida para una URL (se mira antes que las reglas fijas por palabra). */
    fun keywordAction(url: String): Set<Action>? {
        if (keywords.isEmpty()) return null
        val segs = Uri.parse(url).pathSegments.map { it.lowercase() }.toSet()
        return keywords.lastOrNull { it.word in segs }?.actions
    }

    fun learn(host: String, method: String, match: String, actions: Set<Action>, ignore: Boolean,
              template: String?, api: Boolean, global: Boolean) {
        val site = Domains.site(host)
        rules.removeAll { it.site == site && it.method.equals(method, true) && sameShape(it.match, match) }
        val r = Rule(site, method.uppercase(), match, actions, ignore, template?.takeIf { it.isNotBlank() && it != match }, api)
        rules += r
        AppLog.i("Reglas", "Aprendido en $site: $method $match → ${if (ignore) "IGNORAR" else actions.joinToString("+")}" +
            (r.template?.let { " · plantilla $it" } ?: ""))
        if (global && !ignore && actions.isNotEmpty() && actions.none { it == Action.DETAILS || it == Action.CHAPTERS || it == Action.PAGES }) keywordOf(r.template ?: match)?.let { w ->
            keywords.removeAll { it.word == w }
            keywords += Keyword(w, actions)
            AppLog.i("Reglas", "Palabra global aprendida: /$w/ → ${actions.joinToString("+")}")
        }
        save()
    }

    fun remove(r: Rule) { rules.remove(r); AppLog.i("Reglas", "Regla borrada: ${r.site} ${r.match}"); save() }
    fun remove(k: Keyword) { keywords.remove(k); AppLog.i("Reglas", "Palabra borrada: ${k.word}"); save() }

    private fun save() {
        val f = file ?: return
        val j = JSONObject()
        j.put("rules", JSONArray().apply {
            rules.forEach { r ->
                put(JSONObject().apply {
                    put("site", r.site); put("method", r.method); put("match", r.match)
                    put("actions", JSONArray(r.actions.map { it.name })); put("ignore", r.ignore)
                    r.template?.let { put("template", it) }; put("api", r.api); put("time", r.time)
                })
            }
        })
        j.put("keywords", JSONArray().apply {
            keywords.forEach { k -> put(JSONObject().apply { put("word", k.word); put("actions", JSONArray(k.actions.map { it.name })); put("time", k.time) }) }
        })
        runCatching { f.writeText(j.toString(2)) }.onFailure { AppLog.e("Reglas", "No se pudieron guardar", it) }
    }

    private fun actions(a: JSONArray?): Set<Action> =
        (0 until (a?.length() ?: 0)).mapNotNull { runCatching { Action.valueOf(a!!.getString(it)) }.getOrNull() }.toCollection(linkedSetOf())

    private fun ruleFrom(o: JSONObject): Rule? = runCatching {
        Rule(o.getString("site"), o.optString("method", "GET"), o.getString("match"), actions(o.optJSONArray("actions")),
            o.optBoolean("ignore"), o.optString("template").takeIf { it.isNotBlank() }, o.optBoolean("api"), o.optLong("time"))
    }.getOrNull()
}
