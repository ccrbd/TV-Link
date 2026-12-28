package com.tvlink.tv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * Posters, story, rating and episode names for the library's folders, from TMDB (themoviedb.org), with the owner's own
 * key. Series folders name their TMDB number ("[tmdb-71738]"); movie folders ("Title (2011)") are looked up by name.
 * What was found is kept on the TV, so each folder is asked about once.
 */
object Tmdb {
    private const val API = "https://api.themoviedb.org/3"
    private const val IMG = "https://image.tmdb.org/t/p/"
    private const val MAX = 6000
    private const val MISS_AGAIN = 3 * 24 * 3600_000L
    private var file: File? = null
    private var keyFile: File? = null
    @Volatile private var key = ""
    private val cache = LinkedHashMap<String, JSONObject>(256, 0.75f, true)
    private val disk = Executors.newSingleThreadExecutor()
    private var dirty = false

    val on get() = key.isNotEmpty()

    @Synchronized fun init(c: Context) {
        file = File(c.filesDir, "tmdb.json"); keyFile = File(c.filesDir, "tmdb.key")
        key = runCatching { keyFile!!.readText().trim() }.getOrDefault("")
        runCatching { val o = JSONObject(file!!.readText()); o.keys().forEach { cache[it] = o.getJSONObject(it) } }
    }

    /** Checks the key with TMDB before keeping it. Empty turns details off. */
    fun setKey(k: String): String {
        val t = k.trim()
        if (t.isEmpty()) { key = ""; keyFile?.delete(); return "" }
        if (t.length > 2000 || t.any { it.isWhitespace() }) return "That does not look like a TMDB key"
        val ok = runCatching { get("/configuration", t); true }.getOrElse { return if (it.message?.contains("401") == true) "TMDB did not accept that key" else "TMDB could not be reached: ${it.message}" }
        if (ok) { key = t; keyFile?.replaceText(t); synchronized(this) { cache.entries.removeAll { it.value.has("miss") } } ; Log.add("TMDB details on") }
        return ""
    }

    /** Asks TMDB. A short key is the "API key"; the long one is the "read access token". Never logged. */
    private fun get(path: String, k: String = key): JSONObject {
        val sep = if (path.contains('?')) '&' else '?'
        val u = if (k.length <= 40) "$API$path${sep}api_key=$k" else "$API$path"
        val con = (URL(u).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000; readTimeout = 12_000
            if (k.length > 40) setRequestProperty("Authorization", "Bearer $k")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = con.responseCode
            if (code !in 200..299) error("TMDB answered $code")
            return JSONObject(con.inputStream.bufferedReader().readText())
        } finally { con.disconnect() }
    }

    private val ID = Regex("\\[tmdb-(\\d+)]", RegexOption.IGNORE_CASE)
    private val YEAR = Regex("^(.+?)\\s*\\((\\d{4})\\)\\s*$")
    private val SEASON = Regex("^(?:season|series|s)\\s*(\\d{1,3})\\b", RegexOption.IGNORE_CASE)

    /** Details for one folder: a series, a season of one (with its episodes), or a movie. {} when there are none. */
    fun meta(url: String): JSONObject {
        if (!on || !url.startsWith("http") || Sites.of(url) != null || Dflix.isFile(url)) return JSONObject()
        val dir = if (url.endsWith("/")) url else "$url/"
        synchronized(this) {
            cache[dir]?.let { c -> if (!c.has("miss") || System.currentTimeMillis() - c.optLong("miss") < MISS_AGAIN) return if (c.has("miss")) JSONObject() else c }
        }
        val found = runCatching { look(dir) }.getOrElse { Log.add("TMDB: ${Lib.clean(Lib.name(dir)).take(60)}: ${it.message}"); return JSONObject() }
        synchronized(this) {
            cache[dir] = found ?: JSONObject().put("miss", System.currentTimeMillis())
            while (cache.size > MAX) cache.remove(cache.keys.first())
            if (!dirty) { dirty = true; disk.execute { Thread.sleep(3000); save() } }
        }
        return found ?: JSONObject()
    }

    private fun save() {
        val s = synchronized(this) { dirty = false; JSONObject().apply { cache.forEach { (k, v) -> put(k, v) } }.toString() }
        runCatching { file?.replaceText(s) }
    }

    private fun look(dir: String): JSONObject? {
        val raw = Lib.name(dir)
        val low = dir.lowercase()
        SEASON.find(raw)?.let { m ->
            val show = meta(Lib.parent(dir)).takeIf { it.optString("kind") == "tv" } ?: return null
            val s = m.groupValues[1].toInt()
            val season = get("/tv/${show.getLong("id")}/season/$s")
            val eps = JSONObject()
            season.optJSONArray("episodes")?.let { a ->
                for (i in 0 until a.length()) {
                    val e = a.getJSONObject(i)
                    eps.put("S%02dE%02d".format(s, e.optInt("episode_number")), JSONObject().put("name", e.optString("name")).put("overview", e.optString("overview").take(600))
                        .put("still", e.optString("still_path").takeIf { it.isNotEmpty() && it != "null" }?.let { IMG + "w300" + it } ?: "")
                        .put("rating", e.optDouble("vote_average", 0.0)).put("minutes", e.optInt("runtime")))
                }
            }
            return JSONObject(show.toString()).put("season", s).put("episodes", eps)
                .put("overview", season.optString("overview").ifEmpty { show.optString("overview") })
                .put("poster", season.optString("poster_path").takeIf { it.isNotEmpty() && it != "null" }?.let { IMG + "w342" + it } ?: show.optString("poster"))
        }
        val kind = when {
            Regex("(^|/)(tv|tv-series|tv series|series|tv shows|drama|dramas)(/|-)").containsMatchIn(low) || low.contains("series") -> "tv"
            low.contains("movie") || low.contains("film") -> "movie"
            ID.containsMatchIn(raw) -> "tv"
            else -> return null
        }
        val id = ID.find(raw)?.groupValues?.get(1)?.toLong() ?: run {
            val m = YEAR.find(Lib.clean(raw)) ?: return null
            val q = URLEncoder.encode(m.groupValues[1], "UTF-8"); val y = m.groupValues[2]
            val r = get("/search/$kind?query=$q&" + (if (kind == "tv") "first_air_date_year=$y" else "year=$y"))
            r.optJSONArray("results")?.optJSONObject(0)?.optLong("id") ?: return null
        }
        val d = get("/$kind/$id")
        fun img(k: String, size: String) = d.optString(k).takeIf { it.isNotEmpty() && it != "null" }?.let { IMG + size + it } ?: ""
        val genres = d.optJSONArray("genres")?.let { a -> JSONArray((0 until a.length()).map { a.getJSONObject(it).optString("name") }) } ?: JSONArray()
        return JSONObject().put("kind", kind).put("id", id)
            .put("title", d.optString(if (kind == "tv") "name" else "title"))
            .put("year", d.optString(if (kind == "tv") "first_air_date" else "release_date").take(4))
            .put("overview", d.optString("overview").take(1200)).put("rating", Math.round(d.optDouble("vote_average", 0.0) * 10) / 10.0)
            .put("genres", genres).put("poster", img("poster_path", "w342")).put("backdrop", img("backdrop_path", "w780"))
            .put("minutes", d.optInt("runtime")).put("seasons", d.optInt("number_of_seasons"))
    }
}
