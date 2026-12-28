package com.tvlink.tv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** A film site that has no plain folder lists: its pages are read, and come out in the form of folders (see [Lib.list]). */
interface Site {
    val name: String
    val root: String
    /** A page of the site that can be shown as a list (not one of its video files). */
    fun owns(url: String): Boolean
    /** One page: a list of films to choose from, or one film or series with its files. It takes time. */
    fun page(url: String, fresh: Boolean): JSONObject
}

/** The film sites, and what is known of their videos: the names, pictures and pages of what was opened and played. */
object Sites {
    val all: List<Site> = listOf(Dflix, Circle)
    fun of(url: String): Site? = all.firstOrNull { it.owns(url) }

    /** A file whose title page was opened: how it is called, and where its subtitles are told. */
    class Known(val title: String, val page: String, val pic: String, val lists: List<String>) {
        fun json() = JSONObject().put("title", title).put("page", page).put("pic", pic).put("lists", JSONArray(lists))
    }
    private const val KEEP_MS = 10 * 60_000L
    private val known = LinkedHashMap<String, Known>() // every file of the pages opened lately
    private val kept = LinkedHashMap<String, Known>() // the ones that were played: these stay
    private val pages = object : LinkedHashMap<String, Pair<Long, JSONObject>>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Pair<Long, JSONObject>>?) = size > 24
    }
    private var file: File? = null
    private val disk = Executors.newSingleThreadExecutor()

    @Synchronized fun init(c: Context) {
        file = File(c.filesDir, "dflix.json") // its name from when dflix was the only one
        runCatching {
            val o = JSONObject(file!!.takeIf { it.exists() }?.readText() ?: return)
            o.keys().forEach { k -> o.getJSONObject(k).let { v ->
                val l = v.optJSONArray("lists") ?: JSONArray()
                kept[k] = Known(v.getString("title"), v.getString("page"), v.optString("pic"), (0 until l.length()).map { l.getString(it) })
            } }
        }.onFailure { Log.add("names of played videos could not be read: $it") }
    }

    @Synchronized fun known(url: String): Known? = kept[url] ?: known[url]
    @Synchronized fun learn(url: String, k: Known) {
        known.remove(url); known[url] = k
        while (known.size > 5000) known.remove(known.keys.first())
    }
    /** A video of a site was played: its name and subtitles are remembered, also after the TV was off. */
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

    /** The page at [url] from a short while ago, else what [make] reads now. */
    fun recent(url: String, fresh: Boolean, make: () -> JSONObject): JSONObject {
        if (!fresh) synchronized(this) { pages[url]?.takeIf { System.currentTimeMillis() - it.first < KEEP_MS }?.second }?.let { return it }
        val p = make()
        synchronized(this) { pages[url] = System.currentTimeMillis() to p }
        return p
    }

    /** One thing to choose above a list: [pick] is what is chosen now, each option leads to its own page. */
    fun filter(name: String, pick: String, l: List<Pair<String, String>>): JSONObject = JSONObject().put("name", name).put("pick", pick)
        .put("options", JSONArray(l.map { JSONObject().put("name", it.first).put("url", it.second) }))
}
