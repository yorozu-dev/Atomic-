package dev.yorozu.atomic.plugin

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.yorozu.atomic.ui.Nav
import dev.yorozu.atomic.ui.Route

@Composable
fun PluginsScreen() {
    var expanded by remember { mutableStateOf<String?>(null) }
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(horizontal = 16.dp)
    ) {
        Text("Plugins", fontSize = 32.sp, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))
        if (PluginRepository.installed.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Aún no hay plugins. Analiza un sitio en el Transformador e instálalo.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Column
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(PluginRepository.installed, key = { it.id }) { p ->
                Column(
                    Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(14.dp))
                        .padding(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        p.design?.icon?.let {
                            dev.yorozu.atomic.ui.RemoteImage(it, p.baseUrl, Modifier.padding(end = 10.dp).size(36.dp)
                                .clip(RoundedCornerShape(9.dp)).background(p.design?.accent?.let { a -> androidx.compose.ui.graphics.Color(a.toInt()) } ?: MaterialTheme.colorScheme.surfaceVariant))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(p.name, fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
                                color = MaterialTheme.colorScheme.onSurface)
                            Text("${p.type.label} · ${p.mode.name} · v${p.version} · ${p.actions.size} acciones",
                                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { Nav.push(Route.Browse(p)) }) { Text("Abrir") }
                        TextButton(onClick = { expanded = if (expanded == p.id) null else p.id }) {
                            Text(if (expanded == p.id) "Ocultar" else "Info")
                        }
                        TextButton(onClick = { PluginRepository.uninstall(p) }) {
                            Text("Quitar", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    if (expanded == p.id) {
                        p.actions.forEach { (a, e) ->
                            Text("${a.name} · ${e.method}", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 6.dp))
                            Text(e.urlTemplate, fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurface)
                        }
                        p.design?.let { d ->
                            Text("Diseño: ${d.summary()}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp))
                        }
                        if (p.iframeHosts.isNotEmpty()) {
                            Text("Servidores de video: ${p.iframeHosts.joinToString()}", fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
        }
    }
}
