package com.tvlink.tv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * The TV's own media library: file servers (like the ISP's), live TV lists, favourites and what was watched.
 * It is kept on the TV, so every phone and computer sees the same, and it stays when a phone changes.
 */
object Lib {
    private const val MAX_WATCHED = 20_000
    private const val MAX_FILE = 25_000_000
    val VIDEO = setOf("mp4", "mkv", "webm", "avi", "mov", "m4v", "ts", "m3u8", "flv", "3gp", "mpd", "wmv", "mpg", "mpeg", "vob", "m2ts")
    private val SUB = setOf("srt", "ass", "ssa", "vtt", "sub")

    private class Place(val name: String, val url: String)
    private val servers = ArrayList<Place>()
    private val lists = ArrayList<Place>()
    private val mine = ArrayList<JSONObject>() // channels added one by one: name, url
    private val favs = LinkedHashMap<String, JSONObject>() // url -> url, title, kind (dir, video, channel), logo, group
    private val watched = LinkedHashSet<String>()
    private val folders = HashMap<String, IntArray>() // folder -> videos in it, how many watched
    private val recent = ArrayList<Place>() // folders opened lately
    private val recentCh = ArrayList<JSONObject>() // channels played lately
    private val counts = HashMap<String, Int>() // channels in each list
    private val checked = HashMap<String, Long>() // when each list's channels were last tried
    private val builtinAdded = HashSet<String>() // lists that come with the app and were added once (a removed one stays removed)
    private var builtinVer = 0 // the content version (see Content) whose lists were last stored
    private var app: Context? = null
    private var file: File? = null
    private var chDir: File? = null
    private val disk = Executors.newSingleThreadExecutor()
    private val cache = object : LinkedHashMap<String, Pair<Long, List<JSONObject>>>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Pair<Long, List<JSONObject>>>?) = size > 40
    }

    @Synchronized fun init(c: Context) {
        app = c.applicationContext
        file = File(c.filesDir, "library.json"); chDir = File(c.filesDir, "channels").apply { mkdirs() }
        runCatching {
            val f = file!!
            if (!f.exists()) {
                // The ISP's file server the owner uses; more can be added from the phone.
                Sites.all.forEach { servers.add(Place(it.name, it.root)); builtinAdded.add(it.root) }; servers.add(Place("ISP files", "https://fs.plus.net.bd/")); save(); return@runCatching
            }
            val o = JSONObject(f.readText())
            fun places(k: String, to: MutableList<Place>) = o.optJSONArray(k)?.objects()?.forEach { to.add(Place(it.getString("name"), it.getString("url"))) }
            places("servers", servers); places("lists", lists); places("recent", recent)
            o.optJSONArray("mine")?.objects()?.forEach { mine.add(it) }
            o.optJSONArray("recentCh")?.objects()?.forEach { recentCh.add(it) }
            o.optJSONArray("favs")?.objects()?.forEach { favs[it.getString("url")] = it }
            o.optJSONArray("watched")?.let { a -> for (i in 0 until a.length()) watched.add(a.getString(i)) }
            o.optJSONObject("counts")?.let { c2 -> c2.keys().forEach { k -> counts[k] = c2.getInt(k) } }
            o.optJSONObject("checked")?.let { c2 -> c2.keys().forEach { k -> checked[k] = c2.getLong(k) } }
            o.optJSONArray("builtinAdded")?.let { a -> for (i in 0 until a.length()) builtinAdded.add(a.getString(i)) }
            builtinVer = o.optInt("builtinVer")
            o.optJSONObject("folders")?.let { f2 -> f2.keys().forEach { k -> f2.getJSONArray(k).let { folders[k] = intArrayOf(it.getInt(0), it.getInt(1)) } } }
            // A site that came with a newer version is added once, and it stays away when it was removed.
            Sites.all.forEachIndexed { k, site ->
                if (builtinAdded.add(site.root)) { servers.removeAll { it.url == site.root }; servers.add(minOf(k, servers.size), Place(site.name, site.root)); save() }
            }
        }.onFailure { Log.add("library could not be read: $it") }
        builtins()
    }

    /** Channel lists that come with the app or a content update: no computer or server is needed to get them. */
    @Synchronized private fun builtins() {
        val c = app ?: return
        val ver = Content.version(c)
        if (builtinVer >= ver) return
        runCatching {
            for (n in Content.lists(c)) {
                val url = "builtin:$n"
                if (url in builtinAdded && lists.none { it.url == url }) continue // removed by the user: stays removed
                store(n, url, builtinText(url) ?: continue)
                builtinAdded.add(url)
            }
            builtinVer = ver; save()
        }.onFailure { Log.add("built-in channel lists not added: $it") }
    }

    /** A content update arrived: take its channel lists. */
    fun contentChanged() = disk.execute { builtins() }

    private fun builtinText(url: String) = Content.text(app!!, "lists/" + url.removePrefix("builtin:") + ".m3u")

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
    private fun Place.json() = JSONObject().put("name", name).put("url", url)

    private fun save() {
        val o = JSONObject().put("servers", JSONArray(servers.map { it.json() })).put("lists", JSONArray(lists.map { it.json() }))
            .put("recent", JSONArray(recent.map { it.json() })).put("mine", JSONArray(mine)).put("recentCh", JSONArray(recentCh))
            .put("favs", JSONArray(favs.values.toList())).put("watched", JSONArray(watched.toList()))
            .put("counts", JSONObject(counts as Map<*, *>)).put("checked", JSONObject(checked as Map<*, *>))
            .put("builtinAdded", JSONArray(builtinAdded.toList())).put("builtinVer", builtinVer)
            .put("folders", JSONObject().apply { folders.forEach { (k, v) -> put(k, JSONArray().put(v[0]).put(v[1])) } })
        val s = o.toString(); val f = file ?: return
        disk.execute { runCatching { f.replaceText(s) }.onFailure { Log.add("library not saved: $it") } }
    }

    /** What the phone shows first: servers, live TV lists, favourites, recent folders and channels. */
    @Synchronized fun home(): JSONObject = JSONObject()
        .put("servers", JSONArray(servers.map { it.json() }))
        .put("lists", JSONArray(lists.map { p -> p.json().put("count", counts[p.url] ?: 0) }))
        .put("mine", mine.size)
        .put("favs", JSONArray(favs.values.map { JSONObject(it.toString()).put("stats", folders[it.getString("url")]?.let { s -> JSONArray().put(s[0]).put(s[1]) }) }))
        .put("recent", JSONArray(recent.map { p -> p.json().put("stats", folders[p.url]?.let { s -> JSONArray().put(s[0]).put(s[1]) }) }))
        .put("recentCh", JSONArray(recentCh)).put("names", Sites.names())

    // ---- changes from the phone ----

    fun change(o: JSONObject): String {
        val url = o.optString("url").trim()
        // These fetch or try channels first, without holding the library.
        if (o.getString("op") == "list+") return if (o.has("text")) addText(o.optString("name").trim(), o.getString("text")) else addList(o.optString("name").trim(), url)
        if (o.getString("op") == "check") return check(url)
        synchronized(this) { return changeNow(o, url) }
    }

    private fun changeNow(o: JSONObject, url: String): String {
        when (o.getString("op")) {
            "server+" -> {
                val u = web(url) ?: return "That is not a web address"
                val dir = if (u.endsWith("/")) u else "$u/"
                if (servers.none { it.url == dir }) servers.add(Place(o.optString("name").trim().ifEmpty { URI(dir).host ?: dir }.take(60), dir))
            }
            "server-" -> servers.removeAll { it.url == url }
            "list-" -> { lists.removeAll { it.url == url }; counts.remove(url); checked.remove(url); channelFile(url).delete() }
            "ch+" -> {
                val u = web(url) ?: return "That is not a web address"
                if (mine.none { it.optString("url") == u }) mine.add(JSONObject().put("name", o.optString("name").trim().ifEmpty { "Channel ${mine.size + 1}" }.take(100)).put("url", u))
            }
            "ch-" -> { mine.removeAll { it.optString("url") == url }; recentCh.removeAll { it.optString("url") == url } }
            "fav+" -> favs[url] = JSONObject().put("url", url).put("title", o.optString("title").take(200)).put("kind", o.optString("kind"))
                .put("logo", o.optString("logo").take(500)).put("group", o.optString("group").take(100)).put("web", o.optBoolean("web"))
            "fav-" -> favs.remove(url)
            "seen" -> {
                val a = o.optJSONArray("urls") ?: JSONArray().put(url)
                for (i in 0 until minOf(a.length(), 5000)) seen(a.getString(i), o.optBoolean("v", true))
            }
            "recent-" -> recent.clear()
            else -> return "Unknown change"
        }
        save(); return ""
    }

    private fun web(u: String) = u.takeIf { it.length < 2000 && runCatching { URI(it).scheme?.lowercase() in setOf("http", "https") && URI(it).host != null }.getOrDefault(false) }

    /** Marks a video watched or not. Not watched also forgets where it was stopped. */
    @Synchronized fun seen(url: String, v: Boolean) {
        val was = url in watched
        if (v) { watched.remove(url); watched.add(url); while (watched.size > MAX_WATCHED) watched.remove(watched.first()) } else watched.remove(url)
        if (!v) { Positions.put(url, 0, 0); ControlServer.broadcast(JSONObject().put("t", "position").put("key", url).put("v", JSONArray().put(0).put(0).put(System.currentTimeMillis()))) }
        if (was != v) for (f in Sites.known(url)?.lists ?: listOf(parent(url))) folders[f]?.let { it[1] = (it[1] + if (v) 1 else -1).coerceIn(0, it[0]) }
    }

    /** From the player: a video watched to its end is marked watched. (Later, so no lock is held while waiting for another.) */
    fun played(key: String, pos: Long, len: Long) {
        if (len <= 0 || !key.startsWith("http") || pos < len - maxOf(15_000, len / 33)) return
        disk.execute { synchronized(this) { if (key !in watched) { seen(key, true); save() } } }
    }

    fun parent(url: String) = url.trimEnd('/').substringBeforeLast('/') + "/"

    /** A video on the web to put in the queue. One of dflix gets its proper name, and its subtitles when it starts. */
    fun item(url: String, title: String, page: String, ms: Long, from: String): Item {
        Clip.of(url)?.let { r ->
            return Item(Queue.newId(), r.key, title.ifEmpty { Clip.siteName(r.key) }.take(300), 0, if (r.at > 0) url else r.url, "", "", from)
        }
        val k = Sites.known(url); val site = Dflix.isFile(url)
        val name = k?.title ?: title.ifEmpty { name(url).ifEmpty { url.take(100) } }
        if (k != null) Sites.keep(url)
        return Item(Queue.newId(), url, name.take(300), ms, url, "", "", from).apply {
            if (site) this.page = k?.page?.ifEmpty { null } ?: page.takeIf { it.startsWith(Dflix.ROOT + "watch/") && it.length < 200 } ?: "?"
        }
    }

    // ---- folders on a file server ----

    /**
     * The folders and videos in one folder of a file server: the plain lists that h5ai, Apache and nginx show.
     * Each video says whether it was watched, and which subtitle files next to it belong to it.
     */
    fun list(url: String, fresh: Boolean): JSONObject {
        Sites.of(url)?.let { return site(it, url, fresh) }
        val dir = web(url)?.let { if (it.endsWith("/")) it else "$it/" } ?: return JSONObject().put("error", "That is not a web address")
        val now = System.currentTimeMillis()
        val got = synchronized(this) { cache[dir]?.takeIf { !fresh && now - it.first < 10 * 60_000 }?.second }
        val entries = got ?: runCatching { parse(dir, fetch(dir, 4_000_000)) }.getOrElse {
            Log.add("$dir: $it")
            val off = it is java.net.SocketTimeoutException || it is java.net.ConnectException || it is java.net.UnknownHostException || it is java.net.NoRouteToHostException
            return JSONObject().put("error", if (off) "The server did not answer. It may be off just now, or work only on its own network." else "The server did not answer: ${it.message ?: it}")
        }
        synchronized(this) {
            if (got == null) cache[dir] = now to entries
            val videos = entries.filter { !it.optBoolean("dir") && it.optString("ext") in VIDEO }
            folders[dir] = intArrayOf(videos.size, videos.count { it.getString("url") in watched })
            servers.firstOrNull { dir.startsWith(it.url) && dir != it.url }?.let {
                recent.removeAll { r -> r.url == dir }; recent.add(0, Place(title(dir), dir)); while (recent.size > 12) recent.removeAt(recent.size - 1)
            }
            save()
            val subs = entries.filter { it.optString("ext") in SUB }
            val out = JSONArray()
            for (e in entries) {
                val u = e.getString("url"); val x = JSONObject(e.toString())
                if (e.optBoolean("dir")) { folders[u]?.let { x.put("stats", JSONArray().put(it[0]).put(it[1])) } }
                else if (e.optString("ext") in VIDEO) {
                    val base = e.getString("name").substringBeforeLast('.').lowercase()
                    x.put("watched", u in watched).put("subs", JSONArray(subs.filter { it.getString("name").lowercase().startsWith(base) }.map { s -> JSONObject().put("url", s.getString("url")).put("name", s.getString("name")).put("ext", s.optString("ext")) }))
                } else continue
                x.put("fav", u in favs)
                out.put(x)
            }
            val server = servers.firstOrNull { dir.startsWith(it.url) }
            return JSONObject().put("url", dir).put("title", if (server?.url == dir) server.name else title(dir)).put("fav", dir in favs)
                .put("parent", if (server == null || server.url == dir) "" else parent(dir)).put("items", out)
        }
    }

    private val EXT = Regex("\\.[A-Za-z0-9]{2,4}$")
    private val EP = Regex("^(.*?)[ ._-]+(S\\d{1,2}E\\d{1,4}(?:-?E\\d{1,4})?)[ ._-]*(.*)$", RegexOption.IGNORE_CASE)
    private fun plainName(f: String) = f.replace(EXT, "").let { if (!it.contains(' ')) it.replace('.', ' ').replace('_', ' ') else it }
    /** "The Orville (2017) - S01E01 - Old Wounds.mp4" in its folder shows as "S01E01 · Old Wounds". */
    fun episodeName(f: String): String {
        val n = plainName(f); val m = EP.find(n) ?: return n
        val rest = m.groupValues[3].trim(' ', '-', '.')
        return m.groupValues[2].uppercase() + if (rest.isEmpty()) "" else " · $rest"
    }
    /** A whole name, for lists outside the folder: "The Orville (2017) · S01E01 · Old Wounds". */
    fun fileTitle(url: String): String {
        Sites.known(url)?.let { return it.title }
        val n = plainName(name(url)); val m = EP.find(n) ?: return n
        return listOf(m.groupValues[1].trim(' ', '-'), m.groupValues[2].uppercase(), m.groupValues[3].trim(' ', '-')).filter { it.isNotEmpty() }.joinToString(" · ")
    }
    /** "s1e2" in a file's name as "S01E02", the way details are kept; empty when it is no episode. */
    fun episodeKey(f: String): String = EP.find(plainName(f))?.let { m -> Regex("(\\d+)\\D+(\\d+)").find(m.groupValues[2]) }?.let { "S%02dE%02d".format(it.groupValues[1].toInt(), it.groupValues[2].toInt()) } ?: ""

    /** "Episode 2" before "Episode 10". */
    fun natural(a: String, b: String): Int {
        var i = 0; var j = 0
        while (i < a.length && j < b.length) {
            if (a[i].isDigit() && b[j].isDigit()) {
                var x = i; while (x < a.length && a[x].isDigit()) x++
                var y = j; while (y < b.length && b[y].isDigit()) y++
                val p = a.substring(i, x).trimStart('0'); val q = b.substring(j, y).trimStart('0')
                val c = if (p.length != q.length) p.length - q.length else p.compareTo(q)
                if (c != 0) return c
                i = x; j = y
            } else {
                val c = a[i].lowercaseChar().compareTo(b[j].lowercaseChar()); if (c != 0) return c
                i++; j++
            }
        }
        return (a.length - i) - (b.length - j)
    }

    /** A page of a film site, with what was watched and the favourites added. */
    private fun site(from: Site, url: String, fresh: Boolean): JSONObject {
        val page = runCatching { from.page(url, fresh) }.getOrElse { return JSONObject().put("error", if (it is java.io.IOException) "${from.name} did not answer. It may be off just now, or work only on its own internet provider's network." else it.message ?: "$it") }
        synchronized(this) {
            val here = page.getString("url"); val d = JSONObject(page.toString()); val items = d.getJSONArray("items")
            fun count(at: String, files: JSONArray) { folders[at] = intArrayOf(files.length(), (0 until files.length()).count { files.getString(it) in watched }) }
            (d.remove("files") as? JSONArray)?.let { f ->
                count(here, f)
                recent.removeAll { it.url == here }; recent.add(0, Place(d.getString("title"), here)); while (recent.size > 12) recent.removeAt(recent.size - 1)
            }
            for (x in items.objects()) {
                val u = x.getString("url")
                if (x.optBoolean("dir")) { (x.remove("files") as? JSONArray)?.let { count(u, it) }; folders[u]?.takeIf { it[0] > 1 || it[1] > 0 }?.let { x.put("stats", JSONArray().put(it[0]).put(it[1])) } } // "1 video" says nothing of a film
                else x.put("watched", u in watched)
                x.put("fav", u in favs)
            }
            save()
            return d.put("fav", here in favs)
        }
    }

    fun name(u: String) = runCatching { URLDecoder.decode(u.trimEnd('/').substringAfterLast('/').replace("+", "%2B"), "UTF-8") }.getOrDefault(u.trimEnd('/').substringAfterLast('/'))
    /** A season's folder says its series too: "The Orville (2017) · Season 01". */
    private fun title(dir: String): String {
        val n = clean(name(dir))
        return if (Regex("^(season|series|s)\\s*\\d+|^specials", RegexOption.IGNORE_CASE).containsMatchIn(n)) "${clean(name(parent(dir)))} · $n" else n
    }

    /** "The Orville (2017) [tmdb-71738]" shows as "The Orville (2017)". */
    fun clean(s: String) = s.replace(Regex("\\s*\\[(tmdb|imdb|tvdb)[^]]*]", RegexOption.IGNORE_CASE), "").trim().ifEmpty { s }

    private val DATE = Regex("(\\d{4}-\\d{2}-\\d{2}[ T]\\d{2}:\\d{2})|(\\d{2}-[A-Za-z]{3}-\\d{4} \\d{2}:\\d{2})")
    private val SIZE = Regex("(?<![\\w.])(\\d+(?:\\.\\d+)?)\\s*([KMGT]i?B?|B)(?![\\w])", RegexOption.IGNORE_CASE)

    /**
     * Finds the links in a folder page by plain scanning, not one big pattern: a large folder (1300 series in one
     * line of 380 KB) crashed this TV's pattern matcher. The text after each link gives its date and size.
     */
    private fun parse(dir: String, html: String): List<JSONObject> {
        val base = URI(dir)
        val seen = HashSet<String>(); val out = ArrayList<JSONObject>()
        var i = 0
        while (i < html.length) {
            val a = html.indexOf("<a", i, ignoreCase = true); if (a < 0) break
            i = a + 2
            if (i >= html.length || !html[i].isWhitespace()) continue
            val close = html.indexOf('>', i); if (close < 0) break
            val href = attr(html, i, close, "href") ?: continue
            val endA = html.indexOf("</a>", close, ignoreCase = true).let { if (it < 0) close + 1 else it + 4 }
            i = endA
            if (href.startsWith("?") || href.startsWith("#") || href.startsWith("javascript", true)) continue
            val u = runCatching { base.resolve(href.replace("&amp;", "&").replace(" ", "%20").replace("[", "%5B").replace("]", "%5D")) }.getOrNull() ?: continue
            if (u.host != base.host || u.rawQuery != null) continue
            val path = u.rawPath ?: continue
            if (!path.startsWith(base.rawPath) || path == base.rawPath) continue
            val rest = path.removePrefix(base.rawPath).trimEnd('/')
            if (rest.isEmpty() || rest.contains('/') || rest.startsWith("_h5ai")) continue
            val full = u.toString()
            if (!seen.add(full)) continue
            val isDir = path.endsWith("/")
            val n = name(full)
            val next = html.indexOf("<a", endA, ignoreCase = true).let { if (it < 0) html.length else it }
            val after = plain(html, endA, minOf(next, endA + 300))
            val date = DATE.find(after)?.value.orEmpty()
            val size = if (isDir) 0L else SIZE.findAll(after.replace(date, " ")).lastOrNull()?.let { s -> bytes(s.groupValues[1], s.groupValues[2]) } ?: 0L
            out.add(JSONObject().put("name", if (isDir) clean(n) else n).put("url", full).put("dir", isDir).put("date", date).put("size", size)
                .apply { if (!isDir) put("ext", n.substringAfterLast('.', "").lowercase()) })
        }
        return out
    }

    /** The value of attribute [name] inside a tag that runs from [from] to [to]. */
    private fun attr(h: String, from: Int, to: Int, name: String): String? {
        var k = from
        while (true) {
            k = h.indexOf(name, k, ignoreCase = true); if (k < 0 || k >= to) return null
            var j = k + name.length
            if (k > 0 && !h[k - 1].isWhitespace()) { k = j; continue }
            while (j < to && h[j].isWhitespace()) j++
            if (j >= to || h[j] != '=') { k = j; continue }
            j++; while (j < to && h[j].isWhitespace()) j++
            if (j >= to) return null
            val q = h[j]
            return if (q == '"' || q == '\'') h.indexOf(q, j + 1).takeIf { it in (j + 1)..to }?.let { h.substring(j + 1, it) }
            else { var e = j; while (e < to && !h[e].isWhitespace()) e++; h.substring(j, e) }
        }
    }

    /** Text without tags, from [from] to [to]. */
    private fun plain(h: String, from: Int, to: Int): String {
        val b = StringBuilder(); var inTag = false
        for (k in from until to.coerceAtMost(h.length)) { val ch = h[k]; if (ch == '<') { inTag = true; b.append(' ') } else if (ch == '>') inTag = false else if (!inTag) b.append(ch) }
        return b.toString()
    }

    private fun bytes(n: String, unit: String): Long {
        val v = n.toDoubleOrNull() ?: return 0
        val m = when (unit.uppercase().first()) { 'K' -> 1e3; 'M' -> 1e6; 'G' -> 1e9; 'T' -> 1e12; else -> 1.0 }
        return (v * m).toLong()
    }

    /** Text from the web, following redirects (also from http to https), at most [max] letters. */
    fun fetch(url: String, max: Int): String {
        val r = Reach.open(url)
        // Read straight into text, without extra copies: this TV has little memory.
        r.body.use { b ->
            if (r.code !in 200..299) error("HTTP ${r.code}")
            val i = b.reader(Charsets.UTF_8); val sb = StringBuilder(); val buf = CharArray(16384)
            while (true) { val n = i.read(buf); if (n < 0) break; sb.append(buf, 0, n); if (sb.length > max) error("too big") }
            return sb.toString()
        }
    }

    // ---- live TV ----

    private fun channelFile(url: String) = File(chDir, MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).take(10).joinToString("") { "%02x".format(it) } + ".json")

    /** A playlist (.m3u) of channels. A link to one stream (an .m3u8 of a channel itself) becomes one of "my channels". */
    private fun addList(name: String, url: String): String {
        val u = web(url) ?: return "That is not a web address"
        val text = runCatching { fetch(u, MAX_FILE) }.getOrElse { return "Could not get the list: ${it.message ?: it}" }
        if (text.contains("#EXT-X-TARGETDURATION") || text.contains("#EXT-X-STREAM-INF") || text.contains("#EXT-X-MEDIA-SEQUENCE")) synchronized(this) {
            if (mine.none { it.optString("url") == u }) mine.add(JSONObject().put("name", name.ifEmpty { "Channel ${mine.size + 1}" }.take(100)).put("url", u))
            save(); return ""
        }
        return store(name.ifEmpty { URI(u).host ?: "Channels" }, u, text)
    }

    /** A list sent from the phone as text (a file on the phone): kept by its name, so sending it again replaces it. */
    private fun addText(name: String, text: String): String {
        val n = name.ifEmpty { "My list" }.take(60)
        return store(n, "file:$n", text)
    }

    private fun store(name: String, url: String, text: String): String {
        val ch = m3u(text, if (url.startsWith("http")) url else "http://localhost/")
        if (ch.isEmpty()) return "No channels found in that list"
        synchronized(this) {
            channelFile(url).replaceText(JSONArray(ch).toString())
            counts[url] = ch.size; checked.remove(url)
            if (lists.none { it.url == url }) lists.add(Place(name.take(60), url))
            save()
        }
        Log.add("live TV list $name: ${ch.size} channels")
        tryLater(url)
        return ""
    }

    // ---- which channels work ----

    private val trying = HashSet<String>()

    /** Tries the list's channels in the background, unless that was done in the last hours. */
    private fun tryLater(url: String, hours: Int = 0) {
        synchronized(this) {
            if (url in trying || System.currentTimeMillis() - (checked[url] ?: 0) < hours * 3_600_000L) return
            trying.add(url)
        }
        Thread { runCatching { check(url) }; synchronized(this) { trying.remove(url) } }.start()
    }

    /** Tries every channel of a list (a few at a time) and marks the ones that do not answer now. Web pages are not tried. */
    fun check(url: String): String {
        val f = channelFile(url)
        val all = synchronized(this) { f.takeIf { it.exists() }?.let { runCatching { JSONArray(it.readText()).objects() }.getOrNull() } } ?: return "That list is not on the TV"
        val pool = Executors.newFixedThreadPool(8)
        val res = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
        try {
            pool.invokeAll(all.filter { !isWeb(it) }.map { o -> java.util.concurrent.Callable { res[o.getString("url")] = works(o.getString("url")) } }, 45, java.util.concurrent.TimeUnit.SECONDS)
        } finally { pool.shutdownNow() }
        synchronized(this) {
            for (o in all) if (!isWeb(o)) o.put("dead", res[o.getString("url")] == false) // not answered in time: left as it was
            f.replaceText(JSONArray(all).toString())
            checked[url] = System.currentTimeMillis(); save()
        }
        Log.add("live TV list checked: ${res.values.count { it }} of ${res.size} channels work")
        return ""
    }

    /** A stream answers with a playlist or video data. */
    private fun works(u: String): Boolean = runCatching {
        val con = (URL(u).openConnection() as HttpURLConnection).apply {
            connectTimeout = 7000; readTimeout = 8000; instanceFollowRedirects = true
            setRequestProperty("User-Agent", "VLC/3.0.20 LibVLC/3.0.20")
        }
        try {
            if (con.responseCode !in 200..299) return@runCatching false
            val b = ByteArray(1024); var n = 0
            con.inputStream.use { s -> while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r } }
            val head = String(b, 0, n, Charsets.ISO_8859_1).trimStart('\uFEFF', ' ', '\r', '\n')
            n > 0 && (head.startsWith("#EXTM3U") || b[0] == 0x47.toByte() || !head.startsWith("<"))
        } finally { con.disconnect() }
    }.getOrDefault(false)

    private val WEB_HOSTS = Regex("(^|\\.)(youtube\\.com|youtu\\.be|facebook\\.com|fb\\.watch|btvlive\\.gov\\.bd)$", RegexOption.IGNORE_CASE)
    /** A web page that shows the channel (YouTube live, BTV's site), opened in the TV browser instead of the player. */
    fun isWeb(o: JSONObject) = o.optBoolean("web") || webHost(o.optString("url"))
    fun webHost(u: String) = runCatching { WEB_HOSTS.containsMatchIn(URI(u).host ?: "") }.getOrDefault(false)

    private val ATTR = Regex("([\\w-]+)=\"([^\"]*)\"")
    private fun m3u(text: String, from: String): List<JSONObject> {
        val out = ArrayList<JSONObject>(); var info: JSONObject? = null; var group = ""
        for (raw in text.lineSequence()) {
            val l = raw.trim()
            when {
                l.startsWith("#EXTINF", true) -> {
                    val attrs = ATTR.findAll(l.substringBefore(',', l)).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    info = JSONObject().put("name", l.substringAfterLast("\",", l.substringAfter(',', "")).substringAfter(',').trim().ifEmpty { attrs["tvg-name"] ?: "" }.take(120))
                        .put("logo", attrs["tvg-logo"].orEmpty().take(500)).put("group", (attrs["group-title"] ?: group).substringBefore(';').take(100))
                        .apply { if (attrs["tvlink-web"] == "1") put("web", true) }
                }
                l.startsWith("#EXTGRP:", true) -> group = l.substringAfter(':').trim()
                l.isEmpty() || l.startsWith("#") -> {}
                else -> {
                    val u = runCatching { URI(from).resolve(l).toString() }.getOrDefault(l)
                    if (web(u) != null) {
                        val i = info ?: JSONObject().put("name", "Channel ${out.size + 1}").put("logo", "").put("group", group)
                        if (i.optString("name").isEmpty()) i.put("name", "Channel ${out.size + 1}")
                        out.add(i.put("url", u).apply { if (webHost(u)) put("web", true) })
                    }
                    info = null
                    if (out.size >= 20_000) return out
                }
            }
        }
        return out
    }

    /** The channels of one list ("mine" for the ones added one by one, "fav" for favourites, "recent"), with favourites marked. */
    fun channels(list: String, fresh: Boolean): JSONObject {
        val name = synchronized(this) { lists.firstOrNull { it.url == list }?.name }
        if (fresh && name != null) {
            val e = when {
                list.startsWith("builtin:") -> builtinText(list)?.let { store(name, list, it) } ?: "That list is no longer in the app"
                list.startsWith("file:") -> check(list)
                else -> addList(name, list)
            }
            if (e.isNotEmpty()) return JSONObject().put("error", e)
        } else if (name != null) tryLater(list, 6)
        synchronized(this) {
            val l: List<JSONObject> = when (list) {
                "mine" -> mine.map { JSONObject(it.toString()).put("logo", "").put("group", "") }
                "fav" -> favs.values.filter { it.optString("kind") == "channel" }.map { JSONObject().put("name", it.optString("title")).put("url", it.getString("url")).put("logo", it.optString("logo")).put("group", it.optString("group")).put("web", it.optBoolean("web")) }
                "recent" -> recentCh.map { JSONObject(it.toString()) }
                else -> channelFile(list).takeIf { it.exists() }?.let { f -> runCatching { JSONArray(f.readText()).objects() }.getOrNull() } ?: return JSONObject().put("error", "That list is not on the TV")
            }
            return JSONObject().put("channels", JSONArray(l.map { it.put("fav", it.optString("url") in favs).put("web", isWeb(it)) })).put("checked", checked[list] ?: 0).put("trying", list in trying)
        }
    }

    @Synchronized fun playedChannel(name: String, url: String, logo: String, group: String, web: Boolean) {
        recentCh.removeAll { it.optString("url") == url }
        recentCh.add(0, JSONObject().put("name", name).put("url", url).put("logo", logo).put("group", group).put("web", web))
        while (recentCh.size > 15) recentCh.removeAt(recentCh.size - 1)
        save()
    }
}

/** The channels around the one playing, so the remote's up and down (and next and previous) change the channel. */
object Live {
    class Ch(val name: String, val url: String, val logo: String, val group: String, val web: Boolean = false)
    /** A web channel is showing in the TV browser. */
    @Volatile var webOn = false
    private var list: List<Ch> = emptyList()
    private var at = 0

    @Synchronized fun start(chs: List<Ch>, i: Int): Ch { list = chs; at = i.coerceIn(0, chs.size - 1); return chs[at] }
    /** The next channel ([d] = 1) or the one before (-1), going round. */
    @Synchronized fun step(d: Int): Ch? { if (list.size < 2) return null; at = Math.floorMod(at + d, list.size); return list[at] }
    fun item(ch: Ch) = Item(Queue.newId(), "live:" + ch.url, ch.name, 0, ch.url, "", "", "Live TV")
}
