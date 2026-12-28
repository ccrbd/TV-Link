package com.tvlink.tv

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/** A subtitle file added to a video. The TV keeps its own copy, so it still works when the phone is gone. */
class Sub(val name: String, val file: String) {
    fun json() = JSONObject().put("name", name).put("file", file)
    companion object { fun of(o: JSONObject) = Sub(o.getString("name"), o.getString("file")) }
}

/** Fetches and keeps subtitle files. They are small; ones no video in the queue needs are removed. */
object Subtitles {
    val KINDS = setOf("srt", "ass", "ssa", "vtt", "sub", "smi", "txt")
    private const val MAX_BYTES = 4_000_000
    private lateinit var dir: File
    val work = Executors.newSingleThreadExecutor()

    fun init(c: Context) { dir = File(c.filesDir, "subs").apply { mkdirs() }; keyFile = File(c.filesDir, "opensubs.key") }

    /** The OpenSubtitles key, kept here so every paired phone can search. Only the key, never the login. Never logged. */
    private lateinit var keyFile: File
    @Synchronized fun key(): String = if (keyFile.exists()) keyFile.readText() else ""
    @Synchronized fun setKey(k: String): String {
        if (k.isEmpty()) { keyFile.delete(); return "" }
        if (!Regex("[A-Za-z0-9_-]{10,100}").matches(k)) return "That is not an API key"
        if (k != key()) keyFile.replaceText(k)
        return ""
    }

    /** The kind of subtitle file, from what we were told or from the address. */
    fun kind(given: String, url: String): String {
        val g = given.lowercase().trimStart('.')
        if (g in KINDS) return g
        val e = Uri.parse(url).lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return if (e in KINDS) e else "srt"
    }

    /** Downloads one subtitle file. Throws with a message for the person when it cannot. */
    fun fetch(url: String, kind: String, quiet: Boolean = false): File {
        val r = Reach.open(url)
        r.body.use { i ->
            if (r.code != 200) throw IOException(if (quiet) "${r.code}" else "The subtitle could not be downloaded (${r.code})")
            val out = java.io.ByteArrayOutputStream(); val b = ByteArray(16_384)
            while (true) { val n = i.read(b); if (n < 0) break; out.write(b, 0, n); if (out.size() > MAX_BYTES) throw IOException("That file is too big for a subtitle") }
            val bytes = out.toByteArray()
            if (!looksLikeText(bytes)) throw IOException("That is not a subtitle file")
            val f = File(dir, Queue.newId() + "." + kind)
            f.writeBytes(bytes)
            return f
        }
    }

    /** Subtitles sent as they are, by a browser. */
    fun save(b: ByteArray, kind: String): File {
        if (b.size > MAX_BYTES) throw IOException("That file is too big for a subtitle")
        if (!looksLikeText(b)) throw IOException("That is not a subtitle file")
        return File(dir, Queue.newId() + "." + kind).also { it.writeBytes(b) }
    }

    /** Web pages and videos are not subtitles. Zipped subtitles are not supported. */
    fun looksLikeText(b: ByteArray): Boolean {
        if (b.size < 8) return false
        val head = String(b, 0, minOf(b.size, 512), Charsets.ISO_8859_1).trimStart('﻿', 'ï', '»', '¿', ' ', '\r', '\n', '\t').lowercase()
        if (head.startsWith("<!doctype") || head.startsWith("<html") || head.startsWith("pk")) return false
        val zeros = b.take(4096).count { it == 0.toByte() }
        // UTF-16 text has a zero in every other byte, other binary files have them anywhere.
        val utf16 = (b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) || (b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte())
        return utf16 || zeros == 0
    }

