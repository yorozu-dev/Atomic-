package dev.yorozu.atomic.transformer

import android.net.Uri
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

@Composable
fun TransformerScreen() {
    var input by remember { mutableStateOf("https://") }
    var loadedUrl by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf<Kind?>(null) }
    var report by remember { mutableStateOf<AnalysisReport?>(null) }
    val captured = remember { mutableStateListOf<Captured>() }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var sniffer by remember { mutableStateOf<NetworkSniffer?>(null) }

    LaunchedEffect(sniffer) {
        sniffer?.events?.collect { c ->
            // evita duplicados exactos (intercept + dom suelen ver la misma URL)
            if (captured.none { it.url == c.url && it.kind == c.kind }) {
                captured.add(0, c)
                if (captured.size > 2000) captured.removeAt(captured.lastIndex)
            }
        }
    }

    fun go() {
        val url = input.trim()
        if (!url.startsWith("http")) return
        captured.clear()
        loadedUrl = url
        webView?.loadUrl(url)
    }

    BackHandler(enabled = webView?.canGoBack() == true) { webView?.goBack() }

    Column(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp)
    ) {
        Text("Transformador", color = MaterialTheme.colorScheme.onBackground, fontSize = 32.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))

        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            OutlinedTextField(
                value = input, onValueChange = { input = it }, singleLine = true,
                placeholder = { Text("URL del sitio") },
                shape = RoundedCornerShape(12.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { go() }),
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.padding(4.dp))
            Button(onClick = { go() }, shape = RoundedCornerShape(12.dp)) { Text("Abrir") }
        }

        Spacer(Modifier.height(8.dp))

        // El WebView necesita LayoutParams MATCH_PARENT y clip: sin eso se dibuja
        // fuera de sus límites y tapa el resto de la pantalla.
        Box(
            Modifier.fillMaxWidth().weight(1f)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surface)
        ) {
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).also { wv ->
                        wv.layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        wv.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        val s = NetworkSniffer(wv)
                        s.attach()
                        s.onPageStarted = { url -> input = url }
                        webView = wv
                        sniffer = s
                    }
                },
                modifier = Modifier.matchParentSize().clipToBounds()
            )
            if (loadedUrl == null) {
                Text(
                    "Escribe la URL de un sitio y toca Abrir.\nNavega normal: busca, abre un título y un capítulo o episodio.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp,
                    modifier = Modifier.align(androidx.compose.ui.Alignment.Center).padding(24.dp)
                )
            }
        }

        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(selected = filter == null, onClick = { filter = null },
                label = { Text("Todo ${captured.size}") })
            Kind.entries.forEach { k ->
                val n = captured.count { it.kind == k }
                if (n > 0) FilterChip(selected = filter == k, onClick = { filter = k },
                    label = { Text("${k.name.lowercase()} $n") })
            }
        }

        LazyColumn(Modifier.fillMaxWidth().height(170.dp)) {
            items(captured.filter { filter == null || it.kind == filter }) { c ->
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp)
                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(10.dp))
                        .padding(8.dp)
                ) {
                    Text("${c.kind.name} · ${c.method} · ${c.source}${if (c.mainFrame) "" else " · iframe"}",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                    Text(c.url, fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        Button(
            onClick = {
                val host = loadedUrl?.let { Uri.parse(it).host }.orEmpty()
                report = SiteAnalyzer.analyze(host, captured.toList())
            },
            enabled = captured.isNotEmpty(),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
        ) { Text("Analizar sitio") }
    }

    report?.let { r ->
        AlertDialog(
            onDismissRequest = { report = null },
            confirmButton = { TextButton(onClick = { report = null }) { Text("Listo") } },
            title = { Text("${r.type.label} · viabilidad ${r.viability}%") },
            text = {
                LazyColumn {
                    item { Text("Endpoints API: ${r.apiEndpoints.size}", fontWeight = FontWeight.SemiBold) }
                    items(r.apiEndpoints) { Text(it, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                    item { Text("Video: ${r.videoSources.size} · Iframes: ${r.iframes.size}", fontWeight = FontWeight.SemiBold) }
                    items(r.videoSources + r.iframes) { Text(it, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                    if (r.missing.isNotEmpty()) {
                        item { Text("Faltas", fontWeight = FontWeight.SemiBold) }
                        items(r.missing) { Text("• $it", fontSize = 13.sp) }
                    }
                }
            }
        )
    }
}
