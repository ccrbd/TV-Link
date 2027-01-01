package com.tvlink.tv

import android.app.Application
import android.content.Context
import android.os.SystemClock
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

const val PORT = 8770

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // The player and the browser have processes of their own and get everything they need from the main one.
        val me = File("/proc/self/cmdline").readText().trim('\u0000', ' ')
        if (me.endsWith(":player") || me.endsWith(":web")) return
        // Two processes with a web engine must not share its files.
        if (me.endsWith(":clip")) { if (android.os.Build.VERSION.SDK_INT >= 28) android.webkit.WebView.setDataDirectorySuffix("clip"); return }
        Log.init(this)
        // A crash is written to the log, so it can be found and fixed later.
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { Log.add("crash in ${t.name}: $e at ${e.stackTrace.take(6).joinToString(" < ") { "${it.fileName}:${it.lineNumber}" }}; memory ${Runtime.getRuntime().totalMemory() / 1_000_000} of ${Runtime.getRuntime().maxMemory() / 1_000_000} MB") }
            before?.uncaughtException(t, e)
        }
        Playback.init(this)
        Show.init(this)
        Devices.init(this)
        Queue.init(File(filesDir, "queue.json"))
        Positions.init(File(filesDir, "positions.json"))
        Sites.init(this); Circle.init(this)
        Lib.init(this)
        Tmdb.init(this)
        Content.start(this)
        Subtitles.init(this)
        SubSearch.init(this)
        dropTailscale()
        Subtitles.work.execute { Subtitles.clean(Queue.subFiles()) }
    }

    /**
     * Versions 1.3 had a Tailscale helper. Stop one still running and remove its files (it was logged out first).
     */
    private fun dropTailscale() {
        val dir = File(filesDir, "tailnet")
        if (!dir.exists()) return
        Thread {
            runCatching {
                File(dir, "pid").takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull()?.let { pid ->
                    val cmd = runCatching { File("/proc/$pid/cmdline").readText() }.getOrNull()
                    if (cmd != null && cmd.contains("tvnet")) android.os.Process.killProcess(pid)
                }
                dir.deleteRecursively()
                deleteSharedPreferences("tailnet")
            }
        }.start()
    }
}

/** Small persistent event log: starts, network changes, dropped connections, playback problems. */
object Log {
    private var file: File? = null
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    fun init(c: Context) { file = File(c.filesDir, "events.log") }

    @Synchronized fun add(msg: String) {
        android.util.Log.i("TVLink", msg)
        val f = file ?: return
        runCatching {
            if (f.length() > 200_000) f.writeText(f.readLines().takeLast(500).joinToString("\n", postfix = "\n"))
            f.appendText("${fmt.format(Date())} up=${SystemClock.elapsedRealtime() / 1000}s  $msg\n")
        }
    }

    @Synchronized fun tail(n: Int = 200): List<String> = file?.takeIf { it.exists() }?.readLines()?.takeLast(n) ?: emptyList()
}

/** Writes a file completely or not at all, so a power cut cannot leave half of it. */
fun File.replaceText(s: String) {
    val tmp = File(parentFile, "$name.tmp")
    tmp.outputStream().use { it.write(s.toByteArray()); it.fd.sync() }
    if (!tmp.renameTo(this)) tmp.delete()
}

fun lanAddress(): String? = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
        .sortedBy { if (it.name.startsWith("eth")) 0 else 1 }
        .flatMap { it.inetAddresses.toList() }
        .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
}.getOrNull()
