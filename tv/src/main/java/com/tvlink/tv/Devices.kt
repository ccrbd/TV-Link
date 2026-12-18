package com.tvlink.tv

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Phones and computers that may control this TV. A six digit code shown on the TV is exchanged once
 * for a random long-lived token. Only a hash of the token is kept here.
 */
object Devices {
    /** Where a connected phone offers its videos. The key is its own password for them. */
    class Source(val host: String, val port: Int, val key: String)
    class Device(val id: String, val name: String)

    private lateinit var prefs: SharedPreferences
    private val rnd = SecureRandom()
    private var failures = 0
    private var lockedUntil = 0L
    private val sources = ConcurrentHashMap<String, Source>()
    private val byHash = ConcurrentHashMap<String, Device>()
    @Volatile var code = newCode(); private set
    lateinit var tvId: String; private set

    fun init(c: Context) {
        prefs = c.getSharedPreferences("devices", Context.MODE_PRIVATE)
        tvId = prefs.getString("tv", null) ?: hex(8).also { prefs.edit().putString("tv", it).apply() }
        val a = JSONArray(prefs.getString("list", "[]"))
        for (i in 0 until a.length()) a.getJSONObject(i).let { byHash[it.getString("hash")] = Device(it.getString("id"), it.getString("name")) }
        runCatching {
            val s = JSONObject(prefs.getString("sources", "{}")!!)
            for (id in s.keys()) s.getJSONObject(id).let { sources[id] = Source(it.getString("host"), it.getInt("port"), it.getString("key")) }
        }
    }

    private fun newCode() = "%06d".format(rnd.nextInt(1_000_000)).also { if (BuildConfig.DEBUG) android.util.Log.d("TVLinkTest", "code=$it") }
    private fun hex(n: Int) = ByteArray(n).also(rnd::nextBytes).joinToString("") { "%02x".format(it) }
    private fun hash(t: String) = MessageDigest.getInstance("SHA-256").digest(t.toByteArray()).joinToString("") { "%02x".format(it) }

    @Synchronized fun pair(attempt: String, id: String, name: String): String? {
        val now = SystemClock.elapsedRealtime()
        if (now < lockedUntil) return null
        if (attempt != code) {
            if (++failures >= 5) { failures = 0; lockedUntil = now + 30_000; code = newCode() }
            return null
        }
        require(ID.matches(id)) { "bad device id" }
        failures = 0
        code = newCode() // each code works once
        val token = hex(24)
        byHash.entries.removeAll { it.value.id == id } // pairing again replaces the old token
        byHash[hash(token)] = Device(id, name.trim().take(40).ifEmpty { "Device" })
        save()
        Log.add("paired ${name.take(40)}")
        return token
    }

    private fun save() {
        val a = JSONArray(); byHash.forEach { (h, d) -> a.put(JSONObject().put("hash", h).put("id", d.id).put("name", d.name)) }
        prefs.edit().putString("list", a.toString()).apply()
    }

    fun find(token: String?): Device? = token?.let { byHash[hash(it)] }
    fun names() = byHash.values.map { it.name }.sorted()
    fun name(id: String) = byHash.values.firstOrNull { it.id == id }?.name ?: "a phone"

    @Synchronized fun forgetAll() {
        byHash.clear(); sources.clear(); code = newCode()
        prefs.edit().remove("list").remove("sources").apply()
        Log.add("all devices forgotten")
    }

    /** Remembered, so the queue still plays after the TV was restarted. */
    fun setSource(id: String, s: Source) {
        sources[id] = s
        val o = JSONObject(); sources.forEach { (k, v) -> o.put(k, JSONObject().put("host", v.host).put("port", v.port).put("key", v.key)) }
        prefs.edit().putString("sources", o.toString()).apply()
    }
    fun source(id: String) = sources[id]

    /** Whether this TV could open a connection to each phone, checked when it connects. */
    val direct = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** Where this TV's player gets a file of a phone: from the phone itself, or through its connection. */
    /** Phones that send smaller copies of videos through their own connection (see [fileUrl]). */
    val small: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun fileUrl(id: String, path: String): String? {
        val s = sources[id] ?: return null
        if (direct[id] == false && Relay.online(id) && Relay.PHONE_PATH.matches(path))
            // Through the phone's own connection (mobile data), phones that can make a smaller copy of a video send that.
            return Relay.phoneAddress(id, if (id in small && path.startsWith("/v/")) "/z/" + path.removePrefix("/v/") else path)
        return "http://${s.host}:${s.port}$path?k=${s.key}"
    }

    private val ID = Regex("[0-9a-zA-Z-]{8,64}")
}