    /** Where a subtitle file next to a video on a web server would be. */
    fun besides(url: String): List<Pair<String, String>> {
        val u = Uri.parse(url)
        if (u.scheme?.lowercase() !in setOf("http", "https")) return emptyList()
        val path = u.encodedPath ?: return emptyList()
        val name = path.substringAfterLast('/')
        if (!name.contains('.')) return emptyList()
        val base = path.dropLast(name.length - name.lastIndexOf('.'))
        return listOf(".srt" to "srt", ".en.srt" to "srt", ".eng.srt" to "srt", ".vtt" to "vtt", ".ass" to "ass")
            .map { (end, k) -> u.buildUpon().encodedPath(base + end).build().toString() to k }
    }

    /** Gets the subtitle files a server has next to a video, for a video chosen on the TV itself. */
    fun attach(i: Item, given: JSONArray?) {
        if (given == null || given.length() == 0) return
        work.execute {
            for (k in 0 until minOf(given.length(), 8)) {
                val g = given.getJSONObject(k)
                runCatching { fetch(g.getString("url"), kind(g.optString("ext"), g.getString("url"))) }
                    .onSuccess { Playback.addSub(i.id, Sub(g.optString("name").take(120).ifEmpty { "Subtitles" }, it.path), k == 0 && i.pick.isEmpty()) }
                    .onFailure { Log.add("subtitle next to ${i.title.take(60)} not added: $it") }
            }
        }
    }

    /** Removes kept files that no video needs any more. */
    fun clean(need: Set<String>) {
        val old = System.currentTimeMillis() - 3_600_000
        dir.listFiles()?.forEach { if (it.path !in need && it.lastModified() < old) it.delete() }
    }
}

/** How subtitles look. The video engine reads this when it starts, so a change restarts the player. */
class SubStyle(val size: Int = 100, val color: Int = 0xFFFFFF, val font: String = "", val bold: Boolean = false, val outline: Int = 4, val box: Boolean = false, val margin: Int = 0) {
    fun json() = JSONObject().put("size", size).put("color", color).put("font", font).put("bold", bold).put("outline", outline).put("box", box).put("margin", margin)
    fun args(): List<String> = buildList {
        add("--freetype-color=$color"); add("--freetype-outline-thickness=$outline")
        add(if (bold) "--freetype-bold" else "--no-freetype-bold")
        add("--freetype-background-opacity=${if (box) 170 else 0}"); add("--freetype-background-color=0")
        add("--sub-margin=$margin")
        if (font.isNotEmpty()) add("--freetype-font=$font")
        // Not plain "size": inside buildList that is the length of this list, which made subtitles tiny.
        add("--sub-text-scale=${this@SubStyle.size}")
    }

    companion object {
        /** Fonts the video engine can use by name, when the TV has them. */
        private val FONTS = listOf("Roboto" to "Roboto-Regular.ttf", "Noto Serif" to "NotoSerif-Regular.ttf", "Droid Sans Mono" to "DroidSansMono.ttf",
            "Cutive Mono" to "CutiveMono.ttf", "Coming Soon" to "ComingSoon.ttf", "Dancing Script" to "DancingScript-Regular.ttf", "Carrois Gothic SC" to "CarroisGothicSC-Regular.ttf")
        val fonts: List<String> by lazy { FONTS.filter { File("/system/fonts", it.second).exists() }.map { it.first } }

        fun from(o: JSONObject) = SubStyle(
            o.optInt("size", 100).coerceIn(30, 300), o.optInt("color", 0xFFFFFF) and 0xFFFFFF,
            o.optString("font").takeIf { it in fonts }.orEmpty(), o.optBoolean("bold"),
            o.optInt("outline", 4).let { t -> listOf(0, 2, 4, 6).minBy { kotlin.math.abs(it - t) } }, o.optBoolean("box"), o.optInt("margin").coerceIn(0, 400))
        fun read(c: Context) = runCatching { from(JSONObject(File(c.filesDir, "substyle.json").readText())) }.getOrDefault(SubStyle())
        fun write(c: Context, s: SubStyle) = File(c.filesDir, "substyle.json").replaceText(s.json().toString())
        fun fontsJson() = JSONArray(fonts)
    }
}
