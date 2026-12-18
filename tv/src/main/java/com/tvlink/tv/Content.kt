package com.tvlink.tv

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * Soft updates: the web page for computers, the channel lists and the channel page script can change without a new app.
 *
 * The TV reads content/manifest.json from the public repository once a day (and when a phone or the web page asks). The manifest names one commit and the
 * SHA-256 of each file at that commit, and it is signed with a key that is not in the repository (signing/content.pem),
 * so nobody else can send files to TVs, not even with the GitHub account. Files are taken only when the manifest's version
 * is newer than the files inside the app, and only by app versions it allows (minApp). See tools/publish-content.py.
 */
object Content {
    /** The version of the files inside this app: the newest update published when it was built (set by the build), at least 3. */
    val BUNDLED = maxOf(3, BuildConfig.CONTENT)
    private const val BASE = "https://raw.githubusercontent.com/ccrbd/TV-Link/"
    private const val EVERY = 24 * 3600_000L // once a day; phones and the web page can also ask at once
    private const val KEY = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE8XTxX2Ak3ovFHWOpmZASfxQeAovQMhz612VDDL0zR2bBBYlFkQVEOdF0SwE7l0qYW8+glzst+J1EIcdzdAl/rw=="
    private val PATH = Regex("^(index\\.html|lists/[^/]{1,80}\\.m3u|web/[a-z0-9-]{1,40}\\.js)$")

    @Volatile var lastError = ""; private set
    @Volatile var checked = 0L; private set

    private fun dir(c: Context) = File(c.filesDir, "content")
    private fun state(c: Context) = runCatching { JSONObject(File(dir(c), "current.json").readText()) }.getOrNull()

    /** The version in use: the downloaded one when it is newer than the app's own files. */
    fun version(c: Context) = maxOf(BUNDLED, state(c)?.optInt("version") ?: 0)

    /** A file's text: downloaded if newer, else from the app. Also works in the browser's own process. */
    fun text(c: Context, path: String): String? {
        state(c)?.takeIf { it.optInt("version") > BUNDLED }?.let { st ->
            if (st.optJSONObject("files")?.has(path) == true)
                runCatching { File(dir(c), st.getInt("version").toString() + "/" + path).readText() }.getOrNull()?.let { return it }
        }
        return runCatching { c.assets.open(path).bufferedReader().use { it.readText() } }.getOrNull()
    }

    /** The names of the channel lists in use, without ".m3u". */
    fun lists(c: Context): List<String> {
        val st = state(c)?.takeIf { it.optInt("version") > BUNDLED }?.optJSONObject("files")
        val names = st?.keys()?.asSequence()?.filter { it.startsWith("lists/") }?.toList() ?: c.assets.list("lists").orEmpty().map { "lists/$it" }
        return names.filter { it.endsWith(".m3u") }.map { it.removePrefix("lists/").removeSuffix(".m3u") }.sorted()
    }

    fun start(c: Context) = Thread({
        Thread.sleep(60_000)
        while (true) { runCatching { check(c) }; Thread.sleep(EVERY) }
    }, "content").apply { isDaemon = true; start() }

    private fun base(c: Context) = if (BuildConfig.DEBUG) File(c.filesDir, "content-base.txt").takeIf { it.exists() }?.readText()?.trim() ?: BASE else BASE

    private fun get(url: String, max: Int): ByteArray {
        val h = URL(url).openConnection() as HttpURLConnection
        h.connectTimeout = 15_000; h.readTimeout = 30_000; h.instanceFollowRedirects = true
        try {
            if (h.responseCode != 200) throw Exception("HTTP ${h.responseCode} for ${url.substringAfterLast('/')}")
            val out = java.io.ByteArrayOutputStream(); val b = ByteArray(16384)
            h.inputStream.use { i -> while (true) { val n = i.read(b); if (n < 0) break; out.write(b, 0, n); if (out.size() > max) throw Exception("too big") } }
            return out.toByteArray()
        } finally { h.disconnect() }
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** Looks for newer files and takes them. Returns what happened, in words. */
    @Synchronized fun check(c: Context): String {
        checked = System.currentTimeMillis()
        val r = runCatching {
            val base = base(c)
            val m = get(base + "main/content/manifest.json?t=$checked", 65536)
            val sig = get(base + "main/content/manifest.sig?t=$checked", 1024)
            val v = Signature.getInstance("SHA256withECDSA")
            v.initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.decode(KEY, Base64.DEFAULT))))
            v.update(m)
            if (!v.verify(sig)) throw Exception("the update is not signed with our key")
            val o = JSONObject(String(m))
            val ver = o.getInt("version")
            if (ver <= version(c)) return@runCatching "up to date ($ver)"
            if (BuildConfig.VERSION_CODE < o.optInt("minApp")) return@runCatching "update $ver needs a newer app"
            val commit = o.getString("commit"); require(Regex("^[0-9a-f]{40}$").matches(commit)) { "bad commit" }
            val files = o.getJSONObject("files")
            val tmp = File(dir(c), "$ver.part").apply { deleteRecursively(); mkdirs() }
            for (path in files.keys()) {
                require(PATH.matches(path)) { "bad file name $path" }
                val f = files.getJSONObject(path)
                val b = get(base + commit + "/" + f.getString("from"), 4_000_000)
                if (sha(b) != f.getString("sha256")) throw Exception("$path does not match the signed update")
                File(tmp, path).apply { parentFile?.mkdirs(); writeBytes(b) }
            }
            val done = File(dir(c), ver.toString()).apply { deleteRecursively() }
            if (!tmp.renameTo(done)) throw Exception("could not keep the files")
            val cur = File(dir(c), "current.json.part"); cur.writeText(JSONObject().put("version", ver).put("files", files).toString())
            cur.renameTo(File(dir(c), "current.json"))
            dir(c).listFiles()?.filter { it.isDirectory && it.name != ver.toString() }?.forEach { it.deleteRecursively() }
            Log.add("content update $ver taken: ${files.keys().asSequence().joinToString(", ")}")
            Lib.contentChanged()
            "took update $ver"
        }
        lastError = r.exceptionOrNull()?.let { "${it.message ?: it}" } ?: ""
        r.exceptionOrNull()?.let { Log.add("content update: $lastError") }
        return r.getOrElse { "failed: $lastError" }
    }
}
