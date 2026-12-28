package com.tvlink.phone

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

val SUB_KINDS = setOf("srt", "ass", "ssa", "vtt", "sub", "smi", "txt")

/** What a file name says about a film or an episode. */
data class Guess(val query: String, val season: Int? = null, val episode: Int? = null, val year: Int? = null)

private val TAGS = Regex("(?i)\\b(2160p|1080p|720p|576p|480p|360p|4k|uhd|x26[45]|h\\.?26[45]|hevc|avc|xvid|divx|web[ -]?dl|web[ -]?rip|web|blu[ -]?ray|brrip|bdrip|hdrip|dvdrip|dvdscr|hdtv|hdcam|camrip|remux|proper|repack|extended|unrated|imax|10bit|8bit|hdr10?|dv|aac[0-9. ]*|ac3|dts|ddp?[0-9. ]*|atmos|yts|yify|rarbg|esub|dual audio|multi)\\b")

fun guess(raw: String): Guess {
    var t = raw.trim()
    t.substringAfterLast('.', "").lowercase().let { if (it in setOf("mkv", "mp4", "avi", "mov", "webm", "m4v", "ts", "wmv", "flv", "mpg", "mpeg")) t = t.substringBeforeLast('.') }
    t = t.replace(Regex("[._]+"), " ").replace(Regex("[\\[\\](){}·]"), " ").replace(Regex("\\s+"), " ").trim()
    var cut = t.length
    var season: Int? = null; var episode: Int? = null; var year: Int? = null
    val ep = Regex("(?i)\\bs(\\d{1,2}) ?e(\\d{1,4})\\b").find(t) ?: Regex("(?i)\\b(\\d{1,2})x(\\d{2})\\b").find(t)
    if (ep != null) { season = ep.groupValues[1].toInt(); episode = ep.groupValues[2].toInt(); cut = minOf(cut, ep.range.first) }
    else Regex("(?i)\\bseason ?(\\d{1,2})\\b").find(t)?.let { season = it.groupValues[1].toInt(); cut = minOf(cut, it.range.first) }
    Regex("\\b(19[2-9]\\d|20[0-4]\\d)\\b").findAll(t).firstOrNull { it.range.first > 0 }?.let { year = it.value.toInt(); cut = minOf(cut, it.range.first) }
    TAGS.find(t)?.let { if (it.range.first > 0) cut = minOf(cut, it.range.first) }
    val q = t.substring(0, cut).trim(' ', '-').ifEmpty { t }
    return Guess(q, season, episode, if (season == null) year else null)
}

/** The OpenSubtitles fingerprint: the size plus the 64-bit sums of the first and last 64 KB. */
fun movieHash(size: Long, head: ByteArray, tail: ByteArray): String? {
    if (size < 131_072 || head.size < 65_536 || tail.size < 65_536) return null
    var h = size
    for (b in listOf(head, tail)) for (i in 0 until 65_536 step 8) {
        var w = 0L
        for (k in 7 downTo 0) w = (w shl 8) or (b[i + k].toLong() and 0xFF)
        h += w
    }
    return "%016x".format(h)
}

/** A subtitle that can be added from the search. */
class Found(val fileId: Long, val name: String, val lang: String, val downloads: Int, val exact: Boolean, val hearing: Boolean, val machine: Boolean, val title: String)

/** Language codes OpenSubtitles understands, with names people know. */
val LANGS = listOf("en" to "English", "bn" to "Bangla", "hi" to "Hindi", "ur" to "Urdu", "ar" to "Arabic", "ms" to "Malay", "id" to "Indonesian", "es" to "Spanish",
    "fr" to "French", "de" to "German", "it" to "Italian", "pt-br" to "Portuguese (Brazil)", "tr" to "Turkish", "ru" to "Russian", "zh-cn" to "Chinese", "ja" to "Japanese", "ko" to "Korean")
fun langName(code: String) = LANGS.firstOrNull { it.first == code.lowercase() }?.second ?: code

class Problem(msg: String) : IOException(msg)

/** Searching OpenSubtitles with the person's own free account. */
object OpenSubs {
    private const val AGENT = "TVLink v1.1"
    private const val API = "https://api.opensubtitles.com/api/v1"
    private lateinit var prefs: SharedPreferences
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    val ready = MutableStateFlow(false)
    val langs = MutableStateFlow(listOf("en"))

