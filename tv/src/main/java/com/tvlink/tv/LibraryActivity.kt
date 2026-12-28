package com.tvlink.tv

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * The library on the TV itself, for the TV's own remote: what was being watched, favourites, the servers' folders,
 * dflix and live TV. Arrows move, OK opens or plays, holding OK (or Menu) gives more choices, Back goes back.
 */
class LibraryActivity : Activity() {
    /** One line or poster. A line without [url] is a heading. */
    private class Row(val name: String, val small: String = "", val url: String = "", val kind: String = "", val o: JSONObject = JSONObject(), val meta: JSONObject? = null)
    /** A page that was opened. It stays in memory while pages opened from it are looked at. */
    private class Page(val url: String, val kind: String, var title: String = "") {
        var rows: List<Row> = emptyList(); var data: JSONObject? = null; var about: JSONObject? = null
        var more = ""; var at = 0; var error = ""; var group = ""; var query = ""; var top: Page? = null; var ready = false; var placed = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(2)
    private val facts = Executors.newSingleThreadExecutor()
    private val stack = ArrayList<Page>()
    private val page get() = stack.last()
    private var gen = 0
    private var loading = false
    private var shown: List<Row> = emptyList()

    private lateinit var title: TextView
    private lateinit var bar: LinearLayout
    private lateinit var pad: LinearLayout
    private lateinit var typed: TextView
    private lateinit var grid: GridView
    private lateinit var list: ListView
    private lateinit var side: LinearLayout
    private lateinit var pic: ImageView
    private lateinit var sideTitle: TextView
    private lateinit var sideFacts: TextView
    private lateinit var story: TextView
    private lateinit var wait: ProgressBar
    private lateinit var note: TextView
    private lateinit var menu: PlayerMenu

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun text(size: Float, c: Int, bold: Boolean = false, lines: Int = 1) = TextView(this).apply {
        textSize = size; setTextColor(c); if (bold) typeface = Typeface.DEFAULT_BOLD; maxLines = lines; ellipsize = TextUtils.TruncateAt.END
    }
    private fun chip(s: String, f: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; textSize = 15f; setTextColor(Color.WHITE); maxLines = 1; stateListAnimator = null; minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(dp(14), dp(8), dp(14), dp(8)); background = Ui.round(context, Ui.CARD, 18)
        setOnFocusChangeListener { v, has -> v.background = Ui.round(context, if (has) Ui.FOCUS else Ui.CARD, 18) }
        setOnClickListener { f() }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        LinkService.start(this)
        @Suppress("DEPRECATION") window.addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
        title = text(26f, Color.WHITE, true)
        bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        wait = ProgressBar(this); note = text(19f, Ui.DIM, lines = 5).apply { gravity = Gravity.CENTER }
        grid = GridView(this).apply {
            numColumns = 7; horizontalSpacing = dp(6); verticalSpacing = dp(6); stretchMode = GridView.STRETCH_COLUMN_WIDTH
            selector = Ui.selector(context); clipToPadding = false; setPadding(0, dp(4), 0, dp(24)); isVerticalScrollBarEnabled = false; adapter = tiles
        }
        list = ListView(this).apply { divider = null; selector = Ui.selector(context); isVerticalScrollBarEnabled = false; clipToPadding = false; setPadding(0, 0, 0, dp(24)); adapter = lines }
        for (l in listOf<AbsListView>(grid, list)) {
            l.setOnItemClickListener { _, _, i, _ -> shown.getOrNull(i)?.let(::open) }
            l.setOnItemLongClickListener { _, _, i, _ -> shown.getOrNull(i)?.let(::choices); true }
            l.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, i: Int, id: Long) { page.at = i; selected(i) }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }
        pic = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_START }
        sideTitle = text(20f, Color.WHITE, true, 3); sideFacts = text(15f, Ui.ACCENT, lines = 2); story = text(15f, Ui.DIM, lines = 12)
        side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(24), 0, 0, 0)
            addView(pic, LinearLayout.LayoutParams(-1, dp(190)))
            addView(sideTitle, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            addView(sideFacts, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            addView(story, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        pad = letters()
        val body = LinearLayout(this).apply {
            addView(pad, LinearLayout.LayoutParams(dp(250), -1).apply { rightMargin = dp(20) })
            addView(FrameLayout(context).apply {
                addView(grid, FrameLayout.LayoutParams(-1, -1)); addView(list, FrameLayout.LayoutParams(-1, -1))
                addView(wait, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER)); addView(note, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
            }, LinearLayout.LayoutParams(0, -1, 1f))
            addView(side, LinearLayout.LayoutParams(dp(300), -1))
        }
        menu = PlayerMenu(this).apply { setBackgroundColor(Color.rgb(16, 32, 35)); onClose = { focusBody() } }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Ui.BACK)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(40), dp(24), dp(40), 0)
                addView(LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(title, LinearLayout.LayoutParams(0, -2, 1f)); addView(bar, LinearLayout.LayoutParams(-2, dp(44)).apply { leftMargin = dp(16) })
                }, LinearLayout.LayoutParams(-1, dp(48)).apply { bottomMargin = dp(10) })
                addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
            }, FrameLayout.LayoutParams(-1, -1))
            addView(menu, FrameLayout.LayoutParams(dp(380), -1, Gravity.END))
        })
        go(Page("", "home", "Library"))
    }

    private var left = false
    override fun onResume() {
        super.onResume()
        // Back from the player: how far each video was watched has changed.
        if (left) { left = false; if (page.kind != "search") load(true) }
    }
    override fun onStop() { super.onStop(); left = true; Pics.forget() }
    override fun onDestroy() { gen++; main.removeCallbacksAndMessages(null); io.shutdown(); facts.shutdown(); super.onDestroy() }

    // ---- going around ----

    private fun go(p: Page) {
        main.removeCallbacks(ask); stack.add(p)
        if (p.kind != "search") { draw(); return load(false) }
        gen++; loading = false; p.rows = p.top!!.rows.filter { it.kind.isNotEmpty() }; p.about = p.top!!.about; draw(); pad.requestFocus()
    }
    private fun back() {
        if (stack.size <= 1) return finish()
        stack.removeAt(stack.size - 1); page.placed = false; gen++; loading = false
        draw(); if (page.kind != "search") load(true)
    }

    /** Fills the open page. [quiet] keeps what is shown until the new list is there. */
    private fun load(quiet: Boolean) {
        val p = page; val g = ++gen
        loading = true
        if (!quiet || !p.ready) draw()
        io.execute {
            val r = runCatching { read(p) }
            main.post {
                if (g != gen || isDestroyed) return@post
                loading = false
                r.onSuccess { it() }.onFailure { p.error = it.message ?: "$it" }
                p.ready = true; draw()
            }
        }
    }

    /** Reads a page away from the screen's thread, and gives what puts it into [p]. */
    private fun read(p: Page): () -> Unit {
        when (p.kind) {
            "home" -> { val rows = homeRows(); return { p.rows = rows } }
            "live" -> {
                val d = Lib.channels(p.url, false); val e = d.optString("error")
                val rows = d.optJSONArray("channels").all().sortedBy { it.optBoolean("dead") }.map { Row(it.optString("name"), listOf(it.optString("group"), if (it.optBoolean("dead")) "did not answer when last tried" else "").filter { s -> s.isNotEmpty() }.joinToString(" · "), it.optString("url"), "channel", it, JSONObject().put("poster", it.optString("logo"))) }
                return { p.rows = rows; p.data = d; p.error = e }
            }
            else -> {
                val d = Lib.list(p.url, false); val e = d.optString("error")
                val rows = rowsOf(d)
                // The first page again after coming back would lose the pages loaded below it.
                return {
                    if (e.isNotEmpty() && p.rows.isNotEmpty()) toast(e)
                    else { if (p.data == null || !d.optBoolean("grid")) { p.rows = rows; p.more = d.optString("more") }; p.data = d; p.error = e; p.about = d.optJSONObject("about") ?: p.about; if (p.title.isEmpty() || e.isEmpty()) p.title = d.optString("title", p.title) }
                    if (p.about == null && e.isEmpty()) aboutFolder(p)
                }
            }
        }
    }

    private fun aboutFolder(p: Page) {
        if (!Tmdb.on || !likely(p.title, p.url)) return
        facts.execute { val m = Tmdb.meta(p.url); if (m.has("title")) main.post { p.about = m; if (!isDestroyed && page === p) { lines.notifyDataSetChanged(); selected(p.at) } } }
    }

    private fun rowsOf(d: JSONObject): List<Row> {
        val items = d.optJSONArray("items").all()
        val sorted = if (d.optBoolean("sorted")) items else items.sortedWith(compareBy<JSONObject> { !it.optBoolean("dir") }.thenComparator { a, b -> Lib.natural(a.getString("name"), b.getString("name")) })
        return sorted.map { o ->
            val u = o.getString("url")
            if (o.optBoolean("dir")) Row(o.getString("name"), stats(o), u, "dir", o, o.optJSONObject("meta")) else {
                val at = Positions.one(u); val left = at?.let { it.getLong(1) - it.getLong(0) } ?: 0
                val seen = o.optBoolean("watched") || (at != null && done(at))
                Row(Lib.episodeName(o.getString("name")), listOf(if (seen) "Watched" else if (at != null && at.getLong(0) > 0 && left > 0) "${clock(left)} left" else "", size(o.optLong("size")), o.optString("note")).filter { it.isNotEmpty() }.joinToString(" · "), u, "video", o)
            }
        }
    }

    private fun homeRows(): List<Row> {
        val h = Lib.home(); val out = ArrayList<Row>()
        val servers = h.optJSONArray("servers").all(); val roots = servers.map { it.getString("url") }
        val places = Positions.json()
        val going = places.keys().asSequence().filter { k -> roots.any { k.startsWith(it) } }.map { it to places.getJSONArray(it) }.filter { !done(it.second) && it.second.getLong(0) > 30_000 }
            .sortedByDescending { it.second.getLong(2) }.take(8).toList()
        if (going.isNotEmpty()) {
            out.add(Row("Continue watching"))
            going.forEach { (u, p) -> out.add(Row(Lib.fileTitle(u), "${clock(p.getLong(1) - p.getLong(0))} left", u, "video", JSONObject().put("url", u), Sites.known(u)?.let { JSONObject().put("poster", it.pic) })) }
        }
        val favs = h.optJSONArray("favs").all()
        favs.filter { it.optString("kind") != "channel" }.takeIf { it.isNotEmpty() }?.let { l ->
            out.add(Row("Favourites"))
            l.forEach { f -> val dir = f.optString("kind") == "dir"; out.add(Row(f.optString("title").ifEmpty { Lib.fileTitle(f.getString("url")) }, stats(f), f.getString("url"), if (dir) "dir" else "video", f.put("fav", true))) }
        }
        out.add(Row("Films and series"))
        servers.forEach { out.add(Row(it.getString("name"), it.getString("url"), it.getString("url"), "dir", it)) }
        if (servers.isEmpty()) out.add(Row("", "Add a file server in TV Link on a phone"))
        out.add(Row("Live TV"))
        if (favs.any { it.optString("kind") == "channel" }) out.add(Row("Favourite channels", "", "fav", "live"))
        if (h.optJSONArray("recentCh").all().isNotEmpty()) out.add(Row("Channels watched lately", "", "recent", "live"))
        if (h.optInt("mine") > 0) out.add(Row("My channels", "", "mine", "live"))
        h.optJSONArray("lists").all().forEach { out.add(Row(it.getString("name"), "${it.optInt("count")} channels", it.getString("url"), "live")) }
        h.optJSONArray("recent").all().takeIf { it.isNotEmpty() }?.let { l -> out.add(Row("Opened lately")); l.forEach { out.add(Row(it.getString("name"), stats(it), it.getString("url"), "dir", it)) } }
        return out
    }

    // ---- showing ----

    private fun draw() {
        val p = page; val top = p.top ?: p
        title.text = p.title.ifEmpty { Lib.clean(Lib.name(p.url)) }
        pad.visibility = if (p.kind == "search") View.VISIBLE else View.GONE
        typed.text = p.query.ifEmpty { " " }
        val posters = p.data?.optBoolean("grid") == true || (p.kind == "search" && top.data?.has("search") == true)
        grid.numColumns = if (p.kind == "search") 4 else 7
        grid.visibility = if (posters) View.VISIBLE else View.GONE
        list.visibility = if (posters) View.GONE else View.VISIBLE
        side.visibility = if (posters || p.kind == "search") View.GONE else View.VISIBLE
        shown = if (p.group.isEmpty()) p.rows else p.rows.filter { it.o.optString("group") == p.group }
        tiles.notifyDataSetChanged(); lines.notifyDataSetChanged()
        val busy = loading && shown.isEmpty()
        wait.visibility = if (busy) View.VISIBLE else View.GONE
        note.text = when { busy || shown.isNotEmpty() -> ""; p.error.isNotEmpty() -> p.error + "\n\nPress OK on “Try again”"; !p.ready -> ""; p.kind == "search" -> "Nothing found"; else -> "There is nothing here" }
        chips(p)
        if (menu.open) return
        val l: AbsListView = if (posters) grid else list
        if (shown.isNotEmpty()) {
            var i = p.at.coerceIn(shown.indices); while (i < shown.size - 1 && shown[i].kind.isEmpty()) i++
            // With room above, so the heading over it stays in sight.
            if (l.selectedItemPosition != i || !p.placed) { p.placed = true; if (l === list) list.setSelectionFromTop(i, if (i == 0) 0 else if (i == 1) dp(44) else dp(110)) else l.setSelection(i) }
            if (p.kind != "search" && !bar.hasFocus()) l.requestFocus()
            selected(i)
        } else { if (p.kind != "search" && !busy) bar.getChildAt(0)?.requestFocus(); clearSide() }
    }

    private fun focusBody() { if (page.kind == "search" && shown.isEmpty()) pad.requestFocus() else (if (grid.visibility == View.VISIBLE) grid else list).requestFocus() }

    private var chipsFor = ""
    private fun chips(p: Page) {
        val filters = p.data?.optJSONArray("filters").all() // a search looks in everything
        val groups = if (p.kind == "live") p.rows.map { it.o.optString("group") }.filter { it.isNotEmpty() }.distinct().sorted() else emptyList()
        val again = p.error.isNotEmpty() && p.rows.isEmpty()
        val key = "${System.identityHashCode(p)} ${p.ready} $again ${p.group} ${groups.size} " + filters.joinToString { it.optString("pick") }
        if (key == chipsFor) return // drawn again only when changed, or the remote would lose its place
        chipsFor = key
        val had = bar.focusedChild?.let(bar::indexOfChild) ?: -1
        bar.removeAllViews()
        fun add(s: String, f: () -> Unit) = bar.addView(chip(s, f), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
        if (again) add("Try again") { p.error = ""; load(false) }
        for (f in filters) add(f.optString("pick").ifEmpty { f.optString("name") }) {
            menu.show(f.optString("name"), f.optJSONArray("options").all().map { o -> PlayerMenu.Row(o.getString("name"), on = o.getString("name") == f.optString("pick")) {
                stack.removeAt(stack.size - 1); menu.close(); go(Page(o.getString("url"), "dir", p.title))
            } })
        }
        if (groups.size > 1) add(p.group.ifEmpty { "All groups" }) {
            menu.show("Groups", (listOf("") + groups).map { g -> PlayerMenu.Row(g.ifEmpty { "All groups" }, on = g == p.group) { p.group = g; p.at = 0; menu.close(); draw() } })
        }
        if (p.kind != "search" && p.kind != "home" && (p.data?.has("search") == true && p.data?.optBoolean("grid") == true || p.rows.size > 12)) add("Search") { go(Page(p.url, "search", "Search ${p.title}").apply { top = p; ready = true }) }
        if (had >= 0) bar.getChildAt(minOf(had, bar.childCount - 1))?.requestFocus()
    }

    private val lines = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(i: Int) = if (shown[i].kind.isEmpty()) 0 else 1
        override fun areAllItemsEnabled() = false
        override fun isEnabled(i: Int) = shown.getOrNull(i)?.kind?.isNotEmpty() == true
        override fun getView(i: Int, v: View?, parent: ViewGroup): View {
            val r = shown[i]
            if (r.kind.isEmpty()) return (v as? TextView ?: text(16f, Ui.ACCENT, true).apply { setPadding(dp(16), dp(16), dp(16), dp(4)) }).apply { text = r.name.ifEmpty { r.small } }
            val box = v as? LinearLayout ?: LinearLayout(this@LibraryActivity).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(9), dp(16), dp(9))
                addView(text(19f, Color.WHITE, lines = 2)); addView(text(14f, Ui.DIM))
                addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(4) })
            }
            val ep = if (r.kind == "video") page.about?.optJSONObject("episodes")?.optJSONObject(Lib.episodeKey(r.o.optString("name")))?.optString("name").orEmpty() else ""
            val at = if (r.kind == "video") Positions.one(r.url)?.takeIf { it.getLong(1) > 0 && it.getLong(0) > 0 && !done(it) } else null
            val seen = r.o.optBoolean("watched") || r.small.startsWith("All ")
            (box.getChildAt(0) as TextView).apply {
                val sign = when { seen -> "✓  "; r.kind == "video" || r.kind == "channel" -> "▶  "; else -> "" }
                text = sign + (if (ep.isEmpty()) r.name else r.name.substringBefore(" · ") + " · " + ep) + if (r.o.optBoolean("fav") && page.kind != "home") "  ★" else ""
                setTextColor(if (seen) Ui.DIM else Color.WHITE)
            }
            (box.getChildAt(1) as TextView).apply { text = r.small; visibility = if (r.small.isEmpty()) View.GONE else View.VISIBLE }
            (box.getChildAt(2) as ProgressBar).apply { visibility = if (at == null) View.GONE else View.VISIBLE; if (at != null) progress = (at.getLong(0) * 1000 / at.getLong(1)).toInt() }
            return box
        }
    }

    private val tiles = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, v: View?, parent: ViewGroup): View {
            val r = shown[i]
            val box = v as? LinearLayout ?: LinearLayout(this@LibraryActivity).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(6), dp(6), dp(6), dp(6))
                addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = Ui.round(context, Ui.CARD, 6); clipToOutline = true }, LinearLayout.LayoutParams(-1, dp(158)))
                addView(text(14f, Color.WHITE, lines = 1), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }); addView(text(12f, Ui.DIM))
            }
            Pics.show(box.getChildAt(0) as ImageView, small(r.meta?.optString("poster").orEmpty()), dp(105))
            (box.getChildAt(1) as TextView).text = r.name
            (box.getChildAt(2) as TextView).text = r.small.ifEmpty { facts(r.meta, false) }
            return box
        }
    }
    private fun small(u: String) = u.replace("/w342/", "/w185/")

    private val details = Runnable { showSide(shown.getOrNull(page.at) ?: return@Runnable) }
    private fun selected(i: Int) {
        val p = page
        if (grid.visibility == View.VISIBLE) { if (p.more.isNotEmpty() && i > shown.size - 15) further(p); return }
        // A heading cannot be chosen; the one above the first line is brought into view with it.
        main.removeCallbacks(details); main.postDelayed(details, 180)
    }

    /** The next part of a long list, asked for before its end is reached. */
    private fun further(p: Page) {
        val u = p.more; p.more = ""
        io.execute {
            val d = Lib.list(u, false)
            main.post {
                if (isDestroyed) return@post
                if (d.has("error")) { p.more = u; return@post } // the next move tries again
                val have = p.rows.mapTo(HashSet()) { it.url }
                p.rows = p.rows + rowsOf(d).filter { it.url !in have }; p.more = d.optString("more")
                if (page === p) { shown = p.rows; tiles.notifyDataSetChanged() }
            }
        }
    }

    private fun clearSide() { sideTitle.text = ""; sideFacts.text = ""; story.text = ""; Pics.show(pic, "", 1) }
    private fun showSide(r: Row) {
        if (side.visibility != View.VISIBLE) return
        val p = page; val about = p.about
        val ep = if (r.kind == "video") about?.optJSONObject("episodes")?.optJSONObject(Lib.episodeKey(r.o.optString("name"))) else null
        val m = r.meta ?: if (r.kind == "video" || (r.kind == "dir" && p.kind != "home")) about else null
        fun put(m: JSONObject?) {
            val still = ep?.optString("still").orEmpty()
            Pics.show(pic, still.ifEmpty { m?.optString("poster").orEmpty() }, dp(280))
            sideTitle.text = ep?.optString("name")?.ifEmpty { null } ?: m?.optString("title")?.ifEmpty { null } ?: r.name
            sideFacts.text = if (ep != null) about?.optString("title").orEmpty() else facts(m, true)
            story.text = ep?.optString("overview")?.ifEmpty { null } ?: m?.optString("overview").orEmpty()
        }
        put(m)
        if (r.kind == "dir" && r.meta == null && Tmdb.on && Sites.of(r.url) == null && likely(r.name, r.url)) facts.execute {
            if (shown.getOrNull(p.at) !== r) return@execute // moved on
            val t = Tmdb.meta(r.url); if (t.has("title")) main.post { if (!isDestroyed && page === p && shown.getOrNull(p.at) === r) put(t) }
        }
    }

    // ---- doing ----

    private fun open(r: Row) {
        when (r.kind) {
            "dir" -> go(Page(r.url, "dir", r.name))
            "live" -> go(Page(r.url, "live", r.name))
            "channel" -> { val p = page.top ?: page; val e = Playback.live(this, p.url, p.group, r.url); if (e.isNotEmpty()) toast(e) }
            "video" -> play(r, "now")
        }
    }

    /** Plays a video, and after it the ones that follow it in its folder. */
    private fun play(r: Row, at: String) {
        val vids = if (page.kind == "home" || at != "now") listOf(r) else shown.filter { it.kind == "video" }.let { l -> l.drop(l.indexOf(r)).take(50) }
        val items = vids.map { v -> Lib.item(v.url, v.o.optString("title").ifEmpty { Lib.fileTitle(v.url) }, v.o.optString("page"), 0, "TV") }
        if (at == "now") { Queue.dropAlong(); items.drop(1).forEach { it.along = true } }
        if (Queue.add(items, at) == 0) return toast("The queue is full")
        items.forEachIndexed { k, i -> Subtitles.attach(i, vids[k].o.optJSONArray("subs")) }
        if (at == "now") Playback.load(this) else toast(if (at == "next") "Plays next" else "Added to the queue")
    }

    private fun change(o: JSONObject) { val e = Lib.change(o); if (e.isNotEmpty()) toast(e); menu.close(); load(true) }

    private fun choices(r: Row) {
        if (r.kind.isEmpty()) return
        val l = ArrayList<PlayerMenu.Row>(); val fav = r.o.optBoolean("fav")
        fun op(name: String) = JSONObject().put("op", name).put("url", r.url)
        when (r.kind) {
            "video" -> {
                val at = Positions.one(r.url)?.takeIf { it.getLong(0) > 0 }; val seen = r.o.optBoolean("watched") || (at != null && done(at))
                l.add(PlayerMenu.Row("Play") { menu.close(); play(r, "now") })
                if (at != null && !seen) l.add(PlayerMenu.Row("Play from the start") { Lib.change(op("seen").put("v", false)); menu.close(); play(r, "now") })
                l.add(PlayerMenu.Row("Play next") { menu.close(); play(r, "next") })
                l.add(PlayerMenu.Row("Add to the queue") { menu.close(); play(r, "end") })
                l.add(PlayerMenu.Row(if (seen) "Mark not watched" else "Mark watched") { change(op("seen").put("v", !seen)) })
                l.add(PlayerMenu.Row(if (fav) "Remove from favourites" else "Add to favourites") { change(op(if (fav) "fav-" else "fav+").put("title", r.o.optString("title").ifEmpty { Lib.fileTitle(r.url) }).put("kind", "video")) })
            }
            "dir" -> {
                l.add(PlayerMenu.Row("Open") { menu.close(); open(r) })
                l.add(PlayerMenu.Row(if (fav) "Remove from favourites" else "Add to favourites") { change(op(if (fav) "fav-" else "fav+").put("title", r.name).put("kind", "dir")); if (page.data?.optBoolean("grid") == true) r.o.put("fav", !fav) })
            }
            "channel" -> {
                l.add(PlayerMenu.Row("Play") { menu.close(); open(r) })
                l.add(PlayerMenu.Row(if (fav) "Remove from favourites" else "Add to favourites") { change(op(if (fav) "fav-" else "fav+").put("title", r.name).put("kind", "channel").put("logo", r.o.optString("logo")).put("group", r.o.optString("group")).put("web", r.o.optBoolean("web"))) })
            }
            else -> return
        }
        menu.show(r.name, l)
    }

    // ---- searching: this TV has no keyboard on the screen while TV Link's is chosen, so the letters are here ----

    private fun letters() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; visibility = View.GONE
        typed = text(22f, Color.WHITE, true).apply { setPadding(dp(12), dp(8), dp(12), dp(8)); background = Ui.round(context, Ui.CARD); ellipsize = TextUtils.TruncateAt.START; setSingleLine() }
        addView(typed, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        addView(GridLayout(context).apply {
            columnCount = 6
            fun key(s: String, span: Int, f: () -> Unit) = addView(chip(s, f).apply { textSize = 18f; setPadding(0, 0, 0, 0) }, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, span)).apply {
                width = dp(41 * span - 5); height = dp(38); setMargins(0, 0, dp(5), dp(5)) })
            ("ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789").forEach { ch -> key("$ch", 1) { type(page.query + ch.lowercase()) } }
            key("Space", 2) { if (page.query.isNotEmpty() && !page.query.endsWith(" ")) type(page.query + " ") }
            key("⌫", 2) { type(page.query.dropLast(1)) }
            key("Clear", 2) { type("") }
        })
    }

    private val ask = Runnable { find() }
    private fun type(q: String) { val p = page; if (p.kind != "search") return; p.query = q; typed.text = q.ifEmpty { " " }; main.removeCallbacks(ask); main.postDelayed(ask, if (p.top?.data?.has("search") == true) 600 else 150) }

    private fun find() {
        val p = page; val top = p.top ?: return; if (p.kind != "search") return
        val q = p.query.trim(); p.at = 0
        val site = top.data?.optString("search").orEmpty()
        if (site.isEmpty() || q.isEmpty()) {
            val words = q.lowercase().split(' ').filter { it.isNotEmpty() }
            p.rows = top.rows.filter { r -> r.kind.isNotEmpty() && words.all { it in r.name.lowercase() } }
            gen++; loading = false; draw(); return
        }
        val g = ++gen; loading = true; p.rows = emptyList(); draw()
        io.execute {
            val d = Lib.list(site + java.net.URLEncoder.encode(q, "UTF-8"), false); val rows = rowsOf(d)
            main.post { if (g != gen || isDestroyed) return@post; loading = false; p.error = d.optString("error"); p.rows = rows; p.ready = true; draw() }
        }
    }

    // ---- the remote ----

    private var held = false
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        // Holding OK: remotes send the key again and again while it is down.
        if (e.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || e.keyCode == KeyEvent.KEYCODE_ENTER) {
            if (e.action == KeyEvent.ACTION_UP && held) { held = false; return true }
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) held = false
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount > 0) {
                if (!held && !menu.open && (list.hasFocus() || grid.hasFocus())) { held = true; list.isPressed = false; grid.isPressed = false; shown.getOrNull(page.at)?.let(::choices) }
                return true
            }
        }
        if (menu.open) { if (menu.key(e)) return true }
        else if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
            if (e.keyCode == KeyEvent.KEYCODE_MENU) { shown.getOrNull(page.at)?.let(::choices); return true }
            // Letters from a keyboard, or typed on the phone.
            if (page.kind == "search") {
                if (e.keyCode == KeyEvent.KEYCODE_DEL) { type(page.query.dropLast(1)); return true }
                val ch = e.unicodeChar.toChar()
                if (ch.isLetterOrDigit() || (ch == ' ' && page.query.isNotEmpty())) { type(page.query + ch.lowercase()); return true }
            }
        }
        return super.dispatchKeyEvent(e)
    }
    @Deprecated("Deprecated in Java") override fun onBackPressed() = back()

    // ---- small things ----

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun JSONArray?.all(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }
    private fun done(p: JSONArray) = p.getLong(1) > 0 && p.getLong(0) >= p.getLong(1) - maxOf(15_000, p.getLong(1) / 33)
    private fun clock(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
    private fun size(b: Long) = when { b <= 0 -> ""; b >= 1_000_000_000 -> "%.1f GB".format(b / 1e9); else -> "${b / 1_000_000} MB" }
    private fun stats(o: JSONObject): String { val s = o.optJSONArray("stats") ?: return ""; val n = s.optInt(0); val w = s.optInt(1); return when { n == 0 -> ""; w == 0 -> "$n video${if (n == 1) "" else "s"}"; w >= n -> "All $n watched"; else -> "$w of $n watched" } }
    private fun likely(name: String, url: String) = Regex("\\((19|20)\\d{2}\\)").containsMatchIn(name) || url.contains("tmdb-", true) || Regex("^(season|series|s)\\s*\\d", RegexOption.IGNORE_CASE).containsMatchIn(name)
    private fun facts(m: JSONObject?, all: Boolean): String {
        if (m == null) return ""
        val g = m.optJSONArray("genres")
        return listOfNotNull(m.optString("year").takeIf { it.isNotEmpty() }, m.optDouble("rating", 0.0).takeIf { it > 0 }?.let { "★ %.1f".format(it) }, m.optInt("minutes").takeIf { it > 0 && all }?.let { "${it / 60}h ${it % 60}m".removePrefix("0h ") },
            m.optString("quality").takeIf { it.isNotEmpty() }, "Series".takeIf { m.optString("kind") == "tv" && !all }, if (all && g != null && g.length() > 0) (0 until minOf(3, g.length())).joinToString(", ") { g.optString(it) } else null).joinToString(" · ")
    }
}
