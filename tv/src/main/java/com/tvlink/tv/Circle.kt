package com.tvlink.tv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Calendar

/**
 * hd.circleftp.net, the film site of Circle Network in Bangladesh. Its pages are ordinary web pages with a card for each
 * film; a film's page tells where its file is, on one of the provider's file servers. As with [Dflix], a page is only
 * asked for when someone opens it.
 */
object Circle : Site {
    override val name = "Circle FTP"
    override val root = "http://hd.circleftp.net/"
    private const val HOST = "hd.circleftp.net"
    private const val MAX_PAGE = 4_000_000

    override fun owns(url: String) = Reach.host(url) == HOST && !url.substringAfter("://").substringAfter('/', "").startsWith("uploads/")

    override fun page(url: String, fresh: Boolean): JSONObject {
        val at = address(url)
        val d = Sites.recent(root + at, fresh) {
            val html = if (at == "search?q=") "" else Lib.fetch(root + at, MAX_PAGE)
            if (at.startsWith("watch/")) film(at, html) else list(at, html)
        }
        if (!at.startsWith("watch/")) return d
        // The films are spread over many file servers, and some of those are off at times: say so before someone waits for one.
        val now = JSONObject(d.toString()); val l = now.getJSONArray("items")
        for (i in 0 until l.length()) l.getJSONObject(i).let { f -> if (!Reach.up(f.getString("url"))) f.put("note", "Its file server does not answer now" + f.optString("note").let { if (it.isEmpty()) "" else " · $it" }) }
        return now
    }

    /** The part of an address after the site's name, in one fixed form for each page. */
    fun address(url: String): String {
        val rest = url.substringBefore('#').substringAfter("://").substringAfter('/', "")
        val path = rest.substringBefore('?').trim('/').removeSuffix(".html")
        if (path == "search") {
            val q = rest.substringAfter('?', "").split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
            val words = runCatching { URLDecoder.decode(q["q"].orEmpty().trimEnd('/'), "UTF-8") }.getOrDefault("").trim()
            val from = q["per_page"]?.toIntOrNull()?.takeIf { it > 0 }
            return "search?q=" + URLEncoder.encode(words, "UTF-8") + if (from == null) "" else "&per_page=$from"
        }
        return when {
            path in setOf("", "all-movies", "movies", "home/movies", "home/movies/1") -> "movies.html"
            Regex("home/movies/\\d+|(genre|country|year)/[\\w-]+(/\\d+)?|watch/[^/?]+").matches(path) -> "$path.html"
            else -> throw IllegalArgumentException("TV Link cannot show this page of Circle FTP")
        }
    }

    // The site also has kinds with the same films under other names, and empty ones; these are the ones worth choosing.
    private val GENRES = listOf("Action", "Adventure", "Animation", "Biography", "Comedy", "Crime", "Documentary", "Drama", "Family", "Fantasy", "History", "Horror", "Music", "Musical", "Mystery", "Romance", "Sci-Fi", "Sport", "Thriller", "War", "Western")
    private val COUNTRIES = listOf("India", "USA", "UK", "South Korea", "Japan", "China", "Hong Kong", "Thailand", "Indonesia", "Turkey", "France", "Germany", "Italy", "Spain", "Russia", "Canada", "Australia")

    /** The site can go by one of these at a time, so choosing one lets go of the others. */
    private fun filters(at: String): JSONArray {
        val kind = at.substringBefore('/'); val now = at.removeSuffix(".html").split('/').getOrElse(1) { "" }
        fun one(name: String, path: String, all: String, l: List<String>) = Sites.filter(name, if (kind != path) "" else l.firstOrNull { slug(it) == now } ?: now,
            listOf(all to root + "movies.html") + l.map { it to root + path + "/" + slug(it) + ".html" })
        return JSONArray().put(one("Genre", "genre", "All genres", GENRES)).put(one("Country", "country", "All countries", COUNTRIES))
            .put(one("Year", "year", "All years", (Calendar.getInstance().get(Calendar.YEAR) downTo 1950).map { "$it" }))
    }
    private fun slug(n: String) = n.lowercase().replace(' ', '-')

    private fun result(at: String, title: String, parent: String, items: List<JSONObject>) = JSONObject().put("url", root + at).put("title", title).put("parent", parent).put("site", HOST)
        .put("search", root + "search?q=").put("sorted", true).put("items", JSONArray(items))

    private fun list(at: String, html: String): JSONObject {
        val films = cards(html)
        val found = at.startsWith("search")
        if (films.isEmpty() && !found && "movie-container" !in html) error("Circle FTP has changed, and TV Link cannot read it now")
        val more = next(html)?.let { runCatching { root + address(it) }.getOrNull() }.orEmpty()
        return result(at, name, if (at == "movies.html") "" else root + "movies.html", films).put("grid", true).put("more", more).apply { if (!found) put("filters", filters(at)) }
    }

