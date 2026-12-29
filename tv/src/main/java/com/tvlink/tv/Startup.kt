package com.tvlink.tv

import android.accounts.AbstractAccountAuthenticator
import android.accounts.Account
import android.accounts.AccountAuthenticatorResponse
import android.accounts.AccountManager
import android.app.Service
import android.content.AbstractThreadedSyncAdapter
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
 * A second way to start with the TV. This TV never tells apps that it has started, and drops all saved jobs at each
 * restart (even Android's own periodic syncs); the selected keyboard starts us, until the TV deselects it.
 * But at every start Android calls each sync service whose account is still marked "not set up yet", to set it up.
 * Ours never says that it is set up, so it is called every time. Nothing is synced.
 * Android needs an account and a data provider for this; both are empty.
 */
object StartSync {
    private const val AUTHORITY = "com.tvlink.tv.start"
    private const val NOT_SET_UP = -1
    private val account = Account("TV Link", "com.tvlink.tv")

    fun keep(c: Context) {
        runCatching {
            val m = AccountManager.get(c)
            if (m.getAccountsByType(account.type).isEmpty() && !m.addAccountExplicitly(account, null, null)) { Log.add("no start sync: account refused"); return }
            if (ContentResolver.getIsSyncable(account, AUTHORITY) != NOT_SET_UP) ContentResolver.setIsSyncable(account, AUTHORITY, NOT_SET_UP)
        }.onFailure { Log.add("no start sync: $it") }
    }
}

class SyncService : Service() {
    private val adapter by lazy {
        object : AbstractThreadedSyncAdapter(this, false) {
            override fun onPerformSync(a: Account, e: Bundle, authority: String, p: ContentProviderClient, r: SyncResult) {
                Log.add("auto-start: sync" + if (LinkService.running) " (already running)" else "")
                LinkService.start(context)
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

    /** For the log at each start. */
    fun note(c: Context) {
        if (ours(c)) return
        val there = runCatching { c.getSystemService(InputMethodManager::class.java).enabledInputMethodList.any { it.packageName == c.packageName } }.getOrDefault(false)
        Log.add("our keyboard is not selected; selected: ${id(c).ifEmpty { "none" }}" + if (there) "" else "; ours is switched off too")
    }

    fun ours(c: Context) = id(c).startsWith("${c.packageName}/")

    /** Chooses our keyboard, by touch where this TV allows that. */
    fun turnOn(c: Context) { c.startActivity(Intent(c, KeyboardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

    /**
     * The settings page with "Input Method", for when Android's own window does not have our keyboard.
     * Not InputMethodLanguageActivity: that one is the languages of Android's keyboard, and opening it selects that keyboard.
     */
    fun settings(c: Context) {
        val tries = listOf(Intent().setClassName("com.cvte.settings", "com.cvte.settings.Settings\$GeneralSettings"), Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        if (tries.none { runCatching { c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }) Log.add("this TV has no page for choosing a keyboard")
    }
}
