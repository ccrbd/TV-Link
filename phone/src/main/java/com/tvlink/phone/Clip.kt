package com.tvlink.phone

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** A link to one YouTube or Facebook video, which the TV plays alone. The TV decides what it really is (its Clip.kt). */
object Clip {
    private val YT = Regex("^https?://(?:[\\w-]+\\.)*(?:youtu\\.be/|youtube(?:-nocookie)?\\.com/(?:watch/?\\?(?:\\S*&)?v=|shorts/|live/|embed/|v/))([\\w-]{11})(?![\\w-])", RegexOption.IGNORE_CASE)
    private val FB = Regex("^https?://(?:(?:[\\w-]+\\.)*facebook\\.com/(?:watch/?\\?(?:\\S*&)?v=\\d+|video\\.php\\?(?:\\S*&)?v=\\d+|reel/\\d+|share/[vr]/[\\w-]+|[^/?\\s]+/videos/(?:[^/?\\s]+/)?\\d+)|fb\\.watch/[\\w-]+)", RegexOption.IGNORE_CASE)

    /** "YouTube" or "Facebook", or null for any other link. */
    fun site(url: String): String? = when { YT.containsMatchIn(url) -> "YouTube"; FB.containsMatchIn(url) -> "Facebook"; else -> null }

    private val http by lazy { OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build() }

    /** What YouTube calls the video, so the right one is sent; empty when it does not say. Facebook tells nobody without an account. */
    suspend fun title(url: String): String = withContext(Dispatchers.IO) {
        val id = YT.find(url)?.groupValues?.get(1) ?: return@withContext ""
        runCatching {
            val u = "https://www.youtube.com/oembed".toHttpUrlOrNull()!!.newBuilder().addQueryParameter("format", "json").addQueryParameter("url", "https://www.youtube.com/watch?v=$id").build()
            http.newCall(Request.Builder().url(u).build()).execute().use { r -> if (r.isSuccessful) JSONObject(r.body!!.string()).optString("title").trim() else "" }
        }.getOrDefault("")
    }
}
