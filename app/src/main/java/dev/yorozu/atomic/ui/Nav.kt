package dev.yorozu.atomic.ui

import androidx.compose.runtime.mutableStateListOf
import dev.yorozu.atomic.loader.Chapter
import dev.yorozu.atomic.loader.MangaItem
import dev.yorozu.atomic.plugin.PluginManifest
import dev.yorozu.atomic.log.AppLog

sealed interface Route {
    data class Browse(val plugin: PluginManifest) : Route
    data class Details(val plugin: PluginManifest, val item: MangaItem) : Route
    data class Player(val plugin: PluginManifest, val item: MangaItem, val episodes: List<Chapter>, val index: Int) : Route
    data class Reader(val plugin: PluginManifest, val item: MangaItem, val chapters: List<Chapter>, val index: Int, val startPage: Int = 0) : Route
}

/** Pila de navegación simple encima de las pestañas. */
object Nav {
    val stack = mutableStateListOf<Route>()
    private fun name(r: Route): String = when (r) {
        is Route.Browse -> "Explorar ${r.plugin.name}"
        is Route.Details -> "Ficha ${r.item.title} (${r.item.url})"
        is Route.Player -> "Reproductor ${r.item.title} ep ${r.index + 1}: ${r.episodes.getOrNull(r.index)?.url}"
        is Route.Reader -> "Lector ${r.item.title} cap ${r.index + 1}: ${r.chapters.getOrNull(r.index)?.url}"
    }
    fun push(r: Route) { AppLog.i("Nav", "Abrir ${name(r)}"); stack += r }
    fun pop(): Boolean = if (stack.isEmpty()) false else { AppLog.i("Nav", "Atrás desde ${name(stack.last())}"); stack.removeAt(stack.lastIndex); true }
    fun replaceTop(r: Route) {
        AppLog.i("Nav", "Cambiar a ${name(r)}")
        if (stack.isNotEmpty()) stack[stack.lastIndex] = r else stack += r
    }
}
