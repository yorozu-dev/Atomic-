package dev.yorozu.atomic.log

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateListOf
import java.io.File
import java.io.FileWriter
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Registro de todo lo que pasa en la app, desde que arranca hasta que se cierra.
 * Cada arranque es una sesión con su propio archivo en files/logs; se guardan las últimas 15.
 * Los cierres inesperados (crash) se escriben antes de que el proceso muera.
 */
object AppLog {
    enum class Level { D, I, W, E }
    data class Entry(val time: Long, val level: Level, val tag: String, val msg: String) {
        fun line(): String = "${TIME.format(Date(time))} ${level.name}/$tag: $msg"
    }

    private const val MAX_MEMORY = 3000
    private const val MAX_SESSIONS = 15
    private val TIME = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val FILE_TIME = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)

    /** Últimas entradas, para la pantalla de Registro. */
    val recent = mutableStateListOf<Entry>()
    var dir: File? = null
        private set
    var current: File? = null
        private set

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "atomic-log").apply { isDaemon = true } }
    private var writer: FileWriter? = null

    fun init(context: Context) {
        if (dir != null) return
        val d = File(context.filesDir, "logs").apply { mkdirs() }
        dir = d
        val f = File(d, "sesion-${FILE_TIME.format(Date())}.log")
        current = f
        writer = runCatching { FileWriter(f, true) }.getOrNull()
        // conserva solo las sesiones más recientes
        d.listFiles { x -> x.extension == "log" }?.sortedByDescending { it.lastModified() }
            ?.drop(MAX_SESSIONS)?.forEach { it.delete() }

        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            // se escribe directo (sin la cola) porque el proceso va a morir
            val entry = Entry(System.currentTimeMillis(), Level.E, "CRASH", "Hilo ${t.name}: ${stack(e)}")
            runCatching { writer?.apply { write(entry.line() + "\n"); flush() } }
            previous?.uncaughtException(t, e)
        }
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull()
        i("App", "Inicio de sesión · Atomic $version · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        previousCrash()?.let { w("App", "La sesión anterior terminó con un error: $it") }
    }

    /** Última línea CRASH de la sesión anterior, si la hubo. */
    private fun previousCrash(): String? = sessions().drop(1).firstOrNull()?.let { f ->
        runCatching { f.readLines().lastOrNull { " E/CRASH: " in it } }.getOrNull()?.substringAfter("E/CRASH: ")?.take(300)
    }

    fun sessions(): List<File> =
        dir?.listFiles { x -> x.extension == "log" }?.sortedByDescending { it.lastModified() }.orEmpty()

    fun d(tag: String, msg: String) = log(Level.D, tag, msg)
    fun i(tag: String, msg: String) = log(Level.I, tag, msg)
    fun w(tag: String, msg: String, e: Throwable? = null) = log(Level.W, tag, if (e != null) "$msg · ${e.javaClass.simpleName}: ${e.message}" else msg)
    fun e(tag: String, msg: String, e: Throwable? = null) = log(Level.E, tag, if (e != null) "$msg · ${stack(e)}" else msg)

    fun log(level: Level, tag: String, msg: String) {
        val entry = Entry(System.currentTimeMillis(), level, tag, msg)
        io.execute { runCatching { writer?.apply { write(entry.line() + "\n"); flush() } } }
        val add = {
            recent += entry
            while (recent.size > MAX_MEMORY) recent.removeAt(0)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) add() else main.post(add)
        val p = when (level) { Level.D -> android.util.Log.DEBUG; Level.I -> android.util.Log.INFO; Level.W -> android.util.Log.WARN; Level.E -> android.util.Log.ERROR }
        android.util.Log.println(p, "Atomic/$tag", msg.take(3000))
    }

    fun clearMemory() { recent.clear() }

    fun stack(e: Throwable): String {
        val sw = StringWriter()
        e.printStackTrace(PrintWriter(sw))
        return sw.toString().lines().take(14).joinToString("\n    ")
    }

    /** Mide una operación y la registra con su duración y resultado. */
    inline fun <T> timed(tag: String, what: String, block: () -> T): T {
        val t0 = System.currentTimeMillis()
        return try {
            block().also { d(tag, "$what · ok en ${System.currentTimeMillis() - t0} ms") }
        } catch (e: Throwable) {
            w(tag, "$what · falló en ${System.currentTimeMillis() - t0} ms", e)
            throw e
        }
    }
}
