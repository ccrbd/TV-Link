package com.tvlink.tv

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** One video to play. Either a web address, or a path on a paired phone ([dev]), whose address may change. */
class Item(val id: String, val key: String, var title: String, val ms: Long, val url: String, val dev: String, val path: String, val from: String) {
    /** Subtitle files added to it, which one is shown ("" as the video says, "off", "t<track>", "x<added>") and how late (ms). */
    val subs = ArrayList<Sub>()
    var pick = ""
    var delay = 0L
    /** Where the site tells this video's own subtitles; empty once they were looked for. See [Dflix]. */
    var page = ""
    /** Came along because it follows a video chosen on the TV (the next episodes); it goes when another one is chosen. */
    var along = false
    fun json() = JSONObject().put("id", id).put("key", key).put("title", title).put("ms", ms).put("url", url).put("dev", dev).put("path", path).put("from", from)
        .put("subs", JSONArray().apply { subs.forEach { put(it.json()) } }).put("pick", pick).put("delay", delay).put("page", page).put("along", along)
    /** One YouTube or Facebook video, which [ClipActivity] plays. */
    val clip get() = Clip.isKey(key)
    fun subsJson() = JSONArray().apply { subs.forEach { put(it.json()) } }
    companion object {
        fun of(o: JSONObject) = Item(o.getString("id"), o.getString("key"), o.getString("title"), o.optLong("ms"), o.optString("url"), o.optString("dev"), o.optString("path"), o.optString("from")).apply {
            o.optJSONArray("subs")?.let { a -> for (i in 0 until a.length()) subs.add(Sub.of(a.getJSONObject(i))) }
            pick = o.optString("pick"); delay = o.optLong("delay"); page = o.optString("page"); along = o.optBoolean("along")
        }
    }
}

/**
 * What plays now and next. It lives on the TV, so it goes on when the phone app is closed.
 * Videos before the current one have been played and stay in the list to be picked again.
 */
object Queue {
    private const val MAX = 1000
    private const val KEEP_PLAYED = 30
    private val items = ArrayList<Item>()
    private var cur: String? = null
    private var file: File? = null
    private var n = 0L
    private val disk = Executors.newSingleThreadExecutor()
    @Volatile var onChange: () -> Unit = {}

    @Synchronized fun init(f: File?) {
        file = f; items.clear(); cur = null
        runCatching {
            if (f == null || !f.exists()) return
            val o = JSONObject(f.readText()); val a = o.getJSONArray("items")
            for (i in 0 until a.length()) items.add(Item.of(a.getJSONObject(i)))
            cur = o.optString("cur").takeIf { c -> items.any { it.id == c } }
        }.onFailure { Log.add("queue could not be read: $it") }
    }

    private fun index(id: String?) = items.indexOfFirst { it.id == id }

    @Synchronized fun json(): JSONObject = JSONObject().put("cur", cur ?: "").put("items", JSONArray().apply { items.forEach { put(it.json()) } })
    @Synchronized fun current(): Item? = items.getOrNull(index(cur))
    @Synchronized fun first(): Item? = items.firstOrNull()
    @Synchronized fun following(): Item? = items.getOrNull(index(cur) + 1).takeIf { cur != null }
    @Synchronized fun newId(): String = java.lang.Long.toString(System.currentTimeMillis(), 36) + "-" + java.lang.Long.toString(n++, 36)

    /** [at]: "now" plays the first new one at once, "next" comes after the current one, anything else goes last. */
    @Synchronized fun add(new: List<Item>, at: String): Int {
        val fit = new.take((MAX - items.size).coerceAtLeast(0))
        if (fit.isEmpty()) return 0
        val i = index(cur)
        if (at == "now" || at == "next") items.addAll(i + 1, fit) else items.addAll(fit)
        if (at == "now") cur = fit[0].id
        changed()
        return fit.size
    }

    /** Removes what only came along with the video chosen before. */
    @Synchronized fun dropAlong() { val i = index(cur); val go = items.filterIndexed { k, x -> k > i && x.along }.toSet(); if (items.removeAll(go)) changed() }

