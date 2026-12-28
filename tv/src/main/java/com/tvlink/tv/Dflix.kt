package com.tvlink.tv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Calendar
import java.util.concurrent.Executors

/**
 * dflix.live, a film site some internet providers in Bangladesh run for their customers. It has no folder lists, so its
 * pages are read here: each page carries its films, episodes and subtitles as plain data. A page is only asked for when
 * someone opens it. The lists come out in the same form as a file server's folders (see [Lib.list]).
 */
object Dflix {
    const val ROOT = "https://dflix.live/"
    private const val HOST = "dflix.live"
    private const val KEEP_MS = 10 * 60_000L
    private const val PIC = "https://image.tmdb.org/t/p/" // the site keeps TMDB's own picture names
    private const val MAX_PAGE = 8_000_000

    /** A file whose title page was opened: how it is called, and where its subtitles are told. */
    class Known(val title: String, val page: String, val pic: String, val lists: List<String>) {
        fun json() = JSONObject().put("title", title).put("page", page).put("pic", pic).put("lists", JSONArray(lists))
    }
    private val known = LinkedHashMap<String, Known>() // every file of the pages opened lately
    private val kept = LinkedHashMap<String, Known>() // the ones that were played: these stay
    private val pages = object : LinkedHashMap<String, Pair<Long, JSONObject>>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Pair<Long, JSONObject>>?) = size > 24
    }
    private var file: File? = null
    private val disk = Executors.newSingleThreadExecutor()

    @Synchronized fun init(c: Context) {
        file = File(c.filesDir, "dflix.json")
        runCatching {
            val o = JSONObject(file!!.takeIf { it.exists() }?.readText() ?: return)
            o.keys().forEach { k -> o.getJSONObject(k).let { kept[k] = Known(it.getString("title"), it.getString("page"), it.optString("pic"), strings(it.optJSONArray("lists"))) } }
        }.onFailure { Log.add("dflix names could not be read: $it") }
    }

    /** A page of the site that can be shown as a list (not one of its video files). */
    fun owns(url: String) = Reach.host(url) == HOST && !isFile(url)
    fun isFile(url: String) = Reach.host(url) == HOST && Regex("https?://[^/]+/api/(stream|download)/\\d+.*").matches(url)

    @Synchronized fun known(url: String): Known? = kept[url] ?: known[url]
    /** A video of the site was played: its name and subtitles are remembered, also after the TV was off. */
    @Synchronized fun keep(url: String) {
        val k = known[url] ?: return
        kept.remove(url); kept[url] = k
        while (kept.size > 1500) kept.remove(kept.keys.first())
        val s = JSONObject().apply { kept.forEach { (u, v) -> put(u, v.json()) } }.toString(); val f = file ?: return
        disk.execute { runCatching { f.replaceText(s) } }
    }
    /** The name found for a pasted link. */
    @Synchronized fun name(url: String, title: String) { if (known(url) == null) { known[url] = Known(title, "", "", emptyList()); keep(url) } }
    /** Names and pictures of the videos played, for "Continue watching". */
    @Synchronized fun names() = JSONObject().apply { kept.forEach { (u, v) -> put(u, JSONObject().put("title", v.title).put("pic", v.pic)) } }

    // ---- pages ----

    /** One page: a list of films to choose from, or one film or series with its files. */
    fun page(url: String, fresh: Boolean): JSONObject {
        val at = Address.of(url)
        val u = at.url()
        if (!fresh) synchronized(this) { pages[u]?.takeIf { System.currentTimeMillis() - it.first < KEEP_MS }?.second }?.let { return it }
        val p = when {
            at.path.startsWith("title/") -> title(at)
            at.path == "search" -> search(at)
            else -> listing(at)
        }
        synchronized(this) { pages[u] = System.currentTimeMillis() to p }
        return p
    }

    /** A page's address in one fixed form, so the same page is always the same to us. */
    class Address(val path: String, val q: Map<String, String>) {
        fun url(change: Map<String, String> = emptyMap(), to: String = path): String {
            val m = LinkedHashMap(q); change.forEach { (k, v) -> if (v.isEmpty()) m.remove(k) else m[k] = v }
            return ROOT + to + m.entries.sortedBy { it.key }.joinToString("&") { "${it.key}=" + URLEncoder.encode(it.value, "UTF-8").replace("+", "%20") }.let { if (it.isEmpty()) "" else "?$it" }
        }
        companion object {
            private val KEYS = setOf("sort", "order", "language", "genre", "year", "category", "page", "q", "s")
            fun of(url: String): Address {
                val rest = url.substringBefore('#').substringAfter("://").substringAfter('/', "")
                val path = rest.substringBefore('?').trim('/')
                val q = rest.substringAfter('?', "").split('&').filter { '=' in it }
                    .associate { it.substringBefore('=') to runCatching { URLDecoder.decode(it.substringAfter('=').trimEnd('/'), "UTF-8") }.getOrDefault("") }
                    .filter { it.key in KEYS && it.value.isNotEmpty() }
                val id = Regex("(?:title|watch)/(\\d+)").matchEntire(path)?.groupValues?.get(1)
                return when {
                    id != null -> Address("title/$id", q.filterKeys { it == "s" })
                    path == "api/search" || path == "search" -> Address("search", q.filterKeys { it == "q" })
                    path in KINDS.map { it.second } -> Address(path, (q - "s" - "q").let { if ("sort" in it) it else it + NEW })
                    path.isEmpty() -> Address("movies", NEW)
                    else -> throw IllegalArgumentException("TV Link cannot show this page of dflix")
                }
            }
        }
    }

    private val NEW = mapOf("sort" to "added", "order" to "desc")
    private val KINDS = listOf("Movies" to "movies", "Series" to "tv", "Anime" to "anime")
    private val SORTS = listOf("Newly added" to ("added" to "desc"), "Top rated" to ("rating" to "desc"), "Newest year" to ("year" to "desc"), "Oldest year" to ("year" to "asc"), "A to Z" to ("title" to "asc"))
    private val LANGUAGES = listOf("bn" to "Bangla", "hi" to "Hindi", "en" to "English", "ta" to "Tamil", "te" to "Telugu", "ml" to "Malayalam", "kn" to "Kannada", "ur" to "Urdu", "ko" to "Korean", "ja" to "Japanese", "zh" to "Chinese",
        "cn" to "Cantonese", "tr" to "Turkish", "es" to "Spanish", "fr" to "French", "de" to "German", "it" to "Italian", "pt" to "Portuguese", "ru" to "Russian", "th" to "Thai", "id" to "Indonesian", "ar" to "Arabic")
    private val FILM = listOf("Action", "Adventure", "Animation", "Comedy", "Crime", "Documentary", "Drama", "Family", "Fantasy", "History", "Horror", "Music", "Mystery", "Romance", "Science Fiction", "Thriller", "War", "Western")
    private val SERIES = listOf("Action & Adventure", "Animation", "Comedy", "Crime", "Documentary", "Drama", "Family", "Kids", "Mystery", "Reality", "Romance", "Sci-Fi & Fantasy", "Talk", "War & Politics", "Western")

    /** What can be chosen above a list; each choice is the address of its page. */
    private fun filters(at: Address): JSONArray {
        fun one(name: String, pick: String, l: List<Pair<String, String>>) = JSONObject().put("name", name).put("pick", pick)
            .put("options", JSONArray(l.map { JSONObject().put("name", it.first).put("url", it.second) }))
        val first = mapOf("page" to "")
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val genres = if (at.path == "movies") FILM else SERIES
        return JSONArray()
            // Another kind keeps the order and language; its genres have other names.
            .put(one("Show", KINDS.first { it.second == at.path }.first, KINDS.map { (n, p) -> n to at.url(first + ("genre" to ""), p) }))
            .put(one("Sort", SORTS.firstOrNull { it.second.first == at.q["sort"] && it.second.second == (at.q["order"] ?: "asc") }?.first ?: "", SORTS.map { (n, s) -> n to at.url(first + ("sort" to s.first) + ("order" to s.second)) }))
            .put(one("Language", at.q["language"]?.let { l -> LANGUAGES.firstOrNull { it.first == l }?.second ?: l } ?: "", listOf("All languages" to at.url(first + ("language" to ""))) + LANGUAGES.map { (c, n) -> n to at.url(first + ("language" to c)) }))
            .put(one("Genre", at.q["genre"] ?: "", listOf("All genres" to at.url(first + ("genre" to ""))) + genres.map { it to at.url(first + ("genre" to it)) }))
            .put(one("Year", at.q["year"] ?: "", listOf("All years" to at.url(first + ("year" to ""))) + (year downTo 1950).map { "$it" to at.url(first + ("year" to "$it")) }))
    }

    private fun result(at: Address, title: String, parent: String, items: List<JSONObject>) = JSONObject().put("url", at.url()).put("title", title).put("parent", parent).put("site", HOST)
        .put("search", ROOT + "search?q=").put("sorted", true).put("items", JSONArray(items))

    private fun listing(at: Address): JSONObject {
        val text = data(Lib.fetch(at.url(), MAX_PAGE))
        val a = after(text, "\"initial\":") as? JSONArray ?: error("dflix has changed, and TV Link cannot read it now")
        val more = after(text, "\"hasMoreInitial\":") == true
        val page = at.q["page"]?.toIntOrNull() ?: 1
        return result(at, "dflix", "", a.objects().map(::film)).put("grid", true).put("filters", filters(at))
            .put("more", if (more) at.url(mapOf("page" to "${page + 1}")) else "")
    }

    private fun search(at: Address): JSONObject {
        val q = at.q["q"].orEmpty().trim()
        val a = if (q.isEmpty()) JSONArray() else JSONObject(Lib.fetch(ROOT + "api/search?limit=40&q=" + URLEncoder.encode(q, "UTF-8").replace("+", "%20"), 2_000_000)).optJSONArray("results") ?: JSONArray()
        return result(at, if (q.isEmpty()) "Search dflix" else "“$q” on dflix", ROOT, a.objects().map(::film)).put("grid", true)
    }

    /** One film or series of a list, as a folder with its details. */
    private fun film(o: JSONObject): JSONObject {
        val d = details(o)
        return JSONObject().put("name", named(o)).put("url", ROOT + "title/" + o.getLong("id")).put("dir", true).put("date", o.text("addedAt").take(10)).put("size", 0L).put("meta", d)
    }

    private fun named(o: JSONObject) = o.text("title") + (o.optInt("year").takeIf { it > 0 }?.let { " ($it)" } ?: "")

    /** The same facts TMDB gives for other folders (see [Tmdb]). */
    private fun details(o: JSONObject, story: Int = 300): JSONObject {
        val g = runCatching { JSONArray(o.text("genres")) }.getOrDefault(JSONArray())
        return JSONObject().put("kind", o.text("kind")).put("id", o.optLong("id")).put("title", o.text("title")).put("year", o.optInt("year").takeIf { it > 0 }?.toString() ?: "")
            .put("overview", o.text("overview").let { if (it.startsWith("$")) "" else it.take(story) }).put("rating", Math.round(o.optDouble("rating", 0.0).let { if (it.isNaN()) 0.0 else it } * 10) / 10.0).put("genres", g)
            .put("poster", pic(o.text("posterPath"), "w342")).put("backdrop", pic(o.text("backdropPath"), "w780")).put("minutes", o.optInt("runtime")).put("quality", o.text("quality"))
    }

    private fun pic(path: String, size: String) = if (path.startsWith("/")) PIC + size + path else ""

    private fun title(at: Address): JSONObject {
        val id = at.path.substringAfter('/')
        val season = at.q["s"]?.toIntOrNull()
        val whole = Address(at.path, emptyMap()).url()
        val o = film(id, data(Lib.fetch(whole, MAX_PAGE)))
        val name = named(o); val tv = o.text("kind") == "tv"
        val files = (o.optJSONArray("files") ?: JSONArray()).objects().filter { it.optLong("id") > 0 }
            .sortedWith(compareBy({ it.optInt("season", 0) }, { it.optInt("episode", 0) }, { it.text("path") }))
        val about = details(o, 1200).put("overview", o.text("overview").let { if (it.startsWith("$")) "" else it }.take(1200))
        val seasons = files.map { it.optInt("season", -1) }.distinct()
        val split = tv && seasons.size > 1
        val eps = JSONObject()
        val items = ArrayList<JSONObject>(); val each = HashMap<Int, ArrayList<String>>(); val all = ArrayList<String>()
        for (f in files) {
            val s = f.optInt("season", -1); val e = f.optInt("episode", -1)
            val ext = f.text("container").lowercase().ifEmpty { f.text("path").substringAfterLast('.', "mp4").lowercase() }.filter { it.isLetterOrDigit() }.take(5)
            val u = ROOT + "api/stream/" + f.getLong("id") + "." + ext
            val raw = f.text("path").substringAfterLast('/')
            val key = if (tv && s >= 0 && e >= 0) "S%02dE%02d".format(s, e) else ""
            val ep = f.text("episodeTitle")
            // Files are named the way folders name them, so the lists show them the same.
            val n = if (key.isEmpty()) raw.ifEmpty { "$name.$ext" } else "$name - $key" + (if (ep.isEmpty()) "" else " - ${ep.replace('/', '-')}") + ".$ext"
            val still = pic(f.text("stillPath"), "w300")
            if (key.isNotEmpty()) eps.put(key, JSONObject().put("name", ep).put("overview", f.text("episodeOverview").let { if (it.startsWith("$")) "" else it.take(600) }).put("still", still))
            val title = if (key.isEmpty()) name else "$name · $key" + if (ep.isEmpty()) "" else " · $ep"
            val pageUrl = ROOT + "watch/$id?e=" + f.getLong("id")
            synchronized(this) {
                known.remove(u); known[u] = Known(title, pageUrl, still.ifEmpty { about.optString("backdrop").ifEmpty { about.optString("poster") } }, listOf(whole) + if (split) listOf(whole + "?s=$s") else emptyList())
                while (known.size > 5000) known.remove(known.keys.first())
            }
            all.add(u); each.getOrPut(s) { ArrayList() }.add(u)
            if (split && season != null && s != season) continue
            items.add(JSONObject().put("name", n).put("url", u).put("dir", false).put("ext", ext).put("date", f.text("addedAt").take(10)).put("size", f.optLong("size"))
                .put("title", title).put("page", pageUrl).put("note", f.text("quality")))
        }
        about.put("seasons", if (tv) seasons.count { it > 0 } else 0)
        if (split && season == null) {
            val dirs = seasons.map { s -> JSONObject().put("name", if (s < 0) "Other videos" else if (s == 0) "Specials" else "Season $s").put("url", whole + "?s=$s").put("dir", true).put("date", "").put("size", 0L).put("files", JSONArray(each[s]!!)) }
            return result(at, name, ROOT, dirs).put("about", about).put("files", JSONArray(all))
        }
        about.put("episodes", eps)
        if (split) about.put("season", season)
        return result(at, if (split) "$name · Season $season" else name, if (split) whole else ROOT, items).put("about", about).put("files", JSONArray(if (split) each[season].orEmpty() else all))
    }

    /** The film's own part of its page: the one that lists its files. */
    private fun film(id: String, text: String): JSONObject {
        var i = 0
        while (true) {
            i = text.indexOf("\"title\":{\"id\":$id,", i); if (i < 0) break
            val o = runCatching { JSONTokener(text.substring(i + 8)).nextValue() as? JSONObject }.getOrNull()
            if (o != null && o.has("files")) return o
            i += 8
        }
        error("dflix has changed, and TV Link cannot read it now")
    }

    /** Subtitles the site has for a video: name, address, language. English first, then Bangla. */
    fun subs(page: String): List<Triple<String, String, String>> {
        val a = after(data(Lib.fetch(page, MAX_PAGE)), "\"subtitles\":") as? JSONArray ?: return emptyList()
        return a.objects().filter { it.text("src").startsWith("/api/subtitles/") }
            .map { Triple(it.text("label").ifEmpty { it.text("lang") }.ifEmpty { "Subtitles" }.take(80), ROOT + it.text("src").drop(1), it.text("lang")) }
            .sortedBy { when (it.third.take(2)) { "en" -> 0; "bn" -> 1; "un" -> 2; else -> 3 } }.take(6)
    }

    /** The name of a video whose page was never opened (a pasted link): the site tells it when the file is downloaded. */
    fun fileName(url: String): String {
        val id = Regex("/api/(?:stream|download)/(\\d+)").find(url)?.groupValues?.get(1) ?: return ""
        val h = Reach.header(ROOT + "api/download/$id", "content-disposition") ?: return ""
        val n = h.substringAfter("filename*=UTF-8''", "").substringBefore(';').let { runCatching { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }.getOrDefault("") }.ifEmpty { h.substringAfter("filename=\"", "").substringBefore('"') }
        return tidy(n)
    }

    /** "Film (2011) [imdb-tt1] [WEBDL-1080p] -X.mkv" is "Film (2011)". */
    fun tidy(n: String) = n.substringBeforeLast('.').replace(Regex("\\s*\\[[^\\]]*]"), "").replace(Regex("\\s+-\\S*$"), "").trim()

    // ---- reading ----

    /** All the data a page carries for its own scripts, as one text. Plain scanning: big patterns crash this TV. */
    fun data(html: String): String {
        val mark = "self.__next_f.push([1,\""
        val out = StringBuilder(html.length / 3); var i = 0
        while (true) {
            i = html.indexOf(mark, i); if (i < 0) break
            i += mark.length
            while (i < html.length && html[i] != '"') {
                val c = html[i]
                if (c == '\\' && i + 1 < html.length) {
                    i++
                    when (val e = html[i]) {
                        'n' -> out.append('\n'); 't' -> out.append('\t'); 'r' -> out.append('\r'); 'b' -> out.append('\b'); 'f' -> out.append('\u000C')
                        'u' -> { out.append((html.substring(i + 1, minOf(i + 5, html.length)).toIntOrNull(16) ?: 63).toChar()); i += 4 }
                        else -> out.append(e)
                    }
                } else out.append(c)
                i++
            }
        }
        return out.toString()
    }

    /** The value that follows [mark] in a page's data. */
    fun after(text: String, mark: String): Any? {
        val i = text.indexOf(mark); if (i < 0) return null
        return runCatching { JSONTokener(text.substring(i + mark.length)).nextValue() }.getOrNull()
    }

    private fun JSONObject.text(k: String) = if (isNull(k)) "" else optString(k).let { if (it == "\$undefined") "" else it }
    private fun JSONArray.objects() = (0 until length()).mapNotNull { optJSONObject(it) }
    private fun strings(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) }
}
