package dev.yorozu.atomic.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import dev.yorozu.atomic.library.LibraryRepository
import dev.yorozu.atomic.loader.Chapter
import dev.yorozu.atomic.loader.MangaItem
import dev.yorozu.atomic.loader.PluginRunner
import dev.yorozu.atomic.plugin.PluginManifest
import dev.yorozu.atomic.ui.Nav
import dev.yorozu.atomic.ui.RemoteImage
import dev.yorozu.atomic.ui.Route

@Composable
fun ReaderScreen(plugin: PluginManifest, item: MangaItem, chapters: List<Chapter>, index: Int, startPage: Int) {
    val runner = remember(plugin.id) { PluginRunner(plugin) }
    val chapter = chapters[index]
    var pages by remember(chapter.url) { mutableStateOf<List<String>?>(null) }
    var error by remember(chapter.url) { mutableStateOf<String?>(null) }
    var vertical by rememberSaveable { mutableStateOf(plugin.type.name == "MANHWA") }
    var showUi by remember { mutableStateOf(true) }
    var current by remember(chapter.url) { mutableStateOf(startPage) }
    val referer = runner.refererFor(chapter.url)

    LaunchedEffect(chapter.url) {
        runCatching { runner.pages(chapter) }.onSuccess { pages = it }.onFailure { error = it.message ?: "Error"; if (it !is kotlinx.coroutines.CancellationException) dev.yorozu.atomic.log.AppLog.e("Lector", "Error", it) }
    }
    LaunchedEffect(current, pages) {
        if (pages != null) LibraryRepository.saveProgress(item.url, chapter.url, chapter.name, current)
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val p = pages
        when {
            error != null -> Text("No se pudo cargar: $error", color = Color.White, modifier = Modifier.align(Alignment.Center).padding(24.dp))
            p == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            p.isEmpty() -> Text("No se encontraron páginas en este capítulo.", color = Color.White, modifier = Modifier.align(Alignment.Center))
            vertical -> {
                val list = rememberLazyListState(initialFirstVisibleItemIndex = startPage.coerceIn(0, p.lastIndex))
                LaunchedEffect(list) { snapshotFlow { list.firstVisibleItemIndex }.collect { current = it } }
                LazyColumn(state = list, modifier = Modifier.fillMaxSize().clickable(
                    interactionSource = remember { MutableInteractionSource() }, indication = null) { showUi = !showUi }) {
                    itemsIndexed(p) { _, url -> RemoteImage(url, referer, Modifier.fillMaxWidth(), crop = false) }
                }
            }
            else -> {
                val pager = rememberPagerState(initialPage = startPage.coerceIn(0, p.lastIndex)) { p.size }
                LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect { current = it } }
                HorizontalPager(state = pager, reverseLayout = true, modifier = Modifier.fillMaxSize()) { i ->
                    Box(Modifier.fillMaxSize().clickable(
                        interactionSource = remember { MutableInteractionSource() }, indication = null) { showUi = !showUi },
                        contentAlignment = Alignment.Center) {
                        RemoteImage(p[i], referer, Modifier.fillMaxWidth(), crop = false)
                    }
                }
            }
        }

        if (showUi) {
            Row(Modifier.fillMaxWidth().align(Alignment.TopCenter).background(Color(0xCC000000)).statusBarsPadding()
                .padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { Nav.pop() }) { Text("Cerrar", color = Color(0xFF0A84FF)) }
                Text(chapter.name, color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
                TextButton(onClick = { vertical = !vertical }) {
                    Text(if (vertical) "Paginado" else "Cascada", color = Color(0xFF0A84FF))
                }
            }
            Row(Modifier.fillMaxWidth().align(Alignment.BottomCenter).background(Color(0xCC000000)).navigationBarsPadding()
                .padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                // capítulos suelen venir del más nuevo al más viejo: "siguiente" = índice menor
                TextButton(enabled = index < chapters.lastIndex,
                    onClick = { Nav.replaceTop(Route.Reader(plugin, item, chapters, index + 1)) }) { Text("‹ Anterior", color = Color.White) }
                Text("${current + 1} / ${pages?.size ?: 0}", color = Color.White, fontSize = 13.sp,
                    modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                TextButton(enabled = index > 0,
                    onClick = { Nav.replaceTop(Route.Reader(plugin, item, chapters, index - 1)) }) { Text("Siguiente ›", color = Color.White) }
            }
        }
    }
}
