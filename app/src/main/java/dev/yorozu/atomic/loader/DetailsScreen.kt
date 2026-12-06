package dev.yorozu.atomic.loader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.yorozu.atomic.library.LibraryEntry
import dev.yorozu.atomic.library.LibraryRepository
import dev.yorozu.atomic.plugin.PluginManifest
import dev.yorozu.atomic.ui.Nav
import dev.yorozu.atomic.ui.RemoteImage
import dev.yorozu.atomic.ui.Route
import dev.yorozu.atomic.ui.TopBar
import dev.yorozu.atomic.transformer.SiteType

private fun open(plugin: PluginManifest, item: MangaItem, chapters: List<Chapter>, i: Int, page: Int = 0) {
    if (plugin.type == SiteType.ANIME || plugin.type == SiteType.MOVIE) Nav.push(Route.Player(plugin, item, chapters, i))
    else Nav.push(Route.Reader(plugin, item, chapters, i, page))
}

@Composable
fun DetailsScreen(plugin: PluginManifest, item: MangaItem) {
    val runner = remember(plugin.id) { PluginRunner(plugin) }
    var details by remember { mutableStateOf<MangaDetails?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(item.url) {
        runCatching { runner.details(item) }.onSuccess { details = it }.onFailure { error = it.message ?: "Error"; if (it !is kotlinx.coroutines.CancellationException) dev.yorozu.atomic.log.AppLog.e("Ficha", "Error", it) }
    }

    val d = details
    val entry = LibraryRepository.get(item.url)
    val inLibrary = entry != null

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(horizontal = 12.dp)) {
        TopBar(d?.item?.title ?: item.title, onBack = { Nav.pop() })
        when {
            error != null -> Text("No se pudo cargar: $error", color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
            d == null -> CircularProgressIndicator(Modifier.padding(32.dp))
            else -> LazyColumn(Modifier.fillMaxSize()) {
                item {
                    Row {
                        RemoteImage(d.item.cover, runner.refererFor(item.url),
                            Modifier.width(120.dp).height(170.dp).clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(d.item.title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
                            Text("${plugin.name} · ${d.chapters.size} ${if (plugin.type == SiteType.ANIME) "episodios" else "capítulos"}", fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp))
                            val add = {
                                LibraryRepository.toggle(LibraryEntry(plugin.id, d.item.title, item.url, d.item.cover))
                            }
                            if (inLibrary) OutlinedButton(onClick = add, shape = RoundedCornerShape(10.dp)) { Text("En biblioteca") }
                            else Button(onClick = add, shape = RoundedCornerShape(10.dp)) { Text("Agregar a biblioteca") }
                            if (d.chapters.isNotEmpty()) {
                                val resumeIdx = entry?.lastChapterUrl?.let { u -> d.chapters.indexOfFirst { it.url == u } } ?: -1
                                Button(
                                    onClick = {
                                        if (resumeIdx >= 0) open(plugin, d.item, d.chapters, resumeIdx, entry?.lastPage ?: 0)
                                        else open(plugin, d.item, d.chapters, d.chapters.lastIndex)
                                    },
                                    shape = RoundedCornerShape(10.dp)
                                ) { Text(if (resumeIdx >= 0) "Continuar" else "Leer") }
                            }
                        }
                    }
                    d.description?.takeIf { it.isNotBlank() }?.let {
                        Text(it, fontSize = 14.sp, color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 6, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(vertical = 12.dp))
                    }
                    Text("Capítulos", fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
                        color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.padding(vertical = 8.dp))
                    if (d.chapters.isEmpty()) Text("No se encontraron capítulos.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                itemsIndexed(d.chapters) { i, c ->
                    val read = entry?.lastChapterUrl == c.url
                    Text(
                        c.name, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (read) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(10.dp))
                            .clickable { open(plugin, d.item, d.chapters, i) }
                            .padding(12.dp)
                    )
                }
            }
        }
    }
}
