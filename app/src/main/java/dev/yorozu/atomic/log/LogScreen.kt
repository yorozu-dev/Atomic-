package dev.yorozu.atomic.log

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import dev.yorozu.atomic.transformer.LearnedRules
import dev.yorozu.atomic.transformer.label

@Composable
fun LogScreen() {
    val context = LocalContext.current
    var tab by remember { mutableStateOf(0) }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(horizontal = 16.dp)) {
        Text("Registro", color = MaterialTheme.colorScheme.onBackground, fontSize = 32.sp,
            fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("Actividad") })
            FilterChip(selected = tab == 1, onClick = { tab = 1 },
                label = { Text("Lo que aprendió ${LearnedRules.rules.size + LearnedRules.keywords.size}") })
        }
        if (tab == 0) Activity(context) else Rules()
    }
}

@Composable
private fun Activity(context: Context) {
    var level by remember { mutableStateOf<AppLog.Level?>(null) }
    var query by remember { mutableStateOf("") }
    var follow by remember { mutableStateOf(true) }
    val all = AppLog.recent
    val shown = all.filter { e ->
        (level == null || e.level.ordinal >= level!!.ordinal) &&
            (query.isBlank() || e.msg.contains(query, true) || e.tag.contains(query, true))
    }
    val state = rememberLazyListState()
    LaunchedEffect(shown.size, follow) { if (follow && shown.isNotEmpty()) state.scrollToItem(shown.lastIndex) }

    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = level == null, onClick = { level = null }, label = { Text("Todo ${all.size}") })
        FilterChip(selected = level == AppLog.Level.I, onClick = { level = AppLog.Level.I }, label = { Text("Info") })
        FilterChip(selected = level == AppLog.Level.W, onClick = { level = AppLog.Level.W },
            label = { Text("Avisos ${all.count { it.level == AppLog.Level.W }}") })
        FilterChip(selected = level == AppLog.Level.E, onClick = { level = AppLog.Level.E },
            label = { Text("Errores ${all.count { it.level == AppLog.Level.E }}") })
        FilterChip(selected = follow, onClick = { follow = !follow }, label = { Text("Seguir") })
    }
    OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
        placeholder = { Text("Filtrar (url, Plugin, HTTP...)") }, shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth())
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { share(context) }) { Text("Compartir") }
        OutlinedButton(onClick = {
            val text = shown.takeLast(1500).joinToString("\n") { it.line() }
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("Registro Atomic", text))
            Toast.makeText(context, "Copiadas ${minOf(shown.size, 1500)} líneas", Toast.LENGTH_SHORT).show()
        }) { Text("Copiar") }
        OutlinedButton(onClick = { AppLog.clearMemory() }) { Text("Limpiar") }
    }
    LazyColumn(state = state, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        items(shown) { e ->
            val color = when (e.level) {
                AppLog.Level.E -> MaterialTheme.colorScheme.error
                AppLog.Level.W -> Color(0xFFFF9F0A)
                AppLog.Level.I -> MaterialTheme.colorScheme.onSurface
                AppLog.Level.D -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Text(e.line(), fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = color,
                lineHeight = 13.sp, modifier = Modifier.padding(vertical = 1.dp))
        }
    }
}

/** Comparte la sesión actual y las dos anteriores (por si la app se cerró con un error). */
private fun share(context: Context) {
    val files = AppLog.sessions().take(3)
    if (files.isEmpty()) return
    val auth = context.packageName + ".files"
    val uris = ArrayList(files.map { FileProvider.getUriForFile(context, auth, it) })
    val intent = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
        type = "text/plain"
        if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris.first()) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        putExtra(Intent.EXTRA_SUBJECT, "Registro de Atomic")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    AppLog.i("Registro", "Compartiendo ${files.size} sesiones")
    context.startActivity(Intent.createChooser(intent, "Compartir registro"))
}

@Composable
private fun Rules() {
    LazyColumn(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        if (LearnedRules.rules.isEmpty() && LearnedRules.keywords.isEmpty()) item {
            Text("Aún no le has enseñado nada. En el Transformador, toca una petición o un endpoint del análisis para decirle qué hace.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
        }
        if (LearnedRules.keywords.isNotEmpty()) item {
            Text("Palabras (todos los sitios)", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 4.dp))
        }
        items(LearnedRules.keywords.toList()) { k ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("/${k.word}/ → ${k.actions.joinToString(" + ") { it.label() }}", fontSize = 13.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { LearnedRules.remove(k) }) { Text("Borrar") }
            }
        }
        LearnedRules.rules.groupBy { it.site }.forEach { (site, list) ->
            item { Text(site, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)) }
            items(list) { r ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (r.ignore) "Ignorar" else r.actions.joinToString(" + ") { it.label() }, fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary)
                        Text("${r.method} ${r.template ?: r.match}", fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                    Spacer(Modifier.width(6.dp))
                    TextButton(onClick = { LearnedRules.remove(r) }) { Text("Borrar") }
                }
            }
        }
    }
}
