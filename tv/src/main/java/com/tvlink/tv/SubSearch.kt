package com.tvlink.tv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** What a file name says about a film or an episode. */
data class Guess(val query: String, val season: Int? = null, val episode: Int? = null, val year: Int? = null)

/**
 * Finds subtitles on OpenSubtitles for the video that plays, with the TV's own remote. It uses the API key a phone gave
 * this TV (see [Subtitles.key]). The person's login stays on the phone, so here only the site's few daily downloads
 * without a login are possible.
 */
object SubSearch {
    private const val AGENT = "TVLink v1.1"
    private const val BASE = "https://api.opensubtitles.com/api/v1"
    val LANGS = listOf("en" to "English", "bn" to "Bangla", "hi" to "Hindi", "ur" to "Urdu", "ar" to "Arabic", "ta" to "Tamil", "te" to "Telugu", "ml" to "Malayalam", "ko" to "Korean", "ja" to "Japanese", "zh-cn" to "Chinese",
        "tr" to "Turkish", "es" to "Spanish", "fr" to "French", "de" to "German", "it" to "Italian", "ru" to "Russian", "id" to "Indonesian")
    private lateinit var langFile: File
    private var api = BASE

    fun init(c: Context) {
        langFile = File(c.filesDir, "sub-language")
        // Test builds can be pointed at a stand-in for the site.
        if (BuildConfig.DEBUG) File(c.filesDir, "opensubs.base").takeIf { it.exists() }?.let { api = it.readText().trim() }
    }

    /** The language looked for last. */
    var lang: String
        get() = runCatching { langFile.readText().trim() }.getOrNull()?.takeIf { l -> LANGS.any { it.first == l } } ?: "en"
        set(v) { runCatching { langFile.replaceText(v) } }

    private val TAGS = Regex("(?i)\\b(2160p|1080p|720p|576p|480p|360p|4k|uhd|x26[45]|h\\.?26[45]|hevc|avc|xvid|divx|web[ -]?dl|web[ -]?rip|web|blu[ -]?ray|brrip|bdrip|hdrip|dvdrip|dvdscr|hdtv|hdcam|camrip|remux|proper|repack|extended|unrated|imax|10bit|8bit|hdr10?|dv|aac[0-9. ]*|ac3|dts|ddp?[0-9. ]*|atmos|yts|yify|rarbg|esub|dual audio|multi)\\b")

