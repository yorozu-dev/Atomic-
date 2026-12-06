package dev.yorozu.atomic.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.yorozu.atomic.loader.MangaItem
import dev.yorozu.atomic.plugin.PluginRepository
import dev.yorozu.atomic.ui.CoverCard
import dev.yorozu.atomic.ui.Nav
import dev.yorozu.atomic.ui.Route
import dev.yorozu.atomic.ui.TopBar

@Composable
fun LibraryScreen() {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(horizontal = 12.dp)) {
        TopBar("Biblioteca")
        if (LibraryRepository.entries.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Tu biblioteca está vacía. Abre un plugin y agrega títulos.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
            }
            return@Column
        }
        LazyVerticalGrid(GridCells.Adaptive(110.dp), Modifier.fillMaxSize()) {
            items(LibraryRepository.entries, key = { it.url }) { e ->
                val plugin = PluginRepository.installed.firstOrNull { it.id == e.pluginId }
                val origin = plugin?.baseUrl ?: e.url
                CoverCard(e.title, e.cover, origin, subtitle = e.lastChapterName ?: plugin?.name ?: "Plugin no instalado") {
                    if (plugin != null) Nav.push(Route.Details(plugin, MangaItem(e.title, e.url, e.cover)))
                }
            }
        }
    }
}
