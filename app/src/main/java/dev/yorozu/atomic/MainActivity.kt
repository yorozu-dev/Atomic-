package dev.yorozu.atomic

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.Terminal
import dev.yorozu.atomic.log.AppLog
import dev.yorozu.atomic.log.LogScreen
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import dev.yorozu.atomic.transformer.TransformerScreen
import dev.yorozu.atomic.plugin.PluginRepository
import dev.yorozu.atomic.library.LibraryRepository
import dev.yorozu.atomic.library.LibraryScreen
import dev.yorozu.atomic.loader.BrowseScreen
import dev.yorozu.atomic.loader.DetailsScreen
import dev.yorozu.atomic.loader.Http
import dev.yorozu.atomic.reader.ReaderScreen
import dev.yorozu.atomic.reader.NovelReaderScreen
import dev.yorozu.atomic.player.PlayerScreen
import dev.yorozu.atomic.transformer.SiteType
import dev.yorozu.atomic.ui.Nav
import dev.yorozu.atomic.ui.Route
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.key
import dev.yorozu.atomic.plugin.PluginsScreen
import dev.yorozu.atomic.ui.theme.AtomicTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.init(applicationContext)
        AppLog.i("App", "Actividad creada" + if (savedInstanceState != null) " (restaurada)" else "")
        enableEdgeToEdge()
        dev.yorozu.atomic.transformer.LearnedRules.init(applicationContext)
        PluginRepository.init(applicationContext)
        LibraryRepository.init(applicationContext)
        Http.init(applicationContext)
        dev.yorozu.atomic.loader.WebFetcher.init(applicationContext)
        setContent { AtomicTheme { AtomicApp() } }
    }

    override fun onStart() { super.onStart(); AppLog.i("App", "En primer plano") }
    override fun onStop() { super.onStop(); AppLog.i("App", "En segundo plano") }
    override fun onDestroy() { AppLog.i("App", "Cierre de la app" + if (isFinishing) " (por el usuario)" else " (por el sistema)"); super.onDestroy() }
    override fun onLowMemory() { super.onLowMemory(); AppLog.w("App", "Memoria baja") }
}

private data class Tab(val label: String, val icon: ImageVector)

@Composable
fun AtomicApp() {
    val tabs = listOf(
        Tab("Biblioteca", Icons.Outlined.LibraryBooks),
        Tab("Transformador", Icons.Outlined.AutoAwesome),
        Tab("Plugins", Icons.Outlined.Extension),
        Tab("Registro", Icons.Outlined.Terminal)
    )
    var selected by rememberSaveable { mutableIntStateOf(0) }

    BackHandler(enabled = Nav.stack.isNotEmpty()) { Nav.pop() }

    // Pantallas apiladas (explorar, ficha, lector) encima de las pestañas
    val top = Nav.stack.lastOrNull()
    if (top is Route.Reader) {
        key(top) {
            dev.yorozu.atomic.plugin.PluginTheme(top.plugin) {
                if (top.plugin.type == SiteType.NOVEL) NovelReaderScreen(top.plugin, top.item, top.chapters, top.index, top.startPage)
                else ReaderScreen(top.plugin, top.item, top.chapters, top.index, top.startPage)
            }
        }
        return
    }
    if (top is Route.Player) {
        key(top) { dev.yorozu.atomic.plugin.PluginTheme(top.plugin) { PlayerScreen(top.plugin, top.item, top.episodes, top.index) } }
        return
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                tabs.forEachIndexed { i, t ->
                    NavigationBarItem(
                        selected = selected == i,
                        onClick = { if (selected != i) AppLog.i("Nav", "Pestaña ${t.label}"); selected = i; Nav.stack.clear() },
                        icon = { Icon(t.icon, contentDescription = t.label) },
                        label = { Text(t.label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            indicatorColor = MaterialTheme.colorScheme.surface
                        )
                    )
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (top) {
                is Route.Browse -> key(top) { dev.yorozu.atomic.plugin.PluginTheme(top.plugin) { BrowseScreen(top.plugin) } }
                is Route.Details -> key(top) { dev.yorozu.atomic.plugin.PluginTheme(top.plugin) { DetailsScreen(top.plugin, top.item) } }
                else -> when (selected) {
                    1 -> TransformerScreen()
                    0 -> LibraryScreen()
                    3 -> LogScreen()
                    else -> PluginsScreen()
                }
            }
        }
    }
}

@Composable
private fun Placeholder(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
