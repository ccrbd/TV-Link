package com.tvlink.phone

import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * The Library tab: folders on file servers (like the ISP's) and live TV channels. The TV fetches the lists and keeps
 * the servers, favourites and what was watched, so every phone sees the same, at home or away.
 */
@Composable
fun OnlineScreen() {
    var part by rememberSaveable { mutableIntStateOf(0) }
    Column {
        Row(Modifier.hideUp(1).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(part == 0, { part = 0 }, { Text("Files") }, leadingIcon = { Icon(Icons.Rounded.Dns, null, Modifier.size(18.dp)) })
            FilterChip(part == 1, { part = 1 }, { Text("Live TV") }, leadingIcon = { Icon(Icons.Rounded.LiveTv, null, Modifier.size(18.dp)) })
        }
        if (part == 0) FilesPane() else LivePane()
    }
}

internal fun JSONArray?.objs(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }
private fun lsPath(u: String, fresh: Boolean = false) = "/api/ls?u=" + Uri.encode(u) + if (fresh) "&r=1" else ""

private val EXT = Regex("\\.[A-Za-z0-9]{2,4}$")
private val EP = Regex("^(.*?)[ ._-]+(S\\d{1,2}E\\d{1,4}(?:-?E\\d{1,4})?)[ ._-]*(.*)$", RegexOption.IGNORE_CASE)
/** "The Orville (2017) - S01E01 - Old Wounds.mp4" in its folder shows as "S01E01 · Old Wounds". */
fun episodeName(file: String): String {
    val n = file.replace(EXT, "").let { if (!it.contains(' ')) it.replace('.', ' ').replace('_', ' ') else it }
    val m = EP.find(n) ?: return n
    val rest = m.groupValues[3].trim(' ', '-', '.')
    return if (rest.isEmpty()) m.groupValues[2].uppercase() else "${m.groupValues[2].uppercase()} · $rest"
}
/** A whole name, for lists outside the folder: "The Orville (2017) · S01E01 · Old Wounds". */
fun fileTitle(url: String): String {
    val n = Uri.decode(url.trimEnd('/').substringAfterLast('/')).replace(EXT, "").let { if (!it.contains(' ')) it.replace('.', ' ').replace('_', ' ') else it }
    val m = EP.find(n) ?: return n
    return listOf(m.groupValues[1].trim(' ', '-'), m.groupValues[2].uppercase(), m.groupValues[3].trim(' ', '-')).filter { it.isNotEmpty() }.joinToString(" · ")
}

/** "s1e2" in a file's name as "S01E02", the way details are kept; empty when it is no episode. */
fun episodeKey(file: String): String = EP.find(file.replace(EXT, ""))?.let { m -> Regex("(\\d+)\\D+(\\d+)").find(m.groupValues[2]) }
    ?.let { "S%02dE%02d".format(it.groupValues[1].toInt(), it.groupValues[2].toInt()) } ?: ""

/** A video for the queue. Sites that are no plain folders say themselves how it is called, and where more about it is told. */
private fun playItem(o: JSONObject) = JSONObject().put("url", o.getString("url")).put("title", o.optString("title").ifEmpty { fileTitle(o.getString("url")) }).put("subs", o.optJSONArray("subs") ?: JSONArray()).put("page", o.optString("page"))

// ---- files ----

@Composable
private fun FilesPane() {
    val scope = rememberCoroutineScope()
    val link by Tv.link.collectAsState()
    var stack by rememberSaveable { mutableStateOf(listOf<String>()) }
    var home by remember { mutableStateOf<JSONObject?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var adding by remember { mutableStateOf(false) }
    LaunchedEffect(link, tick, stack.isEmpty()) { if (link == Link.ON && stack.isEmpty()) Tv.lib("/api/lib")?.let { home = it } }
    BackHandler(stack.isNotEmpty()) { stack = stack.dropLast(1) }
    fun change(o: JSONObject) = scope.launch {
        val r = Tv.lib("/api/lib", o)
        if (r == null) Tv.messages.tryEmit("The TV did not answer") else { home = r; r.optString("error").takeIf { it.isNotEmpty() }?.let { Tv.messages.tryEmit(it) } }
        if (o.optString("op") == "tmdb") { Meta.clear(); if (r?.optString("error").isNullOrEmpty() && r != null) Tv.messages.tryEmit(if (r.optBoolean("tmdb")) "Posters and details are on" else "Posters and details are off") }
        tick++
    }
    if (stack.isNotEmpty()) { Folder(stack.last(), { stack = stack + it }, { stack = stack.dropLast(1) }, { stack = stack.dropLast(1) + it }, ::change); return }

    val h = home
    val places by Tv.places.collectAsState()
    if (h == null) { Box(Modifier.fillMaxSize(), Alignment.Center) { if (link == Link.ON) CircularProgressIndicator() else Text("Not connected to the TV") }; return }
    val servers = h.optJSONArray("servers").objs()
    val roots = servers.map { it.getString("url") }
    val going = places.filter { (k, p) -> roots.any { k.startsWith(it) } && !p.done && p.pos > 30_000 }.toList().sortedByDescending { it.second.at }.take(12)
    val favs = h.optJSONArray("favs").objs().filter { it.optString("kind") != "channel" }
    val recent = h.optJSONArray("recent").objs()
    val rows = rememberLazyListState(); Follow(rows)
    LazyColumn(Modifier.fillMaxSize(), rows, contentPadding = PaddingValues(bottom = 16.dp)) {
        if (going.isNotEmpty()) item("go") {
            Text("Continue watching", Modifier.padding(16.dp, 12.dp, 16.dp, 8.dp), style = MaterialTheme.typography.titleSmall)
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(going, { it.first }) { (u, p) ->
                    val known = h.optJSONObject("names")?.optJSONObject(u); val name = known?.optString("title").orEmpty().ifEmpty { fileTitle(u) }
                    Column(Modifier.width(168.dp).clip(RoundedCornerShape(8.dp)).clickable { Tv.playFiles(listOf(JSONObject().put("url", u).put("title", name)), "now") }) {
                        Box(Modifier.width(168.dp).height(80.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                            val pic = known?.optString("pic").orEmpty(); val ink = if (pic.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else Color.White
                            if (pic.isNotEmpty()) { Pic(pic, 300, Modifier.fillMaxSize()); Box(Modifier.fillMaxSize().background(Color(0x73000000))) }
                            Icon(Icons.Rounded.PlayArrow, null, Modifier.align(Alignment.Center).size(36.dp), tint = ink)
                            Text("${clock(p.len - p.pos)} left", Modifier.align(Alignment.TopEnd).padding(6.dp), style = MaterialTheme.typography.labelSmall, color = ink)
                            Progress(p, Modifier.align(Alignment.BottomStart))
                        }
                        Text(name, Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (favs.isNotEmpty()) {
            item("fh") { Header("Favourites") }
            items(favs, { "f" + it.getString("url") }) { f ->
                val dir = f.optString("kind") == "dir"
                Line(if (dir) Icons.Rounded.Folder else Icons.Rounded.PlayArrow, f.optString("title"), stats(f), {
                    if (dir) stack = listOf(f.getString("url")) else Tv.playFiles(listOf(JSONObject().put("url", f.getString("url")).put("title", f.optString("title"))), "now")
                }) { IconButton({ change(JSONObject().put("op", "fav-").put("url", f.getString("url"))) }) { Icon(Icons.Rounded.Star, "Remove from favourites", tint = MaterialTheme.colorScheme.primary) } }
            }
        }
        item("sh") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Header("Servers") }
                TextButton({ adding = true }, Modifier.padding(end = 8.dp)) { Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Text("Add", Modifier.padding(start = 4.dp)) }
            }
        }
        item("tmdb") {
            var ask by remember { mutableStateOf(false) }
            val on = h.optBoolean("tmdb")
            Line(Icons.Rounded.Movie, if (on) "Posters and details: on" else "Show posters, story and rating", if (on) "From TMDB. Tap to change the key" else "Needs a free TMDB key", { ask = true }) {}
            if (ask) KeyDialog(on) { k -> ask = false; if (k != null) change(JSONObject().put("op", "tmdb").put("key", k)) }
        }
        if (servers.isEmpty()) item("sn") { Text("Add the address of a file server, such as your internet provider's.", Modifier.padding(16.dp, 0.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(servers, { "s" + it.getString("url") }) { s ->
            var ask by remember { mutableStateOf(false) }
            Line(Icons.Rounded.Dns, s.getString("name"), s.getString("url"), { stack = listOf(s.getString("url")) }, hold = { ask = true }) {}
            if (ask) AlertDialog({ ask = false }, { TextButton({ ask = false; change(JSONObject().put("op", "server-").put("url", s.getString("url"))) }) { Text("Remove") } },
                dismissButton = { TextButton({ ask = false }) { Text("Cancel") } }, title = { Text("Remove ${s.getString("name")}?") },
                text = { Text("Only the server goes from the list. What was watched is kept.") })
        }
        if (recent.isNotEmpty()) {
            item("rh") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Header("Opened lately") }
                    TextButton({ change(JSONObject().put("op", "recent-")) }, Modifier.padding(end = 8.dp)) { Text("Clear") }
                }
            }
            items(recent, { "r" + it.getString("url") }) { r -> Line(Icons.Rounded.History, r.getString("name"), stats(r), { stack = listOf(r.getString("url")) }) {} }
        }
    }
    if (adding) AddDialog("Add a file server", "Name, such as ISP files", "https://…", "Add") { n, u -> adding = false; if (u != null) change(JSONObject().put("op", "server+").put("name", n).put("url", u)) }
}

internal fun stats(o: JSONObject): String {
    val s = o.optJSONArray("stats") ?: return ""
    val n = s.optInt(0); val w = s.optInt(1)
    return when { n == 0 -> ""; w == 0 -> "$n video${if (n == 1) "" else "s"}"; w >= n -> "All $n watched"; else -> "$w of $n watched" }
}

@Composable private fun Header(t: String) = Text(t, Modifier.padding(16.dp, 16.dp, 16.dp, 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

@Composable
private fun Progress(p: Place?, modifier: Modifier) {
    if (p == null || p.len <= 0 || p.pos <= 0) return
    Box(modifier.fillMaxWidth().height(3.dp).background(Color(0x80000000))) { Box(Modifier.fillMaxHeight().fillMaxWidth(if (p.done) 1f else p.part).background(MaterialTheme.colorScheme.primary)) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Line(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, sub: String, tap: () -> Unit, hold: (() -> Unit)? = null, end: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = tap, onLongClick = hold).padding(16.dp, 10.dp, 4.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.padding(start = 16.dp).weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        end()
    }
}

/** One folder of a server: its folders, then its videos, each with how much was watched. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Folder(url: String, open: (String) -> Unit, up: () -> Unit, instead: (String) -> Unit, change: (JSONObject) -> kotlinx.coroutines.Job) {
    val scope = rememberCoroutineScope()
    val c = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { c.getSharedPreferences("ui", 0) }
    var data by remember(url) { mutableStateOf<JSONObject?>(null) }
    var failed by remember(url) { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    var fresh by remember { mutableStateOf(false) }
    var q by rememberSaveable(url) { mutableStateOf("") }
    var newest by remember { mutableStateOf(prefs.getBoolean("libNewest", false)) }
    val places by Tv.places.collectAsState()
    val tmdb by produceState(Meta.cached(url), url) { if (value == null) value = Meta.get(url) }
    val meta = data?.optJSONObject("about") ?: tmdb
    val site = remember(url, data) { data?.takeIf { it.optBoolean("grid") }?.let { d -> SiteList.kept.get(url)?.takeIf { !it.old && !d.optBoolean("again") } ?: SiteList(d).also { SiteList.kept.put(url, it) } } }
    LaunchedEffect(url, tick) {
        val again = fresh; val r = Tv.lib(lsPath(url, fresh))?.put("again", again); fresh = false
        if (r == null) failed = "The TV did not answer" else if (r.has("error")) failed = r.getString("error") else { data = r; failed = "" }
    }
    fun act(o: JSONObject) { scope.launch { change(o).join(); tick++ } } // the list again once the TV has it
    val d = data
    Column {
        Row(Modifier.hideUp(2).padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(up) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text(d?.optString("title") ?: Uri.decode(url.trimEnd('/').substringAfterLast('/')).takeIf { !it.endsWith(".html") }.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (d != null) {
                val fav = d.optBoolean("fav")
                IconButton({ act(JSONObject().put("op", if (fav) "fav-" else "fav+").put("url", url).put("title", d.optString("title")).put("kind", "dir")) }) {
                    Icon(if (fav) Icons.Rounded.Star else Icons.Rounded.StarBorder, if (fav) "Remove from favourites" else "Add to favourites", tint = if (fav) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                }
                Box {
                    var menu by remember { mutableStateOf(false) }
                    IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                    val vids = d.optJSONArray("items").objs().filter { !it.optBoolean("dir") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Play all") }, { menu = false; Tv.playFiles(vids.map { playItem(it) }, "now") }, enabled = vids.isNotEmpty())
                        DropdownMenuItem({ Text("Add all to the queue") }, { menu = false; Tv.playFiles(vids.map { playItem(it) }, "end") }, enabled = vids.isNotEmpty())
                        DropdownMenuItem({ Text("Mark all watched") }, { menu = false; act(JSONObject().put("op", "seen").put("v", true).put("urls", JSONArray(vids.map { it.getString("url") }))) }, enabled = vids.isNotEmpty())
                        DropdownMenuItem({ Text("Mark all not watched") }, { menu = false; act(JSONObject().put("op", "seen").put("v", false).put("urls", JSONArray(vids.map { it.getString("url") }))) }, enabled = vids.isNotEmpty())
                        DropdownMenuItem({ Text(if (newest) "Sort by name" else "Newest first") }, { menu = false; newest = !newest; prefs.edit().putBoolean("libNewest", newest).apply() }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Sort, null) })
                        DropdownMenuItem({ Text("Look again on the server") }, { menu = false; fresh = true; tick++ }, leadingIcon = { Icon(Icons.Rounded.Refresh, null) })
                    }
                }
            }
        }
        if (d == null) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                if (failed.isEmpty()) CircularProgressIndicator()
                else Column(horizontalAlignment = Alignment.CenterHorizontally) { Text(failed, Modifier.padding(24.dp)); Button({ failed = ""; tick++ }) { Text("Try again") } }
            }
            return
        }
        if (site != null) {
            SiteGrid(site, open, instead) { e ->
                val fav = e.optBoolean("fav")
                e.put("fav", !fav); site.rows = site.rows.toList(); Tv.messages.tryEmit(if (fav) "Removed from favourites" else "Added to favourites")
                change(JSONObject().put("op", if (fav) "fav-" else "fav+").put("url", e.getString("url")).put("title", e.getString("name")).put("kind", "dir"))
            }
            return
        }
        val all = d.optJSONArray("items").objs()
        val shown = remember(d, q, newest) {
            all.filter { matches(q, it.getString("name")) }.let { l -> if (d.optBoolean("sorted")) l else l.sortedWith(compareBy<JSONObject> { !it.optBoolean("dir") }.thenComparator { a, b ->
                if (newest) b.optString("date").compareTo(a.optString("date")) else natural(a.getString("name"), b.getString("name"))
            }) }
        }
        val videos = shown.filter { !it.optBoolean("dir") }
        if (all.size > 12) SearchField(q, "Search ${all.size} here", Modifier.hideUp(3).padding(horizontal = 16.dp)) { q = it }
        val list = rememberLazyListState()
        Box(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = 16.dp)) {
                meta?.takeIf { it.has("title") && q.isEmpty() }?.let { m -> item("about") { About(m) } }
                if (shown.isEmpty()) item("none") { Text(if (all.isEmpty()) "This folder is empty" else "Nothing found", Modifier.fillMaxWidth().padding(32.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                items(shown, { it.getString("url") }) { e ->
                    val u = e.getString("url")
                    if (e.optBoolean("dir")) {
                        val st = stats(e); val done = st.startsWith("All")
                        val m = if (Meta.likely(e.getString("name"), u)) produceState(Meta.cached(u), u) { if (value == null) value = Meta.get(u) }.value else null
                        if (m?.optString("poster").isNullOrEmpty()) Line(if (done) Icons.Rounded.CheckCircle else Icons.Rounded.Folder, e.getString("name"), listOf(st, e.optString("date").take(10)).filter { it.isNotEmpty() }.joinToString(" · "), { open(u) }) {
                            if (e.optBoolean("fav")) Icon(Icons.Rounded.Star, "Favourite", Modifier.padding(12.dp).size(18.dp), tint = MaterialTheme.colorScheme.primary)
                        } else PosterRow(e.getString("name"), m!!, st, done, e.optBoolean("fav")) { open(u) }
                    } else {
                        val p = places[u]?.takeIf { it.len > 0 && it.pos > 0 }
                        val watched = e.optBoolean("watched") || p?.done == true
                        var menu by remember { mutableStateOf(false) }
                        val from = videos.indexOf(e)
                        fun play(at: String) = Tv.playFiles((if (at == "now") videos.drop(from).take(50) else listOf(e)).map { playItem(it) }, at)
                        Box {
                            Row(Modifier.fillMaxWidth().combinedClickable(onClick = { play("now") }, onLongClick = { menu = true }).padding(16.dp, 8.dp, 4.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                val ep = meta?.optJSONObject("episodes")?.optJSONObject(episodeKey(e.getString("name")))
                                Box(Modifier.size(if (ep != null) 96.dp else 56.dp, if (ep != null) 54.dp else 40.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                                    ep?.optString("still")?.takeIf { it.isNotEmpty() }?.let { Pic(it, 300, Modifier.fillMaxSize(), ContentScale.Crop) }
                                    Icon(if (watched) Icons.Rounded.CheckCircle else Icons.Rounded.PlayArrow, if (watched) "Watched" else null, Modifier.align(Alignment.Center),
                                        tint = if (watched) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (!watched) Progress(p, Modifier.align(Alignment.BottomStart))
                                }
                                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                    Text(ep?.optString("name")?.takeIf { it.isNotEmpty() }?.let { "${episodeName(e.getString("name")).substringBefore(" · ")} · $it" } ?: episodeName(e.getString("name")), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        color = if (watched) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                                    Text(listOfNotNull(
                                        p?.takeIf { !watched }?.let { "${clock(it.len - it.pos)} left" },
                                        e.optLong("size").takeIf { it > 0 }?.let { bytes(it) },
                                        e.optString("note").takeIf { it.isNotEmpty() },
                                        e.optString("date").take(10).takeIf { it.isNotEmpty() },
                                        "subtitles".takeIf { (e.optJSONArray("subs")?.length() ?: 0) > 0 },
                                    ).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton({ play("end") }) { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add to queue") }
                            }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem({ Text("Play, then the ones after it") }, { menu = false; play("now") })
                                if (p != null && !watched) DropdownMenuItem({ Text("Play from the start") }, { menu = false; act(JSONObject().put("op", "seen").put("v", false).put("url", u)); play("now") })
                                DropdownMenuItem({ Text("Play next") }, { menu = false; play("next") })
                                DropdownMenuItem({ Text("Add to the queue") }, { menu = false; play("end") })
                                DropdownMenuItem({ Text(if (watched) "Mark not watched" else "Mark watched") }, { menu = false; act(JSONObject().put("op", "seen").put("v", !watched).put("url", u)) })
                                val fav = e.optBoolean("fav")
                                DropdownMenuItem({ Text(if (fav) "Remove from favourites" else "Add to favourites") }, { menu = false; act(JSONObject().put("op", if (fav) "fav-" else "fav+").put("url", u).put("title", e.optString("title").ifEmpty { fileTitle(u) }).put("kind", "video")) })
                            }
                        }
                    }
                }
            }
            ScrollBar(list)
        }
    }
}

/** "Episode 2" before "Episode 10". */
private fun natural(a: String, b: String): Int {
    val ra = Regex("\\d+|\\D+").findAll(a.lowercase()).map { it.value }.toList(); val rb = Regex("\\d+|\\D+").findAll(b.lowercase()).map { it.value }.toList()
    for (i in 0 until minOf(ra.size, rb.size)) {
        val x = ra[i]; val y = rb[i]
        val c = if (x[0].isDigit() && y[0].isDigit()) (x.toBigIntegerOrNull() ?: java.math.BigInteger.ZERO).compareTo(y.toBigIntegerOrNull() ?: java.math.BigInteger.ZERO) else x.compareTo(y)
        if (c != 0) return c
    }
    return ra.size - rb.size
}

@Composable
private fun AddDialog(title: String, nameHint: String, urlHint: String, ok: String, note: String = "", other: Pair<String, () -> Unit>? = null, done: (String, String?) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    val good = url.trim().let { it.startsWith("http://", true) || it.startsWith("https://", true) }
    AlertDialog({ done("", null) }, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), placeholder = { Text(nameHint) }, singleLine = true)
            OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), placeholder = { Text(urlHint) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                isError = url.isNotBlank() && !good, supportingText = { if (url.isNotBlank() && !good) Text("Starts with http:// or https://") })
        }
    }, confirmButton = { TextButton({ done(name.trim(), url.trim()) }, enabled = good) { Text(ok) } },
        dismissButton = { Row { other?.let { (t, f) -> TextButton(f) { Text(t) } }; TextButton({ done("", null) }) { Text("Cancel") } } })
}

// ---- live TV ----

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LivePane() {
    val c = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { c.getSharedPreferences("ui", 0) }
    val scope = rememberCoroutineScope()
    val link by Tv.link.collectAsState()
    var home by remember { mutableStateOf<JSONObject?>(null) }
    var list by rememberSaveable { mutableStateOf(prefs.getString("liveList", "") ?: "") }
    var group by rememberSaveable { mutableStateOf("") }
    var q by rememberSaveable { mutableStateOf("") }
    var chans by remember { mutableStateOf<List<JSONObject>?>(null) }
    var failed by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    var fresh by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var drop by remember { mutableStateOf<JSONObject?>(null) }
    var trying by remember { mutableStateOf(false) }
    LaunchedEffect(link, tick) { if (link == Link.ON) Tv.lib("/api/lib")?.let { home = it } }
    val h = home
    val lists = h?.optJSONArray("lists").objs()
    val tabs = buildList {
        add("fav" to "Favourites"); add("recent" to "Recent")
        if ((h?.optInt("mine") ?: 0) > 0) add("mine" to "My channels")
        lists.forEach { add(it.getString("url") to "${it.getString("name")} (${it.optInt("count")})") }
    }
    val sel = list.takeIf { l -> tabs.any { it.first == l } } ?: tabs.getOrNull(3)?.first ?: tabs.getOrNull(2)?.first ?: "fav"
    val isList = lists.any { it.getString("url") == sel }
    LaunchedEffect(sel, tick, link) {
        if (link != Link.ON) return@LaunchedEffect
        failed = ""
        val r = Tv.lib("/api/ch?l=" + Uri.encode(sel) + if (fresh) "&r=1" else ""); fresh = false
        if (r == null) failed = "The TV did not answer" else if (r.has("error")) failed = r.getString("error") else {
            // Channels that did not answer when the TV last tried them go to the end.
            chans = r.optJSONArray("channels").objs().sortedBy { it.optBoolean("dead") }
            trying = r.optBoolean("trying")
            if (trying) { kotlinx.coroutines.delay(15_000); tick++ } // the TV is trying them now: look again soon
        }
    }
    fun change(o: JSONObject, after: () -> Unit = {}) = scope.launch {
        busy = true
        val r = Tv.lib("/api/lib", o); busy = false
        if (r == null) Tv.messages.tryEmit("The TV did not answer") else { home = r; r.optString("error").takeIf { it.isNotEmpty() }?.let { Tv.messages.tryEmit(it) } ?: after() }
        tick++
    }
    val land = landscape()
    val all = chans
    val groups = remember(all) { all.orEmpty().map { it.optString("group") }.filter { it.isNotEmpty() }.distinct().sorted() }
    // The lists, groups and search: fixed above the channels upright; sideways they scroll away with them, for room.
    val head: @Composable () -> Unit = {
        Column {
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(tabs, { it.first }) { (id, name) ->
                FilterChip(sel == id, { list = id; group = ""; q = ""; prefs.edit().putString("liveList", id).apply() }, { Text(name, maxLines = 1) })
            }
            item("add") { AssistChip({ adding = true }, { Text("Add") }, leadingIcon = { Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)) }) }
        }
        if (groups.size > 1) LazyRow(Modifier.padding(top = 4.dp), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item("all") { FilterChip(group.isEmpty(), { group = "" }, { Text("All") }) }
            items(groups, { it }) { g -> FilterChip(group == g, { group = g }, { Text(g, maxLines = 1) }) }
        }
        if ((all?.size ?: 0) > 12) SearchField(q, "Search ${all!!.size} channels", Modifier.padding(16.dp, 4.dp)) { q = it }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (trying && !busy) Text("The TV is checking which channels work…", Modifier.padding(16.dp, 2.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    Column {
        if (!land) Box(Modifier.hideUp(2)) { head() }
        val shown = remember(all, group, q) { all.orEmpty().filter { (group.isEmpty() || it.optString("group") == group) && matches(q, it.optString("name"), it.optString("group")) } }
        val st = rememberLazyListState()
        Box(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), st, contentPadding = PaddingValues(bottom = 16.dp)) {
                if (land) item("head") { head() }
                when {
                    link != Link.ON -> item("off") { Text("Not connected to the TV", Modifier.padding(32.dp)) }
                    failed.isNotEmpty() -> item("err") { Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) { Text(failed); Button({ tick++ }, Modifier.padding(top = 12.dp)) { Text("Try again") } } }
                    all == null -> item("wait") { Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { CircularProgressIndicator() } }
                    shown.isEmpty() -> item("none") {
                        Text(when {
                            all.isNotEmpty() -> "Nothing found"
                            sel == "fav" -> "Channels you mark with a star show here. Add a channel list (M3U) or one channel's link with Add."
                            sel == "recent" -> "Channels you played lately show here."
                            else -> "No channels"
                        }, Modifier.fillMaxWidth().padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    else -> items(shown, { it.getString("url") + it.optString("group") + it.optString("name") }) { ch ->
                        val fav = ch.optBoolean("fav")
                        val dead = ch.optBoolean("dead"); val web = ch.optBoolean("web")
                        var menu by remember { mutableStateOf(false) }
                        Box {
                            Row(Modifier.fillMaxWidth().combinedClickable(onClick = { Tv.live(sel, if (isList) group else "", ch.getString("url"), ch.optString("name")) }, onLongClick = { menu = true })
                                .padding(16.dp, 6.dp, 4.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.alpha(if (dead) 0.4f else 1f)) { Logo(ch.optString("logo"), ch.optString("name")) }
                                Column(Modifier.padding(start = 12.dp).weight(1f).alpha(if (dead) 0.55f else 1f)) {
                                    Text(ch.optString("name"), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val about = listOfNotNull(
                                        "Not working now".takeIf { dead },
                                        ("Live page on " + host(ch.getString("url"))).takeIf { web },
                                        ch.optString("group").takeIf { it.isNotEmpty() && group.isEmpty() },
                                    ).joinToString(" · ")
                                    if (about.isNotEmpty()) Text(about, style = MaterialTheme.typography.bodySmall, color = if (dead) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                }
                                IconButton({ change(JSONObject().put("op", if (fav) "fav-" else "fav+").put("url", ch.getString("url")).put("title", ch.optString("name")).put("kind", "channel").put("logo", ch.optString("logo")).put("group", ch.optString("group")).put("web", web)) }) {
                                    Icon(if (fav) Icons.Rounded.Star else Icons.Rounded.StarBorder, if (fav) "Remove from favourites" else "Add to favourites", tint = if (fav) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                                }
                            }
                            DropdownMenu(menu, { menu = false }) {
                                if (sel == "mine") DropdownMenuItem({ Text("Remove this channel") }, { menu = false; change(JSONObject().put("op", "ch-").put("url", ch.getString("url"))) })
                                if (!web) DropdownMenuItem({ Text("Add to the queue") }, { menu = false; Tv.playFiles(listOf(JSONObject().put("url", ch.getString("url")).put("title", ch.optString("name"))), "end") })
                            }
                        }
                    }
                }
                if (isList && all != null) item("upd") {
                    val dead = all.count { it.optBoolean("dead") }
                    Column(Modifier.padding(horizontal = 8.dp)) {
                        if (dead > 0) Text("$dead channel${if (dead == 1) "" else "s"} did not work when the TV last tried. Links like these often stop; get the list again later.",
                            Modifier.padding(8.dp, 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row {
                            if (sel.startsWith("http") || sel.startsWith("builtin:")) TextButton({ fresh = true; chans = null; tick++ }) { Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp)); Text("Get this list again", Modifier.padding(start = 6.dp)) }
                            TextButton({ change(JSONObject().put("op", "check").put("url", sel)) }, enabled = !busy) { Text("Check channels") }
                        }
                        TextButton({ drop = lists.firstOrNull { it.getString("url") == sel } }) { Text("Remove this list") }
                    }
                }
            }
            ScrollBar(st)
        }
    }
    // A channel list file on the phone: read here and sent to the TV, which keeps it.
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val (name, text) = withContext(Dispatchers.IO) {
                runCatching {
                    val n = c.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cu -> if (cu.moveToFirst()) cu.getString(0) else null } ?: "My list"
                    val t = c.contentResolver.openInputStream(uri)!!.use { s -> String(s.readNBytesCompat(3_500_000), Charsets.UTF_8) }
                    n.substringBeforeLast('.') to t
                }.getOrElse { "" to "" }
            }
            if (text.isEmpty()) { Tv.messages.tryEmit("That file could not be read"); return@launch }
            if (!text.contains("#EXTINF", true) && !text.contains("http")) { Tv.messages.tryEmit("That is not a channel list (M3U)"); return@launch }
            change(JSONObject().put("op", "list+").put("name", name).put("text", text)) { list = "file:" + name.take(60) }
        }
    }
    if (adding) AddDialog("Add live TV", "Name, such as Bangla channels", "https://….m3u or ….m3u8", "Add",
        "A channel list (M3U) adds all its channels. A link to one channel's stream adds it to My channels. The TV gets the list itself, so it keeps working without this phone.",
        other = "Choose a file" to { adding = false; pick.launch(arrayOf("*/*")) }) { n, u ->
        adding = false
        if (u != null) change(JSONObject().put("op", "list+").put("name", n).put("url", u)) { list = if (lists.none { it.getString("url") == u }) u else list }
    }
    drop?.let { l ->
        AlertDialog({ drop = null }, { TextButton({ drop = null; change(JSONObject().put("op", "list-").put("url", l.getString("url"))) }) { Text("Remove") } },
            dismissButton = { TextButton({ drop = null }) { Text("Cancel") } }, title = { Text("Remove ${l.getString("name")}?") },
            text = { Text("Its channels go from the TV. Favourite channels from it stay in Favourites.") })
    }
}

/** Channel logos, from the web, small and kept for a while. */
private object Logos {
    private val cache = LruCache<String, ImageBitmap>(200)
    private val http = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
    fun cached(u: String): ImageBitmap? = cache.get(u)
    suspend fun get(u: String, px: Int = 96): ImageBitmap? = withContext(Dispatchers.IO) {
        cache.get(u) ?: runCatching {
            // "/pic/…": a small picture the TV itself has.
            val b = (if (u.startsWith("/pic/")) Tv.bytes(u) else http.newCall(Request.Builder().url(u).build()).execute().use { r -> if (!r.isSuccessful) null else r.body?.bytes()?.takeIf { it.size < 3_000_000 } }) ?: return@runCatching null
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(b, 0, b.size, o)
            var s = 1; while (o.outWidth / (s * 2) >= px && o.outHeight / (s * 2) >= px) s *= 2
            BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap()?.also { cache.put(u, it) }
        }.getOrNull()
    }
}

@Composable
private fun Logo(u: String, name: String) {
    val img by produceState(if (u.isEmpty()) null else Logos.cached(u), u) { if (value == null && u.startsWith("http")) value = Logos.get(u) }
    Box(Modifier.size(56.dp, 40.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest), Alignment.Center) {
        img?.let { Image(it, null, Modifier.fillMaxSize().padding(3.dp), contentScale = ContentScale.Fit) }
            ?: Text(name.take(2).uppercase(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** TMDB details of library folders, asked of the TV, kept while the app runs. */
private object Meta {
    private val cache = LruCache<String, JSONObject>(400)
    fun cached(u: String): JSONObject? = cache.get(u)
    fun clear() = cache.evictAll()
    suspend fun get(u: String): JSONObject? = Tv.lib("/api/meta?u=" + Uri.encode(u))?.also { cache.put(u, it) }
    private val YEAR = Regex("\\((19|20)\\d{2}\\)")
    private val SEASON = Regex("^(season|series|s)\\s*\\d", RegexOption.IGNORE_CASE)
    /** Only folders that look like a movie, a series or a season are asked about. */
    fun likely(name: String, url: String) = YEAR.containsMatchIn(name) || url.contains("tmdb-", true) || SEASON.containsMatchIn(name)
}

@Composable
internal fun Pic(u: String, px: Int, modifier: Modifier, scale: ContentScale = ContentScale.Crop) {
    val img by produceState(Logos.cached(u), u) { if (value == null && u.isNotEmpty()) value = Logos.get(u, px) }
    img?.let { Image(it, null, modifier, contentScale = scale) }
}

internal fun JSONObject.facts() = listOfNotNull(
    optString("year").takeIf { it.isNotEmpty() },
    optDouble("rating", 0.0).takeIf { it > 0 }?.let { "★ %.1f".format(it) },
    optInt("minutes").takeIf { it > 0 }?.let { "${it / 60}h ${it % 60}m".removePrefix("0h ") },
    optInt("seasons").takeIf { it > 0 && !has("season") }?.let { "$it season${if (it == 1) "" else "s"}" },
).joinToString(" · ")

@Composable
private fun PosterRow(name: String, m: JSONObject, stats: String, done: Boolean, fav: Boolean, tap: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = tap).padding(16.dp, 6.dp, 8.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp, 72.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
            Pic(m.optString("poster"), 160, Modifier.fillMaxSize())
            if (done) Icon(Icons.Rounded.CheckCircle, "All watched", Modifier.align(Alignment.TopEnd).padding(2.dp).size(18.dp).clip(RoundedCornerShape(9.dp)).background(Color(0x99000000)), tint = MaterialTheme.colorScheme.primary)
        }
        Column(Modifier.padding(start = 14.dp).weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOf(m.facts(), m.optJSONArray("genres").let { g -> if (g == null) "" else (0 until minOf(g.length(), 2)).joinToString(", ") { g.getString(it) } }).filter { it.isNotEmpty() }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (stats.isNotEmpty()) Text(stats, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 1)
        }
        if (fav) Icon(Icons.Rounded.Star, "Favourite", Modifier.padding(4.dp).size(18.dp), tint = MaterialTheme.colorScheme.primary)
    }
}

/** The top of a series', season's or movie's folder: poster, facts and story. */
@Composable
private fun About(m: JSONObject) {
    var more by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { more = !more }.padding(16.dp, 4.dp, 16.dp, 12.dp)) {
        if (m.optString("poster").isNotEmpty()) Box(Modifier.size(96.dp, 144.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
            Pic(m.optString("poster"), 300, Modifier.fillMaxSize())
        }
        Column(Modifier.padding(start = 14.dp).weight(1f)) {
            Text(m.optString("title") + if (m.has("season")) " · Season ${m.optInt("season")}" else "", style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(m.facts(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            m.optJSONArray("genres")?.takeIf { it.length() > 0 }?.let { g -> Text((0 until g.length()).joinToString(", ") { g.getString(it) }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Text(m.optString("overview"), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, maxLines = if (more) 30 else 5, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun KeyDialog(on: Boolean, done: (String?) -> Unit) {
    var k by rememberSaveable { mutableStateOf("") }
    AlertDialog({ done(null) }, title = { Text("Posters and details") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Posters, story, rating and episode names come from TMDB (themoviedb.org). Make a free account there, then in Settings, API, copy the API key (or the read access token) here. It is kept on the TV.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(k, { k = it.trim() }, Modifier.fillMaxWidth(), placeholder = { Text("TMDB API key") }, singleLine = true)
        }
    }, confirmButton = { TextButton({ done(k) }, enabled = k.length >= 16) { Text("Save") } },
        dismissButton = { Row { if (on) TextButton({ done("") }) { Text("Turn off") }; TextButton({ done(null) }) { Text("Cancel") } } })
}

private fun host(u: String) = runCatching { Uri.parse(u).host!!.removePrefix("www.").removePrefix("m.") }.getOrDefault("the web")

/** At most [max] bytes (a list larger than that is cut, and the TV reads what came). */
private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream(); val b = ByteArray(65536)
    while (out.size() < max) { val n = read(b, 0, minOf(b.size, max - out.size())); if (n < 0) break; out.write(b, 0, n) }
    return out.toByteArray()
}
