package com.tvlink.tv

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder

/**
 * One video of YouTube or Facebook, shared by its link. It plays in that site's own embedded player ([ClipActivity]),
 * alone: nothing on the TV leads from it to other videos of the site.
 */
object Clip {
    /** [key] is how the queue and the saved places know it, [url] its page, [at] where the link says to start (ms). */
    class Ref(val site: String, val id: String, val url: String, val at: Long = 0) { val key get() = "$site:$id" }

    private val ID = Regex("[\\w-]{11}")

    fun of(link: String): Ref? {
        val u = runCatching { URI(link.trim()) }.getOrNull() ?: return null
        if (u.scheme?.lowercase() !in setOf("http", "https")) return null
        val host = u.host?.lowercase() ?: return null
        val path = u.path.orEmpty().trim('/').split('/').filter { it.isNotEmpty() }
        val q = u.rawQuery.orEmpty().split('&').filter { '=' in it }.associate { it.substringBefore('=') to runCatching { URLDecoder.decode(it.substringAfter('='), "UTF-8") }.getOrDefault("") }
        fun on(d: String) = host == d || host.endsWith(".$d")
        if (on("youtu.be") || on("youtube.com") || on("youtube-nocookie.com")) {
            val id = when {
                on("youtu.be") -> path.firstOrNull()
                path.firstOrNull() == "watch" -> q["v"]
                path.size >= 2 && path[0] in setOf("shorts", "live", "embed", "v") -> path[1]
                else -> null
            }?.takeIf { ID.matches(it) } ?: return null
            return Ref("yt", id, "https://www.youtube.com/watch?v=$id", time(q["t"] ?: q["start"] ?: ""))
        }
        if (on("fb.watch")) return path.firstOrNull()?.let { Ref("fb", "w/$it", "https://fb.watch/$it/") }
        if (on("facebook.com")) {
            val p = path.joinToString("/")
            val n = { s: String? -> s?.takeIf { x -> x.length in 5..30 && x.all(Char::isDigit) } }
            return when {
                path.firstOrNull() == "watch" || path.firstOrNull() == "video.php" -> n(q["v"])?.let { Ref("fb", it, "https://www.facebook.com/watch/?v=$it") }
                path.size >= 2 && path[0] == "reel" -> n(path[1])?.let { Ref("fb", it, "https://www.facebook.com/reel/$it/") }
                path.size >= 3 && "videos" in path.drop(1) -> n(path.last())?.let { Ref("fb", it, "https://www.facebook.com/$p/") }
                // What the Facebook app shares; where it leads is asked when it plays.
                path.size >= 3 && path[0] == "share" && path[1] in setOf("v", "r") -> Ref("fb", "s/${path[2]}", "https://www.facebook.com/$p/")
                else -> null
            }
        }
        return null
    }

    fun isKey(key: String) = key.startsWith("yt:") || key.startsWith("fb:")

    /** "90", "90s", "1m30s", "1h2m3s" in ms. */
    fun time(s: String): Long {
        if (s.isNotEmpty() && s.all(Char::isDigit)) return (s.toLongOrNull() ?: 0).coerceIn(0, 86_400) * 1000
        val m = Regex("(?:(\\d+)h)?(?:(\\d+)m)?(?:(\\d+)s)?").matchEntire(s) ?: return 0
        fun g(i: Int) = m.groupValues[i].toLongOrNull() ?: 0
        return (g(1) * 3600 + g(2) * 60 + g(3)).coerceIn(0, 86_400) * 1000
    }

    fun siteName(key: String) = if (key.startsWith("yt:")) "YouTube video" else "Facebook video"

