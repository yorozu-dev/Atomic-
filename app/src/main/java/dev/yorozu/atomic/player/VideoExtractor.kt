package dev.yorozu.atomic.player

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.yorozu.atomic.transformer.Captured
import dev.yorozu.atomic.transformer.Domains
import dev.yorozu.atomic.transformer.Kind
import dev.yorozu.atomic.transformer.NetworkSniffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class VideoSource(val url: String, val isHls: Boolean, val referer: String?)

/**
 * Abre el episodio en un WebView invisible con el mismo capturador del transformador.
 * El script de captura corre en todos los iframes, así que el stream real (.m3u8/.mp4)
 * aparece aunque esté dentro de reproductores externos anidados.
 */
object VideoExtractor {
    private const val AUTOPLAY_JS = """
(() => {
  const tick = () => {
    try {
      document.querySelectorAll('video').forEach(v => { v.muted = true; const p = v.play(); if (p && p.catch) p.catch(() => {}); });
      const btn = document.querySelector('.vjs-big-play-button, .jw-icon-display, .plyr__control--overlaid, .play-button, .btn-play, [aria-label*="Play" i], [class*="play" i] button, button[class*="play" i]');
      if (btn) btn.click();
    } catch (e) {}
  };
  setInterval(tick, 1500);
})();
"""

    @SuppressLint("RequiresFeature")
    suspend fun extract(context: Context, pageUrl: String, timeoutMs: Long = 25_000): VideoSource? =
        withContext(Dispatchers.Main) {
            val wv = WebView(context)
            try {
                val sniffer = NetworkSniffer(wv)
                sniffer.attach()
                sniffer.siteHost = Domains.host(pageUrl)
                // los reproductores externos pueden navegar entre sus propios dominios dentro del iframe
                if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    WebViewCompat.addDocumentStartJavaScript(wv, AUTOPLAY_JS, setOf("*"))
                }
                var found: Captured? = null
                withTimeoutOrNull(timeoutMs) {
                    coroutineScope {
                        val job = launch {
                            found = sniffer.events.first { it.kind == Kind.VIDEO_STREAM || it.kind == Kind.VIDEO_FILE }
                        }
                        wv.loadUrl(pageUrl)
                        job.join()
                        // un mp4 de anuncio puede llegar primero: espera un poco por un HLS
                        if (found?.kind == Kind.VIDEO_FILE) {
                            withTimeoutOrNull(4000) {
                                sniffer.events.first { it.kind == Kind.VIDEO_STREAM }
                            }?.let { found = it }
                        }
                    }
                }
                found?.let { c ->
                    VideoSource(c.url, c.kind == Kind.VIDEO_STREAM,
                        c.headers["Referer"] ?: c.headers["referer"] ?: pageUrl)
                }
            } finally {
                wv.stopLoading()
                wv.destroy()
            }
        }
}
