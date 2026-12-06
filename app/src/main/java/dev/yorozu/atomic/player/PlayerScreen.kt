package dev.yorozu.atomic.player

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import dev.yorozu.atomic.library.LibraryRepository
import dev.yorozu.atomic.loader.Chapter
import dev.yorozu.atomic.loader.Http
import dev.yorozu.atomic.loader.MangaItem
import dev.yorozu.atomic.plugin.PluginManifest
import dev.yorozu.atomic.ui.Nav
import dev.yorozu.atomic.ui.Route

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(plugin: PluginManifest, item: MangaItem, episodes: List<Chapter>, index: Int) {
    val context = LocalContext.current
    val episode = episodes[index]
    var source by remember(episode.url) { mutableStateOf<VideoSource?>(null) }
    var status by remember(episode.url) { mutableStateOf("Buscando el video en los servidores…") }
    var failed by remember(episode.url) { mutableStateOf(false) }

    DisposableEffect(Unit) {
        val act = context as? Activity
        act?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose { act?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }

    LaunchedEffect(episode.url) {
        dev.yorozu.atomic.log.AppLog.i("Video", "Buscando stream en ${episode.url}")
        val s = VideoExtractor.extract(context, episode.url)
        dev.yorozu.atomic.log.AppLog.i("Video", if (s == null) "Sin stream en ${episode.url}" else "Stream ${if (s.isHls) "HLS" else "archivo"}: ${s.url} (referer ${s.referer})")
        if (s == null) { failed = true; status = "No se encontró un stream reproducible en este episodio." }
        else {
            source = s
            LibraryRepository.saveProgress(item.url, episode.url, episode.name, 0)
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val s = source
        if (s == null) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                if (!failed) CircularProgressIndicator()
                Text(status, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp))
            }
        } else {
            val player = remember(s.url) {
                val headers = buildMap {
                    put("User-Agent", Http.userAgent)
                    s.referer?.let { r ->
                        put("Referer", r)
                        runCatching { java.net.URL(r) }.getOrNull()?.let { u -> put("Origin", "${u.protocol}://${u.host}") }
                    }
                }
                val http = DefaultHttpDataSource.Factory()
                    .setUserAgent(Http.userAgent)
                    .setDefaultRequestProperties(headers)
                    .setAllowCrossProtocolRedirects(true)
                ExoPlayer.Builder(context)
                    .setMediaSourceFactory(DefaultMediaSourceFactory(http))
                    .build().apply {
                        val mi = MediaItem.Builder().setUri(s.url)
                            .apply { if (s.isHls) setMimeType(MimeTypes.APPLICATION_M3U8) }
                            .build()
                        setMediaItem(mi)
                        addListener(object : androidx.media3.common.Player.Listener {
                            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                                dev.yorozu.atomic.log.AppLog.e("Video", "Error del reproductor (${error.errorCodeName}) con ${s.url}", error)
                            }
                            override fun onPlaybackStateChanged(state: Int) {
                                dev.yorozu.atomic.log.AppLog.d("Video", "Estado del reproductor: " + when (state) {
                                    androidx.media3.common.Player.STATE_BUFFERING -> "cargando"
                                    androidx.media3.common.Player.STATE_READY -> "listo"
                                    androidx.media3.common.Player.STATE_ENDED -> "terminado"
                                    else -> "inactivo"
                                })
                            }
                        })
                        prepare()
                        playWhenReady = true
                    }
            }
            DisposableEffect(player) { onDispose { player.release() } }
            AndroidView(factory = { ctx -> PlayerView(ctx).apply { this.player = player } },
                modifier = Modifier.fillMaxSize())
        }

        Row(Modifier.fillMaxWidth().align(Alignment.TopCenter).background(Color(0x88000000)).statusBarsPadding(),
            verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { Nav.pop() }) { Text("Cerrar", color = Color(0xFF0A84FF)) }
            Text("${item.title} · ${episode.name}", color = Color.White, fontSize = 13.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            TextButton(enabled = index < episodes.lastIndex,
                onClick = { Nav.replaceTop(Route.Player(plugin, item, episodes, index + 1)) }) { Text("‹ Ant.", color = Color.White) }
            TextButton(enabled = index > 0,
                onClick = { Nav.replaceTop(Route.Player(plugin, item, episodes, index - 1)) }) { Text("Sig. ›", color = Color.White) }
        }
    }
}