    fun init(c: Context) {
        prefs = c.getSharedPreferences("opensubs", Context.MODE_PRIVATE)
        ready.value = key().isNotEmpty()
        langs.value = prefs.getString("langs", null)?.split(',')?.filter { it.isNotBlank() } ?: listOf("en")
    }
    fun key() = prefs.getString("key", "").orEmpty()
    fun user() = prefs.getString("user", "").orEmpty()
    fun pass() = prefs.getString("pass", "").orEmpty()
    fun save(key: String, user: String, pass: String) {
        prefs.edit().putString("key", key.trim()).putString("user", user.trim()).putString("pass", pass).remove("token").remove("base").apply()
        ready.value = key.isNotBlank()
    }
    /** The TV keeps the API key for all its phones: a phone without one takes it from there, the first one with it gives it. */
    suspend fun share() {
        val o = Tv.lib("/api/subkey") ?: return
        if (!o.has("key")) return // an older TV app
        val there = o.optString("key")
        if (key().isEmpty() && there.isNotEmpty()) { prefs.edit().putString("key", there).apply(); ready.value = true }
        else if (key().isNotEmpty() && there.isEmpty()) give()
    }
    suspend fun give() { Tv.lib("/api/subkey", JSONObject().put("key", key())) }
    fun setLangs(l: List<String>) { val v = l.ifEmpty { listOf("en") }; langs.value = v; prefs.edit().putString("langs", v.joinToString(",")).apply() }

    private fun req(url: String) = Request.Builder().url(url).header("Api-Key", key()).header("User-Agent", AGENT).header("Accept", "application/json")

    private fun call(r: Request): JSONObject = try {
        http.newCall(r).execute().use { res ->
            val body = res.body?.string().orEmpty()
            val o = runCatching { JSONObject(body) }.getOrNull() ?: JSONObject()
            val said = o.optString("message").ifEmpty { o.optJSONArray("errors")?.optString(0).orEmpty() }
            when {
                res.isSuccessful -> o
                res.code == 401 || res.code == 403 -> throw Problem("OpenSubtitles did not accept the API key or the login. Check them with the gear button." + if (said.isNotEmpty()) " ($said)" else "")
                res.code == 406 || res.code == 429 -> throw Problem("OpenSubtitles: " + said.ifEmpty { "too many downloads or searches for now. Try again later." } + o.optString("reset_time").let { if (it.isNotEmpty()) " Resets in $it." else "" })
                else -> throw Problem("OpenSubtitles answered ${res.code}" + if (said.isNotEmpty()) ": $said" else "")
            }
        }
    } catch (e: Problem) { throw e } catch (e: IOException) { throw Problem("Could not reach OpenSubtitles. Is the phone online?") }

    /** Logs in when a user name was given; downloads then count on that account. */
    private fun token(force: Boolean = false): String? {
        if (user().isEmpty()) return null
        val at = prefs.getLong("at", 0)
        if (!force && System.currentTimeMillis() - at < 20 * 3600_000L) prefs.getString("token", null)?.let { return it }
        val b = JSONObject().put("username", user()).put("password", prefs.getString("pass", "")).toString().toRequestBody(null)
        val o = call(req("$API/login").header("Content-Type", "application/json").post(b).build())
        val base = o.optString("base_url").takeIf { it.isNotEmpty() }?.let { if (it.startsWith("http")) it else "https://$it" }?.let { "$it/api/v1" } ?: API
        prefs.edit().putString("token", o.getString("token")).putString("base", base).putLong("at", System.currentTimeMillis()).apply()
        return o.getString("token")
    }
    private fun base() = prefs.getString("base", null) ?: API

