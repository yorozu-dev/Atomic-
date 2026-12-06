package dev.yorozu.atomic.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.yorozu.atomic.library.LibraryRepository
import dev.yorozu.atomic.loader.Chapter
import dev.yorozu.atomic.loader.MangaItem
import dev.yorozu.atomic.loader.PluginRunner
import dev.yorozu.atomic.plugin.PluginManifest
import dev.yorozu.atomic.ui.Nav
import dev.yorozu.atomic.ui.Route

private data class ReadTheme(val bg: Color, val fg: Color, val name: String)
private val themes = listOf(
    ReadTheme(Color(0xFFFFFFFF), Color(0xFF1C1C1E), "Claro"),
    ReadTheme(Color(0xFFF4ECD8), Color(0xFF3B2F1E), "Sepia"),
    ReadTheme(Color(0xFF000000), Color(0xFFE5E5EA), "Oscuro")
)

@Composable
fun NovelReaderScreen(plugin: PluginManifest, item: MangaItem, chapters: List<Chapter>, index: Int, startPage: Int) {
    val runner = remember(plugin.id) { PluginRunner(plugin) }
    val chapter = chapters[index]
    var paragraphs by remember(chapter.url) { mutableStateOf<List<String>?>(null) }
    var error by remember(chapter.url) { mutableStateOf<String?>(null) }
    var size by rememberSaveable { mutableIntStateOf(18) }
    var themeIdx by rememberSaveable { mutableIntStateOf(1) }
    val t = themes[themeIdx]

    LaunchedEffect(chapter.url) {
        runCatching { runner.text(chapter) }.onSuccess { paragraphs = it }.onFailure { error = it.message ?: "Error"; if (it !is kotlinx.coroutines.CancellationException) dev.yorozu.atomic.log.AppLog.e("Novela", "Error", it) }
    }

    Box(Modifier.fillMaxSize().background(t.bg)) {
        val p = paragraphs
        when {
            error != null -> Text("No se pudo cargar: $error", color = t.fg, modifier = Modifier.align(Alignment.Center).padding(24.dp))
            p == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            else -> {
                val list = rememberLazyListState(initialFirstVisibleItemIndex = startPage.coerceIn(0, maxOf(0, p.lastIndex)))
                LaunchedEffect(list) {
                    snapshotFlow { list.firstVisibleItemIndex }.collect {
                        LibraryRepository.saveProgress(item.url, chapter.url, chapter.name, it)
                    }
                }
                LazyColumn(state = list, modifier = Modifier.fillMaxSize().statusBarsPadding().padding(top = 48.dp, bottom = 56.dp)) {
                    item { Text(chapter.name, color = t.fg, fontSize = (size + 6).sp, fontFamily = FontFamily.Serif,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) }
                    items(p) { para ->
                        Text(para, color = t.fg, fontSize = size.sp, lineHeight = (size * 1.6).sp, fontFamily = FontFamily.Serif,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().align(Alignment.TopCenter).background(t.bg).statusBarsPadding(),
            verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { Nav.pop() }) { Text("Cerrar", color = Color(0xFF0A84FF)) }
            Text(item.title, color = t.fg, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            TextButton(onClick = { size = (size - 2).coerceAtLeast(12) }) { Text("A-", color = t.fg) }
            TextButton(onClick = { size = (size + 2).coerceAtMost(32) }) { Text("A+", color = t.fg) }
            TextButton(onClick = { themeIdx = (themeIdx + 1) % themes.size }) { Text(t.name, color = t.fg) }
        }
        Row(Modifier.fillMaxWidth().align(Alignment.BottomCenter).background(t.bg).navigationBarsPadding(),
            verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = index < chapters.lastIndex,
                onClick = { Nav.replaceTop(Route.Reader(plugin, item, chapters, index + 1)) }) { Text("‹ Anterior", color = t.fg) }
            Box(Modifier.weight(1f))
            TextButton(enabled = index > 0,
                onClick = { Nav.replaceTop(Route.Reader(plugin, item, chapters, index - 1)) }) { Text("Siguiente ›", color = t.fg) }
        }
    }
}
