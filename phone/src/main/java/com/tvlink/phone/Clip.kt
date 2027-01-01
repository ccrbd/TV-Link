package com.tvlink.phone

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/** A link to one YouTube or Facebook video, which the TV plays alone. The TV decides what it really is (its Clip.kt). */
object Clip {
    private val YT = Regex("^https?://(?:[\\w-]+\\.)*(?:youtu\\.be/|youtube(?:-nocookie)?\\.com/(?:watch/?\\?(?:\\S*&)?v=|shorts/|live/|embed/|v/))([\\w-]{11})(?![\\w-])", RegexOption.IGNORE_CASE)
    private val FB = Regex("^https?://(?:(?:[\\w-]+\\.)*facebook\\.com/(?:watch/?\\?(?:\\S*&)?v=\\d+|video\\.php\\?(?:\\S*&)?v=\\d+|reel/\\d+|share/[vr]/[\\w-]+|[^/?\\s]+/videos/(?:[^/?\\s]+/)?\\d+)|fb\\.watch/[\\w-]+)", RegexOption.IGNORE_CASE)

    /** "YouTube" or "Facebook", or null for any other link. */
    fun site(url: String): String? = when { YT.containsMatchIn(url) -> "YouTube"; FB.containsMatchIn(url) -> "Facebook"; else -> null }

    private val http by lazy { OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build() }

    /** What the site calls the video, so the right one is sent; empty when it does not say. */
    suspend fun title(url: String): String = withContext(Dispatchers.IO) {
        val id = YT.find(url)?.groupValues?.get(1) ?: return@withContext runCatching { facebook(url) }.getOrDefault("")
        runCatching {
            val u = "https://www.youtube.com/oembed".toHttpUrlOrNull()!!.newBuilder().addQueryParameter("format", "json").addQueryParameter("url", "https://www.youtube.com/watch?v=$id").build()
            http.newCall(Request.Builder().url(u).build()).execute().use { r -> if (r.isSuccessful) JSONObject(r.body!!.string()).optString("title").trim() else "" }
        }.getOrDefault("")
    }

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
}