    /** Its name, from YouTube's public service for that or from Facebook's page of the video; empty when they do not say. */
    fun title(r: Ref): String = if (r.site != "yt") runCatching { facebook(r.url) }.getOrDefault("") else runCatching {
        val c = URL("https://www.youtube.com/oembed?format=json&url=" + java.net.URLEncoder.encode(r.url, "UTF-8")).openConnection() as HttpURLConnection
        try { c.connectTimeout = 6000; c.readTimeout = 8000; JSONObject(c.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)).optString("title").trim().take(300) } finally { c.disconnect() }
    }.getOrDefault("")

    /** The name in Facebook's "65K views · 1.3K reactions | What was written #tags | Page": the first line written, or else the page. */
    fun facebookTitle(og: String): String {
        val parts = og.split(" | ").map { it.trim() }.toMutableList()
        if (parts.size > 1 && COUNTS.containsMatchIn(parts[0])) parts.removeAt(0)
        if (parts.size > 1 && parts.last() == "Facebook") parts.removeAt(parts.size - 1) // phones are told the site's name too
        val page = if (parts.size > 1) parts.removeAt(parts.size - 1) else ""
        val line = parts.joinToString(" | ").lines().map { it.replace(TAGS, " ").replace(Regex("\\s+"), " ").trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        val name = line.ifEmpty { page }
        return if (name == "Facebook" || name.startsWith("Log in")) "" else name.take(200)
    }
    private val COUNTS = Regex("^[\\d.,]+\\s?[KMB]? (views?|plays?|reactions?|comments?|shares?)\\b")
    private val TAGS = Regex("#[^\\s#]+")

    /** What the start of a page says about itself ("title", "url"), in plain letters; null while it is not there. */
    fun og(what: String, html: String): String? = Regex("<meta property=\"og:$what\" content=\"([^\"]*)\"").find(html)?.groupValues?.get(1)?.let { t ->
        Regex("&(#x[0-9a-fA-F]{1,6}|#\\d{1,7}|amp|quot|lt|gt|apos|nbsp);").replace(t) { m ->
            val e = m.groupValues[1]
            when (e) { "amp" -> "&"; "quot" -> "\""; "lt" -> "<"; "gt" -> ">"; "apos" -> "'"; "nbsp" -> " "
                else -> (if (e[1] == 'x') e.drop(2).toInt(16) else e.drop(1).toInt()).let { c -> if (Character.isValidCodePoint(c)) String(Character.toChars(c)) else "" } }
        }
    }

    /** Facebook tells it in the video's public page, near the top; no more of the page is read than needed. */
    private fun facebook(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 6000; c.readTimeout = 8000; c.setRequestProperty("Accept-Language", "en")
            return readOg(c, "title")?.let { facebookTitle(it) } ?: ""
        } finally { c.disconnect() }
    }

    private fun readOg(c: HttpURLConnection, what: String): String? {
        val out = java.io.ByteArrayOutputStream(); val b = ByteArray(16384)
        c.inputStream.use { s ->
            while (out.size() < 300_000) { val n = s.read(b); if (n < 0) break; out.write(b, 0, n); og(what, out.toString("UTF-8"))?.let { return it } }
        }
        return null
    }

    /** Facebook's player needs the video's own address; a share link leads to it, or to a page that names it. The link itself when nothing better is found. */
    fun real(r: Ref, agent: String): String = real(r) { u ->
        runCatching {
            val c = URL(u).openConnection() as HttpURLConnection
            try { c.instanceFollowRedirects = false; c.connectTimeout = 6000; c.readTimeout = 8000; c.setRequestProperty("User-Agent", agent); if (c.responseCode in 300..399) c.getHeaderField("Location") else readOg(c, "url") } finally { c.disconnect() }
        }.getOrNull()
    }

    /** [ask] tells where an address leads, or null. */
    fun real(r: Ref, ask: (String) -> String?): String {
        if (r.site != "fb" || !(r.id.startsWith("s/") || r.id.startsWith("w/"))) return r.url
        var u = r.url
        repeat(6) {
            val next = ask(u)?.let { runCatching { URI(u).resolve(it).toString() }.getOrNull() } ?: return r.url
            // Asked to sign in first: the page it would go to after that is the video's.
            val to = if ("/login" in next) Regex("[?&]next=([^&]+)").find(next)?.groupValues?.get(1)?.let { URLDecoder.decode(it, "UTF-8") } ?: return r.url else next
            of(to)?.takeIf { it.site == "fb" && !it.id.startsWith("s/") && !it.id.startsWith("w/") }?.let { return it.url }
            u = to
        }
        return r.url
    }
}
