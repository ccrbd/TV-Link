package com.tvlink.phone

import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.json.JSONObject

/** A film site's list as far as it was looked at: it is the same, at the same place, after a film was opened. */
class SiteList(val d: JSONObject) {
    var rows by mutableStateOf(d.optJSONArray("items").objs().distinctBy { it.getString("url") })
    var more by mutableStateOf(d.optString("more"))
    var q by mutableStateOf("")
    var found by mutableStateOf<List<JSONObject>?>(null)
    val place = LazyGridState()
    private val at = System.currentTimeMillis()
    val old get() = System.currentTimeMillis() - at > 20 * 60_000
    companion object { val kept = LruCache<String, SiteList>(12) }
}

/** The films and series of a site such as dflix, as posters, with what the TV says can be chosen above them. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SiteGrid(s: SiteList, open: (String) -> Unit, instead: (String) -> Unit, star: (JSONObject) -> Unit) {
    var failed by remember(s) { mutableStateOf(false) }
    var busy by remember(s) { mutableStateOf(false) }
    val near by remember(s) { derivedStateOf { val i = s.place.layoutInfo; s.found == null && (i.visibleItemsInfo.lastOrNull()?.index ?: 0) > i.totalItemsCount - 16 } }
    // The next part, before the end is reached.
    LaunchedEffect(s, near, s.more, failed) {
        val u = s.more
        if (!near || u.isEmpty() || failed) return@LaunchedEffect
        val r = Tv.lib("/api/ls?u=" + Uri.encode(u))
        if (r == null || r.has("error")) failed = true else {
            s.rows = (s.rows + r.optJSONArray("items").objs()).distinctBy { it.getString("url") }; s.more = r.optString("more")
        }
    }
    LaunchedEffect(s, s.q) {
        val q = s.q.trim()
        if (q.isEmpty()) { s.found = null; busy = false; return@LaunchedEffect }
        if (s.found != null && !busy) { busy = true }
        busy = true; delay(450)
        val r = Tv.lib("/api/ls?u=" + Uri.encode(s.d.optString("search") + Uri.encode(q)))
        busy = false
        if (r == null || r.has("error")) { Tv.messages.tryEmit(r?.optString("error") ?: "The TV did not answer"); s.found = emptyList() } else s.found = r.optJSONArray("items").objs()
    }
    val shown = s.found ?: s.rows
    Follow(s.place)
    LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), s.place, contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("head", { GridItemSpan(maxLineSpan) }) {
            Column {
                SearchField(s.q, "Search ${s.d.optString("title")}") { s.q = it }
                if (s.q.isBlank()) LazyRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(s.d.optJSONArray("filters").objs(), { it.optString("name") }) { f ->
                        var menu by remember { mutableStateOf(false) }
                        val pick = f.optString("pick")
                        Box {
                            FilterChip(pick.isNotEmpty(), { menu = true }, { Text(pick.ifEmpty { f.optString("name") }) }, trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, "Choose", Modifier.size(18.dp)) })
                            DropdownMenu(menu, { menu = false }, Modifier.heightIn(max = 420.dp)) {
                                f.optJSONArray("options").objs().forEach { o ->
                                    val n = o.getString("name")
                                    DropdownMenuItem({ Text(n, color = if (n == pick) MaterialTheme.colorScheme.primary else Color.Unspecified) }, { menu = false; if (n != pick) instead(o.getString("url")) })
                                }
                            }
                        }
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
            }
        }
        if (shown.isEmpty() && !busy) item("none", { GridItemSpan(maxLineSpan) }) { Text("Nothing found", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(shown, { it.getString("url") }) { e ->
            val m = e.optJSONObject("meta") ?: JSONObject()
            val st = stats(e)
            Column(Modifier.clip(RoundedCornerShape(8.dp)).combinedClickable(onClick = { open(e.getString("url")) }, onLongClick = { star(e) }, onLongClickLabel = "Favourite")) {
                Box(Modifier.fillMaxWidth().aspectRatio(2 / 3f).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                    Pic(m.optString("poster").replace("/w342/", "/w185/"), 240, Modifier.fillMaxSize())
                    if (st.startsWith("All")) Badge(Icons.Rounded.CheckCircle, "All watched", Modifier.align(Alignment.TopEnd))
                    if (e.optBoolean("fav")) Badge(Icons.Rounded.Star, "Favourite", Modifier.align(Alignment.TopStart))
                }
                Text(m.optString("title").ifEmpty { e.getString("name") }, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis)
                Text(st.ifEmpty { listOf(m.facts().substringBefore(" · ", m.facts()), m.optDouble("rating", 0.0).takeIf { it > 0 }?.let { "★ %.1f".format(it) } ?: "", if (m.optString("kind") == "tv") "Series" else "").filter { it.isNotEmpty() }.distinct().joinToString(" · ") },
                    style = MaterialTheme.typography.labelSmall, color = if (st.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (s.found == null && s.more.isNotEmpty()) item("more", { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.fillMaxWidth().padding(16.dp), Alignment.Center) { if (failed) TextButton({ failed = false }) { Text("Load more") } else CircularProgressIndicator(Modifier.size(28.dp)) }
        }
    }
}

@Composable
private fun Badge(icon: androidx.compose.ui.graphics.vector.ImageVector, name: String, m: Modifier) =
    Icon(icon, name, m.padding(4.dp).size(20.dp).clip(RoundedCornerShape(10.dp)).background(Color(0x99000000)), tint = MaterialTheme.colorScheme.primary)