    private fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 }.toSet()

    suspend fun search(g: Guess, hash: String?, langs: List<String>): List<Found> = withContext(Dispatchers.IO) {
        fun one(byHash: Boolean): List<Found> {
            // The service wants its parameters in order and in lower case.
            val u = "$API/subtitles".toHttpUrl().newBuilder()
            g.episode?.takeIf { !byHash }?.let { u.addQueryParameter("episode_number", "$it") }
            u.addQueryParameter("languages", langs.map { it.lowercase() }.sorted().joinToString(","))
            if (byHash) u.addQueryParameter("moviehash", hash) else u.addQueryParameter("query", g.query.lowercase())
            g.season?.takeIf { !byHash }?.let { u.addQueryParameter("season_number", "$it") }
            g.year?.takeIf { !byHash }?.let { u.addQueryParameter("year", "$it") }
            val data = call(req(u.build().toString()).get().build()).optJSONArray("data") ?: return emptyList()
            return (0 until data.length()).mapNotNull { k ->
                val a = data.getJSONObject(k).optJSONObject("attributes") ?: return@mapNotNull null
                val f = a.optJSONArray("files")?.optJSONObject(0) ?: return@mapNotNull null
                val fd = a.optJSONObject("feature_details")
                Found(f.optLong("file_id"), a.optString("release").ifEmpty { f.optString("file_name") }, a.optString("language"), a.optInt("download_count"),
                    // Only the service's own word makes a file "exact": for a file it does not know, a search by
                    // fingerprint answers with any popular subtitles.
                    a.optBoolean("moviehash_match"), a.optBoolean("hearing_impaired"),
                    a.optBoolean("ai_translated") || a.optBoolean("machine_translated"),
                    fd?.optString("title").orEmpty().ifEmpty { fd?.optString("movie_name").orEmpty() }.let { t ->
                        val y = fd?.optInt("year") ?: 0; if (t.isNotEmpty() && y > 1900 && "$y" !in t) "$t ($y)" else t })
            }.filter { it.fileId > 0 }
        }
        val exact = if (hash != null) runCatching { one(true) }.getOrDefault(emptyList()).filter { it.exact } else emptyList()
        // Results for other films (the service also finds partly matching names) only when nothing better is found.
        val want = words(g.query)
        val byName = (if (g.query.isNotBlank()) one(false) else emptyList()).let { l ->
            val same = l.filter { f -> words(f.title + " " + f.name).containsAll(want) }
            same.ifEmpty { l }
        }
        (exact + byName).distinctBy { it.fileId }
            .sortedWith(compareByDescending<Found> { it.exact }.thenBy { langs.indexOf(it.lang).let { i -> if (i < 0) 99 else i } }.thenBy { it.machine }.thenByDescending { it.downloads })
    }

    /** A short-lived address of the file, and how many downloads are left today. */
    suspend fun link(id: Long): Pair<String, String> = withContext(Dispatchers.IO) {
        fun go(t: String?): JSONObject {
            val r = req("${base()}/download").header("Content-Type", "application/json").post(JSONObject().put("file_id", id).toString().toRequestBody(null))
            if (t != null) r.header("Authorization", "Bearer $t")
            return call(r.build())
        }
        val o = try { go(token()) } catch (e: Problem) { if (user().isNotEmpty() && e.message.orEmpty().contains("login", true)) go(token(true)) else throw e }
        val left = if (o.has("remaining")) "${o.optInt("remaining")} downloads left today" else ""
        o.getString("link") to left
    }

    /** The fingerprint of a video on this phone or on the web, or null when it cannot be read. */
    suspend fun hashOf(c: Context, uri: Uri?, url: String?): String? = withContext(Dispatchers.IO) {
        runCatching {
            if (uri != null) c.contentResolver.openFileDescriptor(uri, "r")!!.use { fd ->
                val size = fd.statSize
                java.io.FileInputStream(fd.fileDescriptor).use { s ->
                    val ch = s.channel
                    fun read(at: Long): ByteArray { val b = java.nio.ByteBuffer.allocate(65_536); ch.position(at); while (b.hasRemaining() && ch.read(b) > 0) {}; return b.array() }
                    movieHash(size, read(0), read(size - 65_536))
                }
            } else if (url != null && url.startsWith("http")) {
                fun part(range: String): Pair<ByteArray, Long> = http.newCall(Request.Builder().url(url).header("Range", "bytes=$range").build()).execute().use { r ->
                    if (r.code != 206) throw IOException("no ranges")
                    val total = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: throw IOException("no size")
                    r.body!!.bytes() to total
                }
                val (head, size) = part("0-65535")
                movieHash(size, head, part("${size - 65_536}-${size - 1}").first)
            } else null
        }.getOrNull()
    }
}

/** A subtitle file on this phone. */
class SubFile(val uri: Uri, val name: String) { val kind get() = name.substringAfterLast('.').lowercase() }