    /** The films on a list page: one card each, with its name, page and picture. Plain scanning, as big patterns crash this TV. */
    fun cards(html: String): List<JSONObject> {
        val out = LinkedHashMap<String, JSONObject>(); val mark = "class=\"movie-img\""
        var i = html.indexOf(mark)
        while (i >= 0) {
            val end = html.indexOf(mark, i + mark.length)
            val card = html.substring(i, minOf(if (end < 0) html.length else end, i + 5000)); i = end
            val page = between(card, "/watch/", "\"")?.let { runCatching { root + address("${root}watch/$it") }.getOrNull() } ?: continue
            val n = text(between(card, " alt=\"", "\"").orEmpty()).ifEmpty { text(between(between(card, "<h3>", "</h3>").orEmpty(), ">", "</a>").orEmpty()) }.ifEmpty { continue }
            val id = between(card, "/uploads/video_thumb/", ".").orEmpty()
            if (page !in out) out[page] = JSONObject().put("name", n).put("url", page).put("dir", true).put("date", "").put("size", 0L).put("meta", facts(n).put("poster", poster(id)))
        }
        return out.values.toList()
    }

    private val YEAR = Regex("^(.+?)\\s*\\((\\d{4})\\)$")
    private fun facts(n: String): JSONObject {
        val m = YEAR.find(n)
        return JSONObject().put("kind", "movie").put("title", m?.groupValues?.get(1) ?: n).put("year", m?.groupValues?.get(2) ?: "")
    }

    private fun next(html: String): String? {
        val r = html.indexOf("rel=\"next\""); if (r < 0) return null
        return between(html.substring(html.lastIndexOf("<a ", r).coerceAtLeast(0), r), "href=\"", "\"")?.replace("&amp;", "&")
    }

    private fun film(at: String, html: String): JSONObject {
        val i = html.indexOf("id=\"info\""); if (i < 0) error("Circle FTP has changed, and TV Link cannot read it now")
        val info = html.substring(i, minOf(html.length, i + 40_000))
        val n = text(between(info, "<h1>", "</h1>").orEmpty()).ifEmpty { error("This film is not on Circle FTP any more") }
        val pic = poster(between(info, "/uploads/video_thumb/", ".").orEmpty())
        fun row(label: String) = between(info, "<strong>$label", "</p>").orEmpty().substringAfter("</strong>")
        val time = Regex("(?:(\\d+)\\s*h)?\\s*(?:(\\d+)\\s*m)?").find(text(row("Duration")))?.let { (it.groupValues[1].toIntOrNull() ?: 0) * 60 + (it.groupValues[2].toIntOrNull() ?: 0) } ?: 0
        val story = text(info.substring(0, info.indexOf("<strong>Genre").coerceAtLeast(0)).let { it.substring(it.lastIndexOf("</button>").let { b -> if (b < 0) it.length else b }) })
        val about = facts(n).put("poster", pic).put("overview", story.take(1200)).put("minutes", time)
            .put("genres", JSONArray(row("Genre").split(',').map(::text).filter { it.isNotEmpty() && it.length < 30 }))
            .put("rating", text(between(info, "imdb-logo.png", "</p>").orEmpty().substringAfter("</strong>")).toDoubleOrNull()?.takeIf { it in 0.1..10.0 } ?: 0.0)
        val files = LinkedHashSet(files(html))
        // A film in several parts has a button for each; every button's page tells its own file.
        val parts = all(html, "?key=", "\"").distinct()
        if (parts.size > files.size) for (k in parts.take(30)) runCatching { files.addAll(files(Lib.fetch("$root$at?key=" + k.filter { it.isLetterOrDigit() }, MAX_PAGE))) }
        val here = root + at
        val items = files.map { u ->
            val raw = Lib.name(u); val ext = raw.substringAfterLast('.', "").lowercase(); val key = Lib.episodeKey(raw)
            val title = if (files.size == 1) n else "$n · " + key.ifEmpty { Dflix.tidy(raw) }
            Sites.learn(u, Sites.Known(title, "", pic, listOf(here)))
            JSONObject().put("name", if (files.size == 1) "$n.$ext" else raw).put("url", u).put("dir", false).put("ext", ext).put("date", "").put("size", 0L).put("title", title).put("note", note(raw))
        }.sortedWith { a, b -> Lib.natural(a.getString("name"), b.getString("name")) }
        return result(at, n, root, items).put("about", about).put("files", JSONArray(files))
    }

