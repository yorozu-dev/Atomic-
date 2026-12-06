package dev.yorozu.atomic.ui

import androidx.compose.runtime.mutableStateListOf
import dev.yorozu.atomic.loader.Chapter
import dev.yorozu.atomic.loader.MangaItem
import dev.yorozu.atomic.plugin.PluginManifest

sealed interface Route {
    data class Browse(val plugin: PluginManifest) : Route
    data class Details(val plugin: PluginManifest, val item: MangaItem) : Route
    data class Player(val plugin: PluginManifest, val item: MangaItem, val episodes: List<Chapter>, val index: Int) : Route
    data class Reader(val plugin: PluginManifest, val item: MangaItem, val chapters: List<Chapter>, val index: Int, val startPage: Int = 0) : Route
}

/** Pila de navegación simple encima de las pestañas. */
object Nav {
    val stack = mutableStateListOf<Route>()
    fun push(r: Route) { stack += r }
    fun pop(): Boolean = if (stack.isEmpty()) false else { stack.removeAt(stack.lastIndex); true }
    fun replaceTop(r: Route) { if (stack.isNotEmpty()) stack[stack.lastIndex] = r else stack += r }
}
