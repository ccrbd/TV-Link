package com.tvlink.phone

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

fun clock(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
fun bytes(n: Long) = when { n >= 1_000_000_000 -> "%.1f GB".format(n / 1e9); n >= 1_000_000 -> "${n / 1_000_000} MB"; else -> "${n / 1000} KB" }

@Composable
fun SearchField(q: String, hint: String, modifier: Modifier = Modifier, set: (String) -> Unit) {
    TextField(q, set, modifier.fillMaxWidth(), placeholder = { Text(hint) }, singleLine = true, shape = RoundedCornerShape(28.dp), leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = { if (q.isNotEmpty()) IconButton({ set("") }) { Icon(Icons.Rounded.Close, "Clear") } },
        colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun VideosScreen(askVideos: () -> Unit) {
    val c = LocalContext.current
    val prefs = remember { c.getSharedPreferences("ui", 0) }
    val all by Library.videos.collectAsState(); val places by Tv.places.collectAsState()
    var q by rememberSaveable { mutableStateOf("") }
    var folders by rememberSaveable { mutableStateOf(false) }
    var folder by rememberSaveable { mutableStateOf<String?>(null) }
    // The tip about choosing several goes away for good once someone has done it.
    var tip by remember { mutableStateOf(!prefs.getBoolean("selTip", false)) }
    var sort by remember { mutableStateOf(runCatching { Sort.valueOf(prefs.getString("sort", "")!!) }.getOrDefault(Sort.NEWEST)) }
    var chosen by remember { mutableStateOf(emptySet<Long>()) }
    LaunchedEffect(chosen.isNotEmpty()) { if (chosen.isNotEmpty() && tip) { tip = false; prefs.edit().putBoolean("selTip", true).apply() } }
    var hint by remember { mutableStateOf(!unlimited(c) && !prefs.getBoolean("bg", false)) }
    val videos = all
    // Videos other apps saved without telling Android: looked for when this opens, and when pulled down.
    var looking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { Library.rescan(c, false) }
    fun lookAgain() = scope.launch {
        looking = true
        val f = try { Library.rescan(c, true) } finally { looking = false }
        val n = f.added
        Tv.notes.tryEmit(Tv.Note(text = when {
            f.hidden.isNotEmpty() -> (if (n > 0) "Found $n new. " else "") + "Android hides the videos in ${f.hidden.take(2).joinToString(" and ")} from other apps. Share one from the app that shows it and choose Play on TV."
            n > 0 -> "Found $n new video${if (n == 1) "" else "s"}"
            else -> "No new videos found. One still missing? Share it from the app that shows it and choose Play on TV."
        }, action = if (f.hidden.isNotEmpty() || n == 0) "OK" else null))
    }
    if (videos == null) {
        Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            if (Library.allowed(c)) CircularProgressIndicator()
            else {
                Text("Allow access to your videos to play them on the TV.", style = MaterialTheme.typography.titleMedium)
                Button(askVideos, Modifier.padding(top = 16.dp)) { Text("Allow") }
            }
        }
        return
    }
    val shown = remember(videos, q, folder, sort) { videos.filter { (folder == null || it.folder == folder) && matches(q, it.title, it.folder) }.sortedWith(sort.by) }
    val inFolders = folders && folder == null
    BackHandler(chosen.isNotEmpty()) { chosen = emptySet() }
    BackHandler(chosen.isEmpty() && (folder != null || q.isNotEmpty())) { if (q.isNotEmpty()) q = "" else folder = null }
    fun pick(at: String) { Tv.add(shown.filter { it.id in chosen }, at); chosen = emptySet() }

    Column {
        // Search and filters slide away while the list is read; the bar for chosen videos stays.
        Column(Modifier.hideUp(1, stay = chosen.isNotEmpty())) {
        if (chosen.isNotEmpty()) Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ chosen = emptySet() }) { Icon(Icons.Rounded.Close, "Cancel") }
                Text("${chosen.size}", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                IconButton({ chosen = shown.map { it.id }.toSet() }) { Icon(Icons.Rounded.SelectAll, "Select all") }
                TextButton({ pick("next") }) { Text("Play next") }
                TextButton({ pick("end") }) { Text("Queue") }
                Button({ pick("now") }, contentPadding = PaddingValues(horizontal = 16.dp)) { Text("Play") }
                Spacer(Modifier.width(8.dp))
            }
        } else SearchField(q, "Search ${videos.size} videos", Modifier.padding(horizontal = 16.dp)) { q = it }
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (folder != null) {
                IconButton({ folder = null }, Modifier.offset(x = (-12).dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "All folders") }
                Text(folder!!, Modifier.weight(1f).offset(x = (-12).dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton({ Tv.add(shown, "now") }, enabled = shown.isNotEmpty()) { Text("Play all") }
            } else {
                FilterChip(!folders, { folders = false }, { Text("All") })
                FilterChip(folders, { folders = true }, { Text("Folders") })
                Spacer(Modifier.weight(1f))
            }
            if (!inFolders) Box {
                var menu by remember { mutableStateOf(false) }
                TextButton({ menu = true }, Modifier.semantics { contentDescription = "Sort: ${sort.label}" }) {
                    Icon(Icons.AutoMirrored.Rounded.Sort, null, Modifier.size(18.dp)); Text(sort.label.removeSuffix(" first"), Modifier.padding(start = 6.dp))
                }
                DropdownMenu(menu, { menu = false }) {
                    for (s in Sort.entries) DropdownMenuItem({ Text(s.label) }, { sort = s; prefs.edit().putString("sort", s.name).apply(); menu = false }, trailingIcon = { if (s == sort) Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary) })
                }
            }
        }
        }
        val list = rememberLazyListState()
        LaunchedEffect(sort, folder, folders) { list.scrollToItem(0) }
        androidx.compose.material3.pulltorefresh.PullToRefreshBox(looking, { lookAgain() }, Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = 16.dp)) {
                if (tip && !hint && q.isEmpty() && folder == null && chosen.isEmpty() && shown.size > 1) item("tip") {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Tip: touch and hold a video to choose several.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        IconButton({ tip = false; prefs.edit().putBoolean("selTip", true).apply() }) { Icon(Icons.Rounded.Close, "Hide the tip", Modifier.size(18.dp)) }
                    }
                }
                if (hint && q.isEmpty() && folder == null) item("hint") {
                    Card(Modifier.padding(16.dp, 4.dp, 16.dp, 8.dp)) {
                        Column(Modifier.padding(16.dp, 12.dp, 8.dp, 4.dp)) {
                            Text("Let TV Link run in the background, so a video does not stop when this phone's screen goes off.")
                            Row(Modifier.align(Alignment.End)) {
                                TextButton({ hint = false; prefs.edit().putBoolean("bg", true).apply() }) { Text("Not now") }
                                TextButton({ hint = false; askUnlimited(c) }) { Text("Allow") }
                            }
                        }
                    }
                }
                if (Library.onlySome(c) && q.isEmpty() && folder == null) item("some") {
                    TextButton(askVideos, Modifier.padding(horizontal = 8.dp)) { Text("Only some videos are shared. Choose more") }
                }
                if (inFolders) {
                    val groups = videos.groupBy { it.folder }.filter { matches(q, it.key) }.toList().sortedBy { it.first.lowercase() }
                    items(groups, { "f" + it.first }) { (name, l) ->
                        Row(Modifier.fillMaxWidth().clickable { folder = name; q = "" }.padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Folder, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
                            Column(Modifier.padding(start = 16.dp).weight(1f)) {
                                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${l.size} video${if (l.size == 1) "" else "s"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton({ Tv.add(l.sortedWith(sort.by), "end") }) { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add folder to queue") }
                        }
                    }
                    return@LazyColumn
                }
                if (q.isEmpty() && folder == null && chosen.isEmpty()) continueRow(videos, places)
                if (shown.isEmpty()) item("none") { Text(if (videos.isEmpty()) "There are no videos on this phone" else "Nothing found", Modifier.fillMaxWidth().padding(32.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                items(shown, { it.id }) { v ->
                    VideoRow(v, places[Tv.me + v.path], v.id in chosen, { if (chosen.isEmpty()) Tv.playNow(listOf(v)) else chosen = if (v.id in chosen) chosen - v.id else chosen + v.id }, { chosen = chosen + v.id }, chosen.isEmpty())
                }
                if (q.isEmpty() && folder == null && chosen.isEmpty()) item("missing") {
                    TextButton({ lookAgain() }, Modifier.fillMaxWidth().padding(horizontal = 8.dp), enabled = !looking) {
                        Text(if (looking) "Looking for new videos…" else "A video missing? Look again", textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
            ScrollBar(list)
        }
    }
}

private fun LazyListScope.continueRow(videos: List<Video>, places: Map<String, Place>) {
    val l = videos.mapNotNull { v -> places[Tv.me + v.path]?.takeIf { !it.done && it.pos > 30_000 }?.let { v to it } }.sortedByDescending { it.second.at }.take(12)
    if (l.isEmpty()) return
    item("continue") {
        Column(Modifier.padding(bottom = 8.dp)) {
            Text("Continue watching", Modifier.padding(16.dp, 4.dp, 16.dp, 8.dp), style = MaterialTheme.typography.titleSmall)
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(l, { it.first.id }) { (v, p) ->
                    Column(Modifier.width(168.dp).clip(RoundedCornerShape(8.dp)).clickable { Tv.playNow(listOf(v)) }) {
                        Thumb(v, p, Modifier.width(168.dp).height(94.dp))
                        Text(v.title, Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VideoRow(v: Video, p: Place?, on: Boolean, tap: () -> Unit, hold: () -> Unit, canAdd: Boolean) {
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = tap, onLongClick = hold).background(if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent).padding(16.dp, 6.dp, 4.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Thumb(v, p, Modifier.width(120.dp).height(68.dp))
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(v.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(v.folder, bytes(v.size), if (v.height > 0) "${v.height}p" else null).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (canAdd) IconButton({ Tv.add(listOf(v), "end") }) { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add to queue") }
        else Icon(Icons.Rounded.CheckCircle, if (on) "Selected" else "Not selected", Modifier.padding(12.dp).alpha(if (on) 1f else 0.25f), tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun Thumb(v: Video, p: Place?, modifier: Modifier) {
    val c = LocalContext.current
    val img by produceState<Bitmap?>(Library.cachedThumb(v.id), v.id) { if (value == null) value = Library.thumb(c, v) }
    Box(modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        img?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } ?: Icon(Icons.Rounded.PlayArrow, null, Modifier.align(Alignment.Center), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        if (v.ms > 0) Text(clock(v.ms), Modifier.align(Alignment.BottomEnd).padding(4.dp, 4.dp, 4.dp, 7.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xB3000000)).padding(horizontal = 4.dp), color = Color.White, style = MaterialTheme.typography.labelSmall)
        if (p != null && p.len > 0) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color(0x80000000))) { Box(Modifier.fillMaxHeight().fillMaxWidth(if (p.done) 1f else p.part).background(MaterialTheme.colorScheme.primary)) }
    }
}
