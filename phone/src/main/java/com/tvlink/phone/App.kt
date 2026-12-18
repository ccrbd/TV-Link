package com.tvlink.phone

import android.app.Application
import java.io.File

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        keepCrashes()
        Tv.init(this); OpenSubs.init(this); SubFolders.init(this); Buzz.init(this)
    }

    /** When the app crashes, what happened is kept and sent to the TV's log at the next connection. */
    private fun keepCrashes() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val trace = android.util.Log.getStackTraceString(e).lines().take(40).joinToString("\n")
                File(filesDir, "crash.txt").writeText("phone app ${BuildConfig.VERSION_NAME} crashed on ${t.name}: $trace")
            }
            before?.uncaughtException(t, e)
        }
    }
}
