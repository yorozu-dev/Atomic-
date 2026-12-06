package dev.yorozu.atomic.plugin

import dev.yorozu.atomic.transformer.SiteType

/**
 * Plugin declarativo: se genera desde el transformador y se instala sin recompilar.
 * La lógica extra irá en un script JS opcional ejecutado en un motor embebido (QuickJS, fase 3).
 */
data class PluginManifest(
    val id: String,
    val name: String,
    val baseUrl: String,
    val type: SiteType,
    val version: Int = 1,
    val mode: Mode = Mode.API,
    val actions: Map<Action, Endpoint> = emptyMap(),
    val script: String? = null,
    val requiresAccount: Boolean = false,
    val iframeHosts: List<String> = emptyList(),  // servidores de video externos detectados
    val design: SiteDesign? = null                // colores, tarjetas y buscador leídos del sitio
) {
    enum class Mode { API, HTML }
    enum class Action { SEARCH, POPULAR, LATEST, DETAILS, CHAPTERS, PAGES, EPISODES, VIDEO_SOURCES, LOGIN, LIBRARY_SYNC }
}

data class Endpoint(
    val method: String,
    val urlTemplate: String,              // ej: https://site.com/api/search?q={query}&page={page}
    val headers: Map<String, String> = emptyMap(),
    val selectors: Map<String, String> = emptyMap() // modo HTML: campo -> selector CSS / JSONPath
)
