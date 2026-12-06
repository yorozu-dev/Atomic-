package dev.yorozu.atomic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import dev.yorozu.atomic.loader.Http

@Composable
fun TopBar(title: String, onBack: (() -> Unit)? = null, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Atrás", tint = MaterialTheme.colorScheme.primary)
        }
        Text(title, fontSize = if (onBack == null) 32.sp else 20.sp, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = if (onBack == null) 0.dp else 4.dp))
        actions()
    }
}

/** Imagen con Referer y cookies del sitio (muchos CDNs de manga lo exigen). */
@Composable
fun RemoteImage(url: String?, referer: String, modifier: Modifier = Modifier, crop: Boolean = true) {
    val ctx = LocalContext.current
    val req = ImageRequest.Builder(ctx).data(url).crossfade(true).apply {
        if (url != null) Http.headersFor(url, referer).forEach { (k, v) -> addHeader(k, v) }
    }.build()
    AsyncImage(model = req, contentDescription = null, modifier = modifier,
        contentScale = if (crop) ContentScale.Crop else ContentScale.FillWidth)
}

@Composable
fun CoverCard(title: String, cover: String?, referer: String, subtitle: String? = null, onClick: () -> Unit) {
    val d = dev.yorozu.atomic.plugin.LocalSiteDesign.current
    Column(Modifier.clickable(onClick = onClick).padding(4.dp)) {
        RemoteImage(cover, referer,
            Modifier.fillMaxWidth().aspectRatio(d?.coverRatio ?: 0.7f).clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceVariant))
        Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.padding(top = 4.dp))
        subtitle?.let { Text(it, fontSize = 11.sp, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
