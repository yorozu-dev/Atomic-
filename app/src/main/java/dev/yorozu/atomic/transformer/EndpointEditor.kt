package dev.yorozu.atomic.transformer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.yorozu.atomic.plugin.PluginManifest.Action

/** Lo que se está corrigiendo: un endpoint del informe o una petición tocada en la lista. */
data class EditTarget(
    val method: String,
    val template: String,
    val sample: String,
    val actions: Set<Action>,
    val api: Boolean
)

/** Etiqueta en español de cada acción, para que se entienda qué se asigna. */
fun Action.label(): String = when (this) {
    Action.SEARCH -> "Búsqueda"
    Action.POPULAR -> "Populares"
    Action.LATEST -> "Recientes"
    Action.DETAILS -> "Ficha"
    Action.CHAPTERS -> "Capítulos"
    Action.PAGES -> "Páginas"
    Action.EPISODES -> "Episodios"
    Action.VIDEO_SOURCES -> "Video"
    Action.LOGIN -> "Login"
    Action.LIBRARY_SYNC -> "Biblioteca"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EndpointEditor(host: String, target: EditTarget, onDismiss: () -> Unit, onSaved: () -> Unit) {
    var actions by remember { mutableStateOf(target.actions) }
    var ignore by remember { mutableStateOf(false) }
    var template by remember { mutableStateOf(target.template) }
    var global by remember { mutableStateOf(false) }
    val word = LearnedRules.keywordOf(template)
    val isImage = Regex("""\.(jpe?g|png|webp|gif|avif)(\?|$)""", RegexOption.IGNORE_CASE).containsMatchIn(target.sample + " " + template)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Corregir ${target.method}") },
        confirmButton = {
            Button(enabled = ignore || actions.isNotEmpty(), onClick = {
                LearnedRules.learn(host, target.method, target.template, actions, ignore, template.trim(), target.api, global && word != null)
                onSaved()
            }) { Text("Guardar") }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("Cancelar") } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(target.sample, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 3,
                    overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("¿Qué hace esta petición?", fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Action.entries.forEach { a ->
                        FilterChip(
                            selected = a in actions && !ignore,
                            // una imagen solo puede ser una página del lector
                            enabled = !ignore && (!isImage || a == Action.PAGES),
                            onClick = { actions = if (a in actions) actions - a else actions + a },
                            label = { Text(a.label(), fontSize = 12.sp) }
                        )
                    }
                }
                Text(actionHelp(actions), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = ignore, onCheckedChange = { ignore = it })
                    Text("Ignorar (no sirve para el plugin)", fontSize = 13.sp)
                }
                OutlinedTextField(
                    value = template, onValueChange = { template = it },
                    label = { Text("Plantilla") }, textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp, fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                )
                Text("Variables: {query} búsqueda · {page} página · {id} · {slug} · {n} número de imagen · {ep} episodio",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                if (word != null && !ignore) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = global, onCheckedChange = { global = it })
                    Text("Aprender también para otros sitios: URLs con /$word/ (solo si siempre significa lo mismo)", fontSize = 13.sp)
                }
            }
        }
    )
}

/** Qué significa cada acción, para no confundir la ficha con la lista o la imagen con la página. */
fun actionHelp(sel: Set<Action>): String = if (sel.isEmpty())
    "Ficha = la página de UN título (sinopsis + lista de capítulos). Populares/Recientes = páginas con MUCHOS títulos. " +
        "Capítulos = de dónde sale la lista de capítulos. Páginas = las imágenes o el texto de UN capítulo."
else sel.joinToString("\n") { a ->
    "• " + a.label() + ": " + when (a) {
        Action.SEARCH -> "devuelve resultados para lo que escribes ({query})."
        Action.POPULAR -> "una página con muchos títulos, los más vistos."
        Action.LATEST -> "una página con muchos títulos o capítulos recién subidos."
        Action.DETAILS -> "la página de UN título: portada, sinopsis y sus capítulos. No es una imagen ni una API de capítulos."
        Action.CHAPTERS -> "la lista de capítulos o episodios de un título."
        Action.PAGES -> "las imágenes o el texto de UN capítulo (el lector)."
        Action.EPISODES -> "la lista de episodios de un anime."
        Action.VIDEO_SOURCES -> "el reproductor o el stream de UN episodio."
        Action.LOGIN -> "iniciar sesión o comprobar la cuenta."
        Action.LIBRARY_SYNC -> "tu biblioteca o favoritos en el sitio (requiere cuenta). No es el catálogo."
    }
}