/** Folders the person allowed this app to look in for subtitle files next to their videos. */
object SubFolders {
    private lateinit var prefs: SharedPreferences
    val folders = MutableStateFlow<List<Uri>>(emptyList())
    fun init(c: Context) {
        prefs = c.getSharedPreferences("subfolders", Context.MODE_PRIVATE)
        val have = c.contentResolver.persistedUriPermissions.map { it.uri }.toSet()
        folders.value = prefs.getStringSet("trees", emptySet())!!.map(Uri::parse).filter { it in have }
    }
    fun add(c: Context, tree: Uri) {
        runCatching { c.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        folders.value = (folders.value.filter { it != tree } + tree); save()
    }
    fun remove(c: Context, tree: Uri) {
        runCatching { c.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        folders.value = folders.value.filter { it != tree }; save()
    }
    private fun save() = prefs.edit().putStringSet("trees", folders.value.map { it.toString() }.toSet()).apply()
    fun label(tree: Uri) = DocumentsContract.getTreeDocumentId(tree).let { id -> id.substringAfter(':').ifEmpty { "Whole " + if (id.startsWith("primary")) "phone storage" else "card" } }

    /** True when the person allowed reading all files: then every folder works, with no folder to allow. */
    fun allFiles() = Build.VERSION.SDK_INT >= 30 && android.os.Environment.isExternalStorageManager()
    fun any() = allFiles() || folders.value.isNotEmpty()

    private val VIDEO_KINDS = setOf("mp4", "mkv", "avi", "mov", "m4v", "webm", "ts", "m2ts", "mpg", "mpeg", "wmv", "flv", "3gp")
    private val LOOSE_KINDS = SUB_KINDS - "txt"
    private fun words(n: String) = n.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
    /** Words in file names that say how a film was made, not what it is. */
    private val TAGS = Regex("\\d{3,4}p|4k|uhd|hdr|brrip|bdrip|bluray|blu|ray|web|webrip|webdl|dl|hdtv|hdrip|dvdrip|dvd|x264|x265|h264|h265|hevc|avc|aac|ac3|dts|yify|yts|rarbg|proper|repack|extended|remastered|10bit|8bit")

    /** The film's own words in a file name: up to the first word like 720p or BrRip. */
    private fun title(n: String) = words(n).takeWhile { !TAGS.matches(it) }

    /**
     * Which of the names in a video's folder are its subtitles: the same name ("Film.srt", "Film.en.srt"),
     * a name with the same title ("Film 2011 English.srt" for "Film.2011.720p.BrRip.mp4"), or, when the folder has
     * only this one video, every subtitle file in it.
     */
    fun matching(video: String, names: List<String>): List<String> {
        val base = video.substringBeforeLast('.').lowercase()
        val subs = names.filter { it.substringAfterLast('.').lowercase() in SUB_KINDS }
        val same = subs.filter { val l = it.lowercase(); l.startsWith("$base.") && l.length - base.length <= 24 }
        if (same.isNotEmpty()) return same
        val loose = subs.filter { it.substringAfterLast('.').lowercase() in LOOSE_KINDS }
        if (names.count { it.substringAfterLast('.').lowercase() in VIDEO_KINDS } <= 1) return loose.take(6)
        val v = title(base)
        if (v.joinToString("").length < 4) return emptyList()
        return loose.filter { n ->
            val w = title(n.substringBeforeLast('.'))
            // The subtitle's name starts with the film's title, or is the film's title without the year and the rest.
            (w.size >= v.size && w.subList(0, v.size) == v) || (w.joinToString("").length >= 4 && v.size > w.size && v.subList(0, w.size) == w)
        }.take(6)
    }

    /** Subtitle files that go with the video, from its folder. */
    fun besides(c: Context, v: Video): List<SubFile> = runCatching {
        // Older Android versions, or all files allowed: read the folder by its path.
        val dir = when {
            Build.VERSION.SDK_INT < 29 && v.data.isNotEmpty() -> File(v.data).parentFile
            allFiles() && v.rel.isNotEmpty() -> {
                val root = if (v.vol == MediaStore.VOLUME_EXTERNAL_PRIMARY || v.vol.isEmpty()) android.os.Environment.getExternalStorageDirectory()
                    else File("/storage/" + v.vol.uppercase())
                File(root, v.rel)
            }
            else -> null
        }
        if (dir != null) {
            val files = dir.listFiles()?.filter { it.isFile } ?: emptyList()
            val pick = matching(v.file, files.map { it.name }).toSet()
            android.util.Log.i("TVLink", "subtitles for ${v.file}: ${files.size} files in $dir, using $pick")
            return@runCatching files.filter { it.name in pick }.map { SubFile(Uri.fromFile(it), it.name) }
        }
        val vol = if (v.vol == MediaStore.VOLUME_EXTERNAL_PRIMARY || v.vol.isEmpty()) "primary" else v.vol.uppercase()
        val folderId = "$vol:" + v.rel.trimEnd('/')
        for (tree in folders.value) {
            val root = DocumentsContract.getTreeDocumentId(tree)
            val inside = folderId == root || folderId.startsWith(if (root.endsWith(':')) root else "$root/")
            if (!inside) continue
            val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folderId)
            val all = ArrayList<Pair<String, String>>()
            c.contentResolver.query(kids, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { q ->
                while (q.moveToNext()) { val n = q.getString(1) ?: continue; all.add(q.getString(0) to n) }
            }
            val pick = matching(v.file, all.map { it.second }).toSet()
            val out = all.filter { it.second in pick }.map { (id, n) -> SubFile(DocumentsContract.buildDocumentUriUsingTree(tree, id), n) }
            if (out.isNotEmpty()) return@runCatching out
        }
        emptyList()
    }.onFailure { android.util.Log.w("TVLink", "subtitles next to ${v.file}", it) }.getOrDefault(emptyList())
}
