package com.tvlink.phone

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.MusicOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

@Composable
fun PhotosScreen() {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val albums by Media.albums.collectAsState()
    var albumId by rememberSaveable { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf(emptySet<Long>()) }
    var setup by remember { mutableStateOf<List<Photo>?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { scope.launch { Media.load(c) } }
    LaunchedEffect(Unit) { Media.load(c) }

    val list = albums
    if (list == null) {
        Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            if (Media.photosAllowed(c)) CircularProgressIndicator()
            else {
                Text("Allow access to your photos and music to show them on the TV.", style = MaterialTheme.typography.titleMedium)
                Button({ ask.launch(Media.photoPermissions()) }, Modifier.padding(top = 16.dp)) { Text("Allow") }
            }
        }
        return
    }
    if (list.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            if (Media.photosFull(c)) Text("No photos on this phone")
            else {
                Text("Allow access to all your photos to show them on the TV.", style = MaterialTheme.typography.titleMedium)
                Button({ ask.launch(Media.photoPermissions()) }, Modifier.padding(top = 16.dp)) { Text("Allow") }
            }
        }
        return
    }
    val album = list.firstOrNull { it.id == albumId }
    BackHandler(chosen.isNotEmpty()) { chosen = emptySet() }
    BackHandler(chosen.isEmpty() && album != null) { albumId = null }

    if (album == null) {
        val albumsGrid = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
        Box(Modifier.fillMaxSize()) {
            LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(14.dp), state = albumsGrid) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text("Choose an album to show on the TV, or open it to pick photos.", Modifier.padding(4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!Media.photosFull(c)) item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Only the photos you picked are shown.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton({ ask.launch(Media.photoPermissions()) }) { Text("Allow all") }
                    }
                }
                items(list, key = { it.id }) { a ->
                    Column(Modifier.clip(RoundedCornerShape(14.dp)).clickable { albumId = a.id; chosen = emptySet() }) {
                        Box {
                            Thumb(a.photos.last(), Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(14.dp)))
                            Surface(Modifier.align(Alignment.BottomEnd).padding(8.dp), shape = RoundedCornerShape(50), color = Color(0xCC000000)) {
                                Row(Modifier.clickable { setup = a.photos }.heightIn(min = 40.dp).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.Slideshow, null, Modifier.size(20.dp), tint = Color.White); Spacer(Modifier.width(6.dp)); Text("Show", color = Color.White, style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                        Text(a.name, Modifier.padding(top = 6.dp, start = 2.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        Text("${a.photos.size} photos", Modifier.padding(start = 2.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            ScrollBar(albumsGrid)
        }
    } else {
        Column {
            Surface(Modifier.hideUp(1, stay = chosen.isNotEmpty()), color = if (chosen.isEmpty()) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.secondaryContainer) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (chosen.isEmpty()) {
                        IconButton({ albumId = null }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Albums") }
                        Column(Modifier.weight(1f)) {
                            Text(album.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                            Text("Tap photos to choose some, or show them all", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Button({ setup = album.photos }, Modifier.padding(end = 8.dp)) { Text("Show all ${album.photos.size}") }
                    } else {
                        IconButton({ chosen = emptySet() }) { Icon(Icons.Rounded.Close, "Clear") }
                        Text("${chosen.size} chosen", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        TextButton({ chosen = album.photos.map { it.id }.toSet() }) { Text("All") }
                        Button({ setup = album.photos.filter { it.id in chosen } }, Modifier.padding(end = 8.dp)) { Text("Show") }
                    }
                }
            }
            val photosGrid = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
            Box(Modifier.fillMaxSize()) {
                LazyVerticalGrid(GridCells.Adaptive(100.dp), Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp), state = photosGrid) {
                    items(album.photos, key = { it.id }) { p ->
                        val on = p.id in chosen
                        Box(Modifier.aspectRatio(1f).clickable { chosen = if (on) chosen - p.id else chosen + p.id }) {
                            Thumb(p, Modifier.fillMaxSize().padding(if (on) 8.dp else 0.dp).clip(RoundedCornerShape(if (on) 10.dp else 0.dp)))
                            if (on) Icon(Icons.Rounded.CheckCircle, "Chosen", Modifier.align(Alignment.TopStart).padding(4.dp).background(Color.White, RoundedCornerShape(50)), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                ScrollBar(photosGrid)
            }
        }
    }
    setup?.let { photos -> ShowSetup(photos) { started -> setup = null; if (started) chosen = emptySet() } }
}

@Composable
private fun Thumb(p: Photo, m: Modifier) {
    val c = LocalContext.current
    val bm by produceState(Media.cachedThumb(p.id), p.id) { if (value == null) value = Media.thumb(c, p) }
    Box(m.background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        bm?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

/** Seconds per photo, shuffle and music, then start. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShowSetup(photos: List<Photo>, close: (Boolean) -> Unit) {
    val c = LocalContext.current
    val prefs = remember { c.getSharedPreferences("show", 0) }
    val songs by Media.songs.collectAsState()
    var secs by remember { mutableIntStateOf(prefs.getInt("secs", 5)) }
    var shuffle by remember { mutableStateOf(prefs.getBoolean("shuffle", false)) }
    var music by remember { mutableStateOf(prefs.getString("music", "all")!!) } // none, all, some
    var some by remember { mutableStateOf(prefs.getStringSet("some", emptySet())!!.mapNotNull { it.toLongOrNull() }.toSet()) }
    var picking by remember { mutableStateOf(false) }
    val all = songs.orEmpty()
    val tunes = when (music) { "all" -> all.shuffled(); "some" -> all.filter { it.id in some }; else -> emptyList() }
    if (picking) { SongPicker(all, some) { s -> if (s != null) { some = s; music = if (s.isEmpty()) "none" else "some" }; picking = false }; return }
    AlertDialog({ close(false) }, title = { Text("Slideshow on ${Tv.name.value}") }, text = {
        Column {
            Text("${photos.size} photos", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Each photo shows for", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (s in listOf(3, 5, 8, 12, 20)) FilterChip(secs == s, { secs = s }, { Text("$s s") }) }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp).clickable { shuffle = !shuffle }, verticalAlignment = Alignment.CenterVertically) {
                Text("Shuffle", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall); Switch(shuffle, { shuffle = it })
            }
            Text("Music", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
            if (!Media.songsAllowed(c)) Text("Allow music access to add songs.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            else if (all.isEmpty()) Text("No songs found on this phone.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            else {
                @Composable fun choice(k: String, label: String, onClick: () -> Unit = { music = k }) =
                    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) { RadioButton(music == k, onClick); Text(label) }
                choice("none", "No music")
                choice("all", "All ${all.size} songs, shuffled")
                choice("some", if (some.isEmpty()) "Choose songs…" else "${all.count { it.id in some }} chosen songs  ·  change") { music = "some"; picking = true }
            }
        }
    }, confirmButton = {
        TextButton({
            prefs.edit().putInt("secs", secs).putBoolean("shuffle", shuffle).putString("music", music).putStringSet("some", some.map { "$it" }.toSet()).apply()
            Tv.slideshow(photos, tunes, secs, shuffle); close(true)
        }, enabled = photos.isNotEmpty()) { Text("Start on the TV") }
    }, dismissButton = { TextButton({ close(false) }) { Text("Cancel") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SongPicker(all: List<Song>, start: Set<Long>, done: (Set<Long>?) -> Unit) {
    var picked by remember { mutableStateOf(start) }
    var q by rememberSaveable { mutableStateOf("") }
    val shown = remember(all, q) { all.filter { matches(q, it.title, it.artist, it.album) } }
    Dialog({ done(null) }, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ done(null) }) { Icon(Icons.Rounded.Close, "Cancel") }
                    Text("${picked.size} songs", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton({ picked = if (shown.all { it.id in picked }) picked - shown.map { it.id }.toSet() else picked + shown.map { it.id } }) {
                        Text(if (shown.isNotEmpty() && shown.all { it.id in picked }) "None" else "All")
                    }
                    Button({ done(picked) }, Modifier.padding(end = 8.dp)) { Text("Done") }
                }
                SearchField(q, "Search ${all.size} songs", Modifier.padding(horizontal = 12.dp)) { q = it }
                LazyColumn(Modifier.fillMaxSize()) {
                    items(shown, key = { it.id }) { s ->
                        val on = s.id in picked
                        ListItem({ Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, Modifier.clickable { picked = if (on) picked - s.id else picked + s.id },
                            supportingContent = { Text(listOf(s.artist, clock(s.ms)).filter { it.isNotEmpty() }.joinToString("  ·  "), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingContent = { Checkbox(on, { picked = if (on) picked - s.id else picked + s.id }) })
                    }
                }
            }
        }
    }
}

/** Shown above the tabs while a slideshow is on the TV. */
@Composable
fun ShowBar(s: ShowState) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp).heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Slideshow  ·  ${s.index + 1} of ${s.count}" + if (s.paused) "  ·  paused" else "", maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (s.songs == 0) "No music" else if (!s.musicOn) "Music off" else "♪  ${s.song}", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton({ Tv.showCtl("prev") }) { Icon(Icons.Rounded.SkipPrevious, "Photo before") }
            IconButton({ Tv.showCtl("toggle") }) { Icon(if (s.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (s.paused) "Go on" else "Pause") }
            IconButton({ Tv.showCtl("next") }) { Icon(Icons.Rounded.SkipNext, "Next photo") }
            if (s.songs > 0 && s.musicOn) IconButton({ Tv.showCtl("song") }) { Icon(Icons.AutoMirrored.Rounded.QueueMusic, "Next song") }
            IconButton({ Tv.showCtl("stop") }) { Icon(Icons.Rounded.Stop, "Stop the slideshow") }
        }
    }
}