    /** The same reading of names as on the phone. A title made by TV Link ("Ahsoka (2023) · S01E01 · Part One") works too. */
    fun guess(raw: String): Guess {
        var t = raw.trim()
        if (t.substringAfterLast('.', "").lowercase() in Lib.VIDEO) t = t.substringBeforeLast('.')
        t = t.replace(Regex("[._]+"), " ").replace(Regex("[\\[\\](){}·]"), " ").replace(Regex("\\s+"), " ").trim()
        var cut = t.length
        var season: Int? = null; var episode: Int? = null; var year: Int? = null
        val ep = Regex("(?i)\\bs(\\d{1,2}) ?e(\\d{1,4})\\b").find(t) ?: Regex("(?i)\\b(\\d{1,2})x(\\d{2})\\b").find(t)
        if (ep != null) { season = ep.groupValues[1].toInt(); episode = ep.groupValues[2].toInt(); cut = minOf(cut, ep.range.first) }
        Regex("\\b(19[2-9]\\d|20[0-4]\\d)\\b").findAll(t).firstOrNull { it.range.first > 0 }?.let { year = it.value.toInt(); cut = minOf(cut, it.range.first) }
        TAGS.find(t)?.let { if (it.range.first > 0) cut = minOf(cut, it.range.first) }
        return Guess(t.substring(0, cut).trim(' ', '-').ifEmpty { t }, season, episode, if (season == null) year else null)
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

    private fun hashOf(url: String): String? = runCatching {
        fun part(range: String): Pair<ByteArray, Long> = Reach.open(url, "bytes=$range").let { r ->
            r.body.use { i ->
                if (r.code != 206) throw IOException("no ranges")
                bytes(i, 65_536) to (r.headers["content-range"]?.substringAfter('/')?.toLongOrNull() ?: throw IOException("no size"))
            }
        }
        val (head, size) = part("0-65535")
        movieHash(size, head, part("${size - 65_536}-${size - 1}").first)
    }.getOrNull()

    private fun bytes(i: InputStream, max: Int): ByteArray {
        val b = ByteArray(max); var n = 0
        while (n < max) { val r = i.read(b, n, max - n); if (r < 0) break; n += r }
        return b.copyOf(n)
    }

    private fun call(path: String, post: JSONObject? = null): JSONObject {
        val key = Subtitles.key().ifEmpty { throw IOException("The TV has no OpenSubtitles key. Add it once in TV Link on a phone: Subtitles, then the gear button.") }
        val c = URL(api + path).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000; c.readTimeout = 20_000
            c.setRequestProperty("Api-Key", key); c.setRequestProperty("User-Agent", AGENT); c.setRequestProperty("Accept", "application/json")
            val code = try {
                if (post != null) { c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(post.toString().toByteArray()) } }
                c.responseCode
            } catch (e: IOException) { throw IOException("OpenSubtitles could not be reached. Is the TV online?") }
            val o = runCatching { JSONObject((if (code >= 400) c.errorStream else c.inputStream).use { it.readBytes() }.toString(Charsets.UTF_8)) }.getOrDefault(JSONObject())
            if (code in 200..299) return o
            val said = o.optString("message").ifEmpty { o.optJSONArray("errors")?.optString(0).orEmpty() }.take(160)
            throw IOException(when (code) {
                401, 403 -> "OpenSubtitles did not accept the TV's key" + if (said.isEmpty()) "" else " ($said)"
                406, 429 -> "OpenSubtitles allows no more downloads for now. Use the phone, where you can be logged in, or try later."
                else -> "OpenSubtitles answered $code" + if (said.isEmpty()) "" else ": $said"
            })
        } finally { c.disconnect() }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 }.toSet()

    /** Subtitles for a video, best first: made for this very file, then by name and how often they were taken. */
    fun search(title: String, url: String, lang: String): JSONArray {
        val g = guess(title)
        val hash = hashOf(url)
        val exact = if (hash == null) emptyList() else runCatching { list(call("/subtitles?languages=$lang&moviehash=$hash")).filter { it.optBoolean("exact") } }.getOrDefault(emptyList())
        // The site wants its parameters in order and in small letters.
        val q = (g.episode?.let { "episode_number=$it&" } ?: "") + "languages=$lang&query=" + enc(g.query.lowercase()) + (g.season?.let { "&season_number=$it" } ?: "") + (g.year?.let { "&year=$it" } ?: "")
        val byName = try { list(call("/subtitles?$q")) } catch (e: IOException) { if (exact.isEmpty()) throw e else emptyList() }
        val want = words(g.query)
        val same = byName.filter { words(it.optString("title") + " " + it.optString("name")).containsAll(want) }.ifEmpty { byName }
        val all = (exact + same).distinctBy { it.getLong("file") }.sortedWith(compareByDescending<JSONObject> { it.optBoolean("exact") }.thenBy { it.optBoolean("machine") }.thenByDescending { it.optInt("downloads") })
        return JSONArray(all.take(40))
    }

    private fun list(o: JSONObject): List<JSONObject> {
        val data = o.optJSONArray("data") ?: return emptyList()
        return (0 until data.length()).mapNotNull { k ->
            val a = data.optJSONObject(k)?.optJSONObject("attributes") ?: return@mapNotNull null
            val f = a.optJSONArray("files")?.optJSONObject(0) ?: return@mapNotNull null
            fun s(x: JSONObject?, n: String) = if (x == null || x.isNull(n)) "" else x.optString(n)
            val id = f.optLong("file_id"); if (id <= 0) return@mapNotNull null
            JSONObject().put("file", id).put("name", s(a, "release").ifEmpty { s(f, "file_name") }.take(200)).put("lang", s(a, "language")).put("downloads", a.optInt("download_count"))
                .put("exact", a.optBoolean("moviehash_match")).put("hearing", a.optBoolean("hearing_impaired")).put("machine", a.optBoolean("ai_translated") || a.optBoolean("machine_translated"))
                .put("title", s(a.optJSONObject("feature_details"), "title").ifEmpty { s(a.optJSONObject("feature_details"), "movie_name") })
        }
    }

    /** Downloads one of the found subtitles. */
    fun get(file: Long): File {
        val link = call("/download", JSONObject().put("file_id", file)).optString("link").ifEmpty { throw IOException("OpenSubtitles gave no file") }
        return Subtitles.fetch(link, "srt")
    }
}
