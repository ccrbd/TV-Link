package com.tvlink.tv

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.accounts.AbstractAccountAuthenticator
import android.accounts.Account
import android.accounts.AccountAuthenticatorResponse
import android.accounts.AccountManager
import android.app.Service
import android.content.AbstractThreadedSyncAdapter
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentProviderClient
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SyncResult
import android.net.Uri
import android.os.Bundle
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

/**
 * A third way to start with the TV. Android's own sync scheduler keeps the timetable, not this app, so a force stop
 * (which removes our job and deselects our keyboard) leaves it alone. Nothing is really synced: being called is enough.
 * Android needs an account and a data provider for this; both are empty.
 */
object StartSync {
    private const val AUTHORITY = "com.tvlink.tv.start"
    private const val PERIOD = 15 * 60L // the shortest Android allows; after a night switched off it is overdue
    private val account = Account("TV Link", "com.tvlink.tv")

    fun keep(c: Context) {
        runCatching {
            val m = AccountManager.get(c)
            val known = m.getAccountsByType(account.type).isNotEmpty()
            if (known && ContentResolver.getPeriodicSyncs(account, AUTHORITY).isNotEmpty()) return
            if (known) Log.add("the start sync is gone too")
            else if (!m.addAccountExplicitly(account, null, null)) { Log.add("no start sync: account refused"); return }
            ContentResolver.setIsSyncable(account, AUTHORITY, 1)
            ContentResolver.setSyncAutomatically(account, AUTHORITY, true)
            ContentResolver.addPeriodicSync(account, AUTHORITY, Bundle.EMPTY, PERIOD)
            Log.add("start sync set" + if (ContentResolver.getMasterSyncAutomatically()) "" else ", but sync is off in the TV's settings")
        }.onFailure { Log.add("no start sync: $it") }
    }
}

class SyncService : Service() {
    private val adapter by lazy {
        object : AbstractThreadedSyncAdapter(this, true) {
            override fun onPerformSync(a: Account, e: Bundle, authority: String, p: ContentProviderClient, r: SyncResult) {
                if (!LinkService.running) { Log.add("auto-start: sync"); LinkService.start(context) }
            }
        }
    }
    override fun onBind(i: Intent) = adapter.syncAdapterBinder
}

/** The account has no password and nothing to sign in to. */
class AccountService : Service() {
    private val auth by lazy {
        object : AbstractAccountAuthenticator(this) {
            override fun editProperties(r: AccountAuthenticatorResponse?, t: String?) = null
            override fun addAccount(r: AccountAuthenticatorResponse?, t: String?, a: String?, f: Array<String>?, o: Bundle?) = null
            override fun confirmCredentials(r: AccountAuthenticatorResponse?, a: Account?, o: Bundle?) = null
            override fun getAuthToken(r: AccountAuthenticatorResponse?, a: Account?, t: String?, o: Bundle?) = null
            override fun getAuthTokenLabel(t: String?) = null
            override fun updateCredentials(r: AccountAuthenticatorResponse?, a: Account?, t: String?, o: Bundle?) = null
            override fun hasFeatures(r: AccountAuthenticatorResponse?, a: Account?, f: Array<String>?) = null
        }
    }
    override fun onBind(i: Intent) = auth.iBinder
}

class EmptyProvider : ContentProvider() {
    override fun onCreate() = true
    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
    override fun getType(u: Uri) = null
    override fun insert(u: Uri, v: ContentValues?) = null
    override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}

/** Which keyboard the TV has selected. Ours is both the phone's arrow keys and what starts us with the TV. */
object Chosen {
    fun id(c: Context): String = Settings.Secure.getString(c.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()

    /** For the log at each start: what the TV did to us while we were not running. */
    fun note(c: Context) {
        // Android removes an app's waiting jobs only when the app is force-stopped, which also deselects its keyboard.
        if (c.getSharedPreferences("app", Context.MODE_PRIVATE).getBoolean("job", false) && !StartJob.waiting(c)) Log.add("our waiting job is gone (the TV force-stopped this app, or drops saved jobs)")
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
