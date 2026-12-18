package com.tvlink.tv

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import java.io.IOException
import java.io.InputStream

/** Receives a new version over the network. Android 9 then asks for one press on Install. */
object Updater {
    fun install(c: Context, input: InputStream, size: Long): String {
        require(size in 1..200_000_000) { "bad update size $size" }
        val pi = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(c.packageName) // this app only, never another one
        params.setSize(size)
        val id = pi.createSession(params)
        try {
            pi.openSession(id).use { s ->
                s.openWrite("update", 0, size).use { out ->
                    val buf = ByteArray(65_536); var left = size
                    while (left > 0) {
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n < 0) throw IOException("upload stopped early")
                        out.write(buf, 0, n); left -= n
                    }
                    s.fsync(out)
                }
                val done = PendingIntent.getBroadcast(c, id, Intent(c, InstallReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                s.commit(done.intentSender)
            }
        } catch (e: Exception) { runCatching { pi.abandonSession(id) }; throw e }
        Log.add("update received, ${size shr 20} MB")
        return "Update received. Press Install on the TV."
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val ask = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Log.add("update installed")
            else -> Log.add("update not installed ($st ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)})")
        }
    }
}
