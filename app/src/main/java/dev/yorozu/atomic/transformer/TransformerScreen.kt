package dev.yorozu.atomic.transformer

import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.yorozu.atomic.plugin.PluginRepository
import dev.yorozu.atomic.log.AppLog
import androidx.compose.foundation.clickable

@Composable
fun TransformerScreen() {
    val context = LocalContext.current
    val ss = TransformerSession
    var filter by remember { mutableStateOf<Kind?>(null) }
    var onlySite by remember { mutableStateOf(true) }
    var report by remember { mutableStateOf<AnalysisReport?>(null) }
    var blocked by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<EditTarget?>(null) }
    val captured = ss.captured
    val input = ss.input
    val loadedUrl = ss.loadedUrl
    val siteHost = ss.siteHost

    fun go() {
        var url = ss.input.trim().replace(Regex("""^(https?://)+""", RegexOption.IGNORE_CASE), "")
        // el dominio siempre en minúsculas (Miruro.cx -> miruro.cx); el resto se respeta
        url = "https://" + url.substringBefore('/').lowercase() + (if ('/' in url) "/" + url.substringAfter('/') else "")
        val newHost = Domains.host(url)
        // mismo sitio: se conserva lo ya mapeado; sitio nuevo: se empieza de cero
        if (Domains.site(newHost) != Domains.site(ss.siteHost)) {
            ss.reset()
            ss.sniffer?.allowedSites?.clear()
        }
        ss.siteHost = newHost
        ss.sniffer?.siteHost = newHost
        ss.loadedUrl = url
        AppLog.i("Transformador", "Abrir $url")
        ss.webView?.loadUrl(url)
    }

    // Atrás: navega dentro del sitio saltando redirecciones; nunca saca de la app sin querer
    BackHandler(enabled = loadedUrl != null) {
        val s = ss.sniffer
        if (s == null || !s.goBackSafely()) {
            ss.webView?.loadUrl("about:blank")
            ss.loadedUrl = null
            ss.sniffer?.siteHost = ""
        }
    }

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(horizontal = 16.dp)
    ) {
        Text("Transformador", color = MaterialTheme.colorScheme.onBackground, fontSize = 32.sp,
            fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input, onValueChange = { ss.input = it }, singleLine = true,
                placeholder = { Text("URL del sitio") }, shape = RoundedCornerShape(12.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { go() }),
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = { go() }, shape = RoundedCornerShape(12.dp)) { Text("Abrir") }
        }

        blocked?.let { b ->
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp)
                    .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Bloqueado: ${if (b == "popup") "popup" else Domains.host(b)}",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onErrorContainer,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (b.startsWith("http")) TextButton(onClick = {
                    ss.sniffer?.allowedSites?.add(Domains.site(b))
                    Domains.learned.remove(Domains.site(b))
                    blocked = null
                    ss.webView?.loadUrl(b)
                }) { Text("Permitir", fontSize = 12.sp) }
                TextButton(onClick = { blocked = null }) { Text("OK", fontSize = 12.sp) }
            }
        }

        Spacer(Modifier.height(8.dp))

        Box(
            Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surface)
        ) {
            AndroidView(
                factory = { ctx ->
                    ss.webViewFor(ctx) { url -> blocked = url }.also { wv ->
                        wv.layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        wv.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    }
                },
                modifier = Modifier.matchParentSize().clipToBounds()
            )
            if (loadedUrl == null) {
                Text(
                    "Escribe la URL de un sitio y toca Abrir.\nNavega normal: busca, abre un título y un capítulo o episodio.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp)
                )
            }
        }

        val visible = captured.filter {
            (filter == null || it.kind == filter) &&
                (!onlySite || Domains.sameSite(it.url, siteHost) || it.kind == Kind.IFRAME ||
                    it.kind == Kind.VIDEO_STREAM || it.kind == Kind.VIDEO_FILE)
        }

        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(selected = onlySite, onClick = { onlySite = !onlySite }, label = { Text("Solo el sitio") })
            FilterChip(selected = filter == null, onClick = { filter = null }, label = { Text("Todo ${captured.size}/${TransformerSession.MAX_GROUPS} · ${ss.total} pet.") })
            Kind.entries.forEach { k ->
                val n = captured.count { it.kind == k }
                if (n > 0) FilterChip(selected = filter == k, onClick = { filter = k },
                    label = { Text("${k.name.lowercase()} $n") })
            }
        }

        LazyColumn(Modifier.fillMaxWidth().height(150.dp)) {
            items(visible) { c ->
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp)
                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(10.dp))
                        .clickable {
                            // tocar una petición permite decirle al analizador qué es
                            val tpl = if (c.kind == Kind.IMAGE) SiteAnalyzer.imageGroup(c.url) else SiteAnalyzer.template(c.url)
                            val known = LearnedRules.forSite(siteHost, c.method, tpl)
                            editing = EditTarget(c.method, tpl, c.url,
                                known?.actions ?: setOfNotNull(SiteAnalyzer.detectAction(c.url)), c.kind == Kind.API_JSON)
                        }
                        .padding(8.dp)
                ) {
                    Text("${c.kind.name} · ${c.method} · ${c.source}${if (c.mainFrame) "" else " · iframe"}${if (c.count > 1) " · ×${c.count}" else ""}",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                    Text(c.url, fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        Text("Toca una petición o un endpoint del análisis para corregir qué hace.", fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(
            onClick = { report = SiteAnalyzer.analyze(siteHost, captured.toList(), ss.profiles.toList()) },
            enabled = captured.isNotEmpty(), shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
        ) { Text("Analizar sitio") }
    }

    report?.let { r ->
        AlertDialog(
            onDismissRequest = { report = null },
            confirmButton = {
                Button(enabled = r.installable, onClick = {
                    val p = PluginRepository.buildFrom(r, loadedUrl ?: "https://${r.host}")
                    PluginRepository.install(p)
                    dev.yorozu.atomic.plugin.DesignScraper.scrapeInto(p.id, p.baseUrl)
                    AppLog.i("Transformador", "Plugin ${p.name} instalado: " + p.actions.entries.joinToString(" | ") { (a, e) -> "${a.name} ${e.method} ${e.urlTemplate}" })
                    Toast.makeText(context, "Plugin ${p.name} instalado con ${p.actions.size} acciones", Toast.LENGTH_SHORT).show()
                    report = null
                }) { Text("Instalar plugin") }
            },
            dismissButton = { OutlinedButton(onClick = { report = null }) { Text("Seguir navegando") } },
            title = { Text("${r.type.label} · viabilidad ${r.viability}%") },
            text = {
                LazyColumn {
                    item { Text("Endpoints del sitio: ${r.endpoints.size}", fontWeight = FontWeight.SemiBold) }
                    items(r.endpoints) { e ->
                        Column(Modifier.fillMaxWidth().clickable { editing = EditTarget(e.method, e.match, e.sample, e.actions, true) }.padding(vertical = 2.dp)) {
                        Text("${e.actions.joinToString(" + ") { it.name }.ifEmpty { "?" }} · ${e.method}", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                        Text(e.template, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        e.note?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                    if (r.pages.isNotEmpty()) {
                        item { Text("Páginas del sitio: ${r.pages.size}", fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 6.dp)) }
                        items(r.pages) { e ->
                            Column(Modifier.fillMaxWidth().clickable { editing = EditTarget(e.method, e.match, e.sample, e.actions, false) }.padding(vertical = 2.dp)) {
                            Text("${e.actions.joinToString(" + ") { it.name }.ifEmpty { "?" }} · GET", fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.primary)
                            Text(e.template, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                            e.note?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            e.selectors.forEach { (k, v) ->
                                Text("  $k: $v", fontSize = 10.sp, fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            }
                        }
                    }
                    item { Text("Video: ${r.videoSources.size} · Servidores/iframes: ${r.iframes.size}", fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 6.dp)) }
                    items(r.videoSources + r.iframes) { Text(it, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                    item { Text("Bloqueados: ${ss.sniffer?.blockedAds ?: 0} anuncios · ${ss.blockedCount} redirecciones",
                        fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)) }
                    if (r.missing.isNotEmpty()) {
                        item { Text("Faltas", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp)) }
                        items(r.missing) { Text("• $it", fontSize = 13.sp) }
                    }
                    if (!r.installable) item {
                        Text("Navega más para poder instalar.", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        )
    }

    editing?.let { t ->
        EndpointEditor(siteHost, t, onDismiss = { editing = null }, onSaved = {
            editing = null
            Toast.makeText(context, "Aprendido", Toast.LENGTH_SHORT).show()
            if (report != null) report = SiteAnalyzer.analyze(siteHost, captured.toList(), ss.profiles.toList())
        })
    }
}
