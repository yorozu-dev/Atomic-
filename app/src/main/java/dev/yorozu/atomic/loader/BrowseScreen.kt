package dev.yorozu.atomic.loader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.yorozu.atomic.plugin.PluginManifest
import dev.yorozu.atomic.ui.CoverCard
import dev.yorozu.atomic.ui.Nav
import dev.yorozu.atomic.ui.Route
import dev.yorozu.atomic.ui.TopBar

@Composable
fun BrowseScreen(plugin: PluginManifest) {
    val runner = remember(plugin.id) { PluginRunner(plugin) }
    var mode by remember { mutableIntStateOf(0) } // 0 popular, 1 recientes, 2 búsqueda
    var query by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<MangaItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val design = dev.yorozu.atomic.plugin.LocalSiteDesign.current
    // plugins instalados antes del extractor: se lee su diseño la primera vez que se abren
    LaunchedEffect(plugin.id) { if (design == null) dev.yorozu.atomic.plugin.DesignScraper.scrapeInto(plugin.id, plugin.baseUrl) }

    LaunchedEffect(mode, submitted) {
        if (mode == 2 && submitted.isBlank()) return@LaunchedEffect
        loading = true; error = null
        items = runCatching {
            when (mode) { 0 -> runner.popular(); 1 -> runner.latest(); else -> runner.search(submitted) }
        }.onFailure { error = it.message ?: "Error"; if (it !is kotlinx.coroutines.CancellationException) dev.yorozu.atomic.log.AppLog.e("Explorar", "Error", it) }.getOrDefault(emptyList())
        loading = false
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(horizontal = 12.dp)) {
        TopBar(plugin.name, onBack = { Nav.pop() }) {
            design?.icon?.let { dev.yorozu.atomic.ui.RemoteImage(it, plugin.baseUrl, Modifier.padding(end = 8.dp).size(28.dp).clip(MaterialTheme.shapes.small), crop = true) }
        }
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            placeholder = { Text("Buscar en ${plugin.name}") }, shape = RoundedCornerShape(12.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submitted = query; mode = 2 }),
            modifier = Modifier.fillMaxWidth()
        )
        Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = mode == 0, onClick = { mode = 0 }, label = { Text("Popular") })
            FilterChip(selected = mode == 1, onClick = { mode = 1 }, label = { Text("Recientes") })
            if (submitted.isNotBlank()) FilterChip(selected = mode == 2, onClick = { mode = 2 }, label = { Text("\"$submitted\"") })
        }
        Box(Modifier.fillMaxSize()) {
            when {
                loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                error != null -> Text("No se pudo cargar: $error", color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp))
                items.isEmpty() -> Text("Sin resultados. Si el sitio usa otra estructura, vuelve a analizarlo navegando por su portada y buscador.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.Center).padding(24.dp))
                else -> LazyVerticalGrid(design?.columns?.takeIf { it in 2..4 }?.let { GridCells.Fixed(it) } ?: GridCells.Adaptive(110.dp), Modifier.fillMaxSize()) {
                    items(items, key = { it.url }) { m ->
                        CoverCard(m.title, m.cover, runner.refererFor(m.url)) { Nav.push(Route.Details(plugin, m)) }
                    }
                }
            }
        }
    }
}