    private val VIDEO = setOf("mp4", "mkv", "avi", "m4v", "mov", "webm", "ts", "wmv", "flv", "mpg", "mpeg", "m2ts")
    /** The addresses of the video files a film's page tells: what its player opens, and what it offers to download. */
    fun files(html: String): List<String> {
        val d = html.indexOf("id=\"download\"").let { if (it < 0) "" else html.substring(it, minOf(html.length, it + 60_000)).substringBefore("similler-movie") }
        val urls = all(html, "src: '", "'") + all(d, "href=\"", "\"").map(::encoded)
        return urls.filter { (it.startsWith("http://") || it.startsWith("https://")) && it.length < 2000 && it.substringAfterLast('.').lowercase() in VIDEO }.distinctBy { runCatching { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }.getOrDefault(it) }
    }

    /** "http://x/A & B (2020).mkv", as the page writes it, as a proper address. */
    fun encoded(raw: String): String {
        val u = unescape(raw); val p = u.indexOf('/', u.indexOf("://").let { if (it < 0) return u else it + 3 })
        if (p < 0 || "%20" in u) return u
        return u.substring(0, p) + u.substring(p).split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
    }

    /** What a file's name says of it: "1080p · Dual Audio · Hin+Eng". */
    fun note(file: String): String = (listOfNotNull(Regex("\\b(2160p|1440p|1080p|720p|576p|480p)\\b", RegexOption.IGNORE_CASE).find(file)?.value) +
        Regex("\\[([^\\[\\]]{2,40})]").findAll(file).map { it.groupValues[1].trim() }.filter { "." !in it }).distinct().take(4).joinToString(" · ")

    // ---- pictures ----

    // The site's pictures are up to 10 MB each, too much for a wall of posters. This TV makes small ones (see [Pics]) and
    // gives them to paired phones and computers, who learn the key in the address from the lists they are allowed to ask for.
    private var key = ""
    fun init(c: Context) {
        val f = File(c.filesDir, "pics.key")
        key = runCatching { f.readText() }.getOrDefault("").takeIf { it.length == 24 } ?: ByteArray(12).also(java.security.SecureRandom()::nextBytes).joinToString("") { b -> "%02x".format(b) }.also { k -> runCatching { f.writeText(k) } }
    }
    private fun poster(id: String) = if (id.isNotEmpty() && id.length < 9 && id.all { it in '0'..'9' }) "/pic/$key/$id.jpg" else ""
    /** The site's own picture behind a small one's address; null when the address is not one of ours. */
    fun picture(path: String): String? {
        val p = path.removePrefix("/pic/").split('/')
        if (!path.startsWith("/pic/") || p.size != 2 || key.isEmpty() || !java.security.MessageDigest.isEqual(p[0].toByteArray(), key.toByteArray())) return null
        val id = p[1].removeSuffix(".jpg"); if (id.isEmpty() || id.length > 8 || !id.all { it in '0'..'9' }) return null
        return root + "uploads/video_thumb/$id.jpg"
    }

    // ---- reading ----

    private fun between(s: String, a: String, b: String): String? {
        val i = s.indexOf(a); if (i < 0) return null
        val j = s.indexOf(b, i + a.length); return if (j < 0) null else s.substring(i + a.length, j)
    }
    private fun all(s: String, a: String, b: String): List<String> {
        val out = ArrayList<String>(); var i = s.indexOf(a)
        while (i >= 0) { val j = s.indexOf(b, i + a.length); if (j < 0) break; out.add(s.substring(i + a.length, j)); i = s.indexOf(a, j) }
        return out
    }
    /** The words in a piece of a page, without its tags. */
    fun text(html: String): String {
        val sb = StringBuilder(); var tag = false
        for (c in html) if (c == '<') tag = true else if (c == '>' && tag) { tag = false; sb.append(' ') } else if (!tag) sb.append(c)
        return unescape(sb.toString()).replace(Regex("\\s+"), " ").trim()
    }
    private val ENTITY = Regex("&(#\\d{1,6}|#x[0-9a-fA-F]{1,5}|[a-z]{2,6});")
    private val NAMES = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "rsquo" to "’", "lsquo" to "‘", "ldquo" to "“", "rdquo" to "”", "ndash" to "–", "mdash" to "—", "hellip" to "…", "eacute" to "é")
    private fun unescape(s: String) = if ('&' !in s) s else ENTITY.replace(s) { m ->
        val e = m.groupValues[1]
        if (e[0] != '#') NAMES[e] ?: m.value else (if (e[1] == 'x') e.drop(2).toIntOrNull(16) else e.drop(1).toIntOrNull())?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) } ?: m.value
    }
}
