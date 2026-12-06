package dev.yorozu.atomic.loader

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import dev.yorozu.atomic.log.AppLog
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Cliente HTTP que reutiliza las cookies y el User-Agent del WebView (sesión del sitio). */
object Http {
    var userAgent: String = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
        private set

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun init(context: Context) {
        runCatching { userAgent = WebSettings.getDefaultUserAgent(context) }
    }

    fun headersFor(url: String, referer: String? = null): Map<String, String> = buildMap {
        put("User-Agent", userAgent)
        CookieManager.getInstance().getCookie(url)?.let { put("Cookie", it) }
        referer?.let { put("Referer", it) }
    }

    suspend fun get(url: String, referer: String? = null, extra: Map<String, String> = emptyMap()): String =
        withContext(Dispatchers.IO) {
            val b = Request.Builder().url(url)
            (headersFor(url, referer) + extra).forEach { (k, v) -> b.header(k, v) }
            val t0 = System.currentTimeMillis()
            try {
                client.newCall(b.build()).execute().use { r ->
                    if (!r.isSuccessful) {
                        AppLog.w("HTTP", "GET $url → ${r.code} en ${System.currentTimeMillis() - t0} ms")
                        throw IOException("HTTP ${r.code} en $url")
                    }
                    r.body?.string().orEmpty().also {
                        AppLog.d("HTTP", "GET $url → ${r.code} · ${it.length} car. · ${r.header("Content-Type") ?: "?"} · ${System.currentTimeMillis() - t0} ms")
                    }
                }
            } catch (e: IOException) {
                if (e.message?.startsWith("HTTP ") != true) AppLog.w("HTTP", "GET $url falló de red", e)
                throw e
            }
        }

    /** true si la URL responde 2xx (HEAD, y GET por rangos si el servidor no admite HEAD). */
    suspend fun exists(url: String, referer: String? = null): Boolean = withContext(Dispatchers.IO) {
        fun call(head: Boolean): Int = runCatching {
            val b = Request.Builder().url(url)
            if (head) b.head() else b.header("Range", "bytes=0-0")
            headersFor(url, referer).forEach { (k, v) -> b.header(k, v) }
            client.newCall(b.build()).execute().use { it.code }
        }.getOrDefault(0)
        val c = call(true)
        val ok = if (c in 200..299) true else if (c == 405 || c == 0) call(false) in 200..299 else false
        AppLog.d("HTTP", "Existe? $url → $c ${if (ok) "sí" else "no"}")
        ok
    }
}