    /** Changes one video's subtitle details. False when it is no longer in the queue. */
    @Synchronized fun edit(id: String, f: (Item) -> Unit): Boolean { val i = items.getOrNull(index(id)) ?: return false; f(i); changed(); return true }
    @Synchronized fun subFiles(): Set<String> = items.flatMap { i -> i.subs.map { it.file } }.toSet()

    /** Puts [new] in place of the current one (the next live TV channel), or plays it now when nothing is current. */
    @Synchronized fun swap(new: Item) {
        val i = index(cur)
        if (i < 0) { items.add(new) } else items[i] = new
        cur = new.id; changed()
    }

    @Synchronized fun jump(id: String): Boolean { if (index(id) < 0) return false; cur = id; changed(); return true }

    /** Moves to the next (+1) or previous (-1) video. False at either end; the current one then stays. */
    @Synchronized fun step(d: Int): Boolean {
        val i = index(cur) + d
        if (cur == null || i !in items.indices) return false
        cur = items[i].id; changed(); return true
    }

    /** Puts [id] right before [before], or last when [before] is empty. */
    @Synchronized fun move(id: String, before: String): Boolean {
        val i = index(id)
        if (i < 0 || id == before || (before.isNotEmpty() && index(before) < 0)) return false
        val x = items.removeAt(i)
        items.add(if (before.isEmpty()) items.size else index(before), x)
        changed(); return true
    }

    /** True when the current video was removed, so the player has to change. The next one becomes current. */
    @Synchronized fun remove(ids: Set<String>): Boolean {
        val i = index(cur); val lost = cur in ids
        val nextCur = if (!lost) cur else items.drop(i + 1).firstOrNull { it.id !in ids }?.id
        if (!items.removeAll { it.id in ids }) return false
        cur = nextCur; changed(); return lost
    }

    /** Removes everything except the current video. */
    @Synchronized fun clear() { items.retainAll { it.id == cur }; changed() }

    private fun changed() {
        repeat(index(cur) - KEEP_PLAYED) { items.removeAt(0) }
        val s = json().toString(); val f = file
        if (f != null) disk.execute { runCatching { f.replaceText(s) }.onFailure { Log.add("queue not saved: $it") } }
        onChange()
    }
}

/** Where each video was stopped, so it can go on from there. */
object Positions {
    private const val MAX = 3000
    private class P(val pos: Long, val len: Long, val at: Long)
    private val map = LinkedHashMap<String, P>()
    private var file: File? = null
    private val disk = Executors.newSingleThreadExecutor()

    @Synchronized fun init(f: File?) {
        file = f; map.clear()
        runCatching {
            if (f == null || !f.exists()) return
            val o = JSONObject(f.readText())
            o.keys().asSequence().map { k -> o.getJSONArray(k).let { k to P(it.getLong(0), it.getLong(1), it.getLong(2)) } }
                .sortedBy { it.second.at }.forEach { map[it.first] = it.second }
        }
    }

    @Synchronized fun put(key: String, pos: Long, len: Long, now: Long = System.currentTimeMillis()) {
        if (key.isEmpty() || pos < 0) return
        map.remove(key); map[key] = P(pos, len, now)
        while (map.size > MAX) map.remove(map.keys.first())
        val s = json().toString(); val f = file ?: return
        disk.execute { runCatching { f.replaceText(s) } }
        Lib.played(key, pos, len)
    }

    /** 0 for a video that was barely started or nearly finished. */
    @Synchronized fun resume(key: String): Long {
        val p = map[key] ?: return 0
        return if (p.pos < 20_000 || (p.len > 0 && p.pos > p.len - maxOf(15_000, p.len / 33))) 0 else (p.pos - 3000)
    }

    @Synchronized fun json() = JSONObject().apply { map.forEach { (k, p) -> put(k, JSONArray().put(p.pos).put(p.len).put(p.at)) } }
    @Synchronized fun one(key: String): JSONArray? = map[key]?.let { JSONArray().put(it.pos).put(it.len).put(it.at) }
}
