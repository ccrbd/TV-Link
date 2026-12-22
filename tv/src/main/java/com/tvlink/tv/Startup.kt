package com.tvlink.tv

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.inputmethod.InputMethodManager

/**
 * A second way to start with the TV. This TV never tells apps that it has started; Android starts us only as the
 * selected keyboard. When the TV drops that choice, a job Android keeps over a restart still starts everything.
 */
class StartJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        mark(this, false)
        if (!LinkService.running) { Log.add("auto-start: waiting job"); LinkService.start(this) }
        return false
    }
    override fun onStopJob(p: JobParameters) = false

    companion object {
        private const val ID = 1
        private fun jobs(c: Context) = c.getSystemService(JobScheduler::class.java)
        /** Whether a job should be waiting: it is gone after it has run, or when the TV force-stopped us. */
        private fun mark(c: Context, on: Boolean) = c.getSharedPreferences("app", Context.MODE_PRIVATE).edit().putBoolean("job", on).apply()
        fun waiting(c: Context) = jobs(c).getPendingJob(ID) != null

        /** Always one job due in a few minutes: after a night switched off it is overdue, and runs as the TV starts. */
        fun keep(c: Context) {
            if (waiting(c)) return
            runCatching {
                jobs(c).schedule(JobInfo.Builder(ID, ComponentName(c, StartJob::class.java)).setMinimumLatency(180_000).setOverrideDeadline(240_000).setPersisted(true).build())
                mark(c, true)
            }.onFailure { Log.add("no start job: $it") }
        }
    }
}

/** Which keyboard the TV has selected. Ours is both the phone's arrow keys and what starts us with the TV. */
object Chosen {
    fun id(c: Context): String = Settings.Secure.getString(c.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()

    /** For the log at each start: what the TV did to us while we were not running. */
    fun note(c: Context) {
        // Android removes an app's waiting jobs only when the app is force-stopped, which also deselects its keyboard.
        if (c.getSharedPreferences("app", Context.MODE_PRIVATE).getBoolean("job", false) && !StartJob.waiting(c)) Log.add("the TV force-stopped this app since the last start")
        val id = id(c)
        if (!id.startsWith("${c.packageName}/")) Log.add("our keyboard is not selected; selected: ${id.ifEmpty { "none" }}")
    }

    /** The TV maker removed Android's own keyboard page but has one of its own. */
    fun open(c: Context) {
        val tries = listOf(
            Intent().setClassName("com.cvte.settings", "com.cvte.settings.InputMethodLanguageActivity"),
            Intent().setClassName("com.cvte.settings", "com.cvte.settings.Settings\$GeneralSettings"),
            Intent(Settings.ACTION_INPUT_METHOD_SETTINGS),
        )
        if (tries.none { runCatching { c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }) c.getSystemService(InputMethodManager::class.java).showInputMethodPicker()
    }
}
