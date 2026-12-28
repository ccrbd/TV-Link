package com.tvlink.phone

import androidx.compose.foundation.lazy.rememberLazyListState
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

fun songs(n: Int) = if (n == 1) "1 song" else "$n songs"

private enum class By(val label: String) { SONGS("Songs"), ALBUMS("Albums"), ARTISTS("Artists") }

@Composable
fun MusicScreen() {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val all by Media.songs.collectAsState()
    val show by Tv.show.collectAsState()
    var q by rememberSaveable { mutableStateOf("") }
    var by by rememberSaveable { mutableStateOf(By.SONGS) }
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { scope.launch { Media.load(c) } }
    LaunchedEffect(Unit) { Media.load(c) }

    val songs = all
    if (songs == null) {
        Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            if (Media.songsAllowed(c)) CircularProgressIndicator()
            else {
                Text("Allow access to your music to play it on the TV.", style = MaterialTheme.typography.titleMedium)
                Button({ ask.launch(Media.audioPermissions()) }, Modifier.padding(top = 16.dp)) { Text("Allow") }
            }
        }
        return
    }
    if (songs.isEmpty()) { Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) { Text("No songs on this phone") }; return }
    val playing = if (show.on && show.music) show.songId else -1L
    fun key(s: Song) = if (by == By.ALBUMS) s.album.ifEmpty { "Unknown album" } else s.artist.ifEmpty { "Unknown artist" }
    BackHandler(group != null || q.isNotEmpty()) { if (group != null) group = null else q = "" }

    if (group != null) {
        val list = remember(songs, group, by) { songs.filter { key(it) == group }.let { l -> if (by == By.ALBUMS) l else l.sortedBy { it.title.lowercase() } } }
        Column {
            Row(Modifier.hideUp(1).fillMaxWidth().padding(horizontal = 4.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ group = null }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, by.label) }
                Column(Modifier.weight(1f)) {
                    Text(group!!, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    Text(songs(list.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            PlayButtons(list)
            SongList(list, playing) { i -> Tv.music(list, i, false) }
        }
        return
    }
    Column {
        SearchField(q, "Search ${songs.size} songs", Modifier.hideUp(1).padding(horizontal = 12.dp, vertical = 4.dp)) { q = it }
        Row(Modifier.hideUp(2).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (b in By.entries) FilterChip(by == b, { by = b }, { Text(b.label) }) }
        if (by == By.SONGS) {
            val shown = remember(songs, q) { songs.filter { matches(q, it.title, it.artist, it.album) } }
            PlayButtons(shown)
            SongList(shown, playing) { i -> Tv.music(shown, i, false) }
        } else {
            val groups = remember(songs, q, by) { songs.filter { matches(q, it.title, it.artist, it.album) }.groupBy { key(it) }.toSortedMap(String.CASE_INSENSITIVE_ORDER).toList() }
            val groupsList = rememberLazyListState()
            Box(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize(), state = groupsList) {
                    items(groups, key = { it.first }) { (name, l) ->
                        ListItem({ Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) }, Modifier.clickable { group = name },
                            supportingContent = { Text(if (by == By.ALBUMS && l.first().artist.isNotEmpty()) "${l.first().artist}  ·  ${songs(l.size)}" else songs(l.size)) },
                            leadingContent = { SongArt(l.first().id, 48) })
                    }
                }
                ScrollBar(groupsList)
            }
        }
    }
}

@Composable
private fun PlayButtons(list: List<Song>) {
    Row(Modifier.hideUp(3).fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton({ Tv.music(list, 0, false) }, Modifier.weight(1f), enabled = list.isNotEmpty()) { Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("Play on TV") }
        OutlinedButton({ Tv.music(list, 0, true) }, Modifier.weight(1f), enabled = list.isNotEmpty()) { Icon(Icons.Rounded.Shuffle, null); Spacer(Modifier.width(6.dp)); Text("Shuffle") }
    }
}

@Composable
private fun SongList(list: List<Song>, playing: Long, play: (Int) -> Unit) {
    val songsList = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = songsList) {
            items(list.size, key = { list[it].id }) { i ->
                val s = list[i]; val on = s.id == playing
                ListItem({ Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (on) FontWeight.Bold else null) }, Modifier.clickable { play(i) },
                    supportingContent = { Text(listOf(s.artist, clock(s.ms)).filter { it.isNotEmpty() }.joinToString("  ·  "), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { SongArt(s.id, 48) },
                    trailingContent = { if (on) Icon(Icons.Rounded.MusicNote, "Playing on the TV", tint = MaterialTheme.colorScheme.primary) },
                    colors = if (on) ListItemDefaults.colors(headlineColor = MaterialTheme.colorScheme.primary) else ListItemDefaults.colors())
            }
        }
        ScrollBar(songsList)
    }
}

@Composable
private fun SongArt(id: Long, size: Int, big: Boolean = false) {
    val c = LocalContext.current
    val bm by produceState<Bitmap?>(if (big) null else Media.cachedSongThumb(id), id, big) { if (value == null && id > 0) value = if (big) Media.bigArt(c, id) else Media.songThumb(c, id) }
    Box(Modifier.size(size.dp).clip(RoundedCornerShape(if (big) 20.dp else 8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest), Alignment.Center) {
        val b = bm
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Rounded.MusicNote, null, Modifier.size((size / 2).dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun ShowState.line() = when { lost -> "The TV cannot reach this phone's songs"; loading -> "Loading…"; else -> artist }

/** Shown above the tabs while music plays on the TV. Tap it for the big controls. */
@Composable
fun MusicBar(s: ShowState) {
    var big by rememberSaveable { mutableStateOf(false) }
    Surface(Modifier.clickable { big = true }, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column {
            LinearProgressIndicator({ if (s.dur > 0) (s.pos.toFloat() / s.dur).coerceIn(0f, 1f) else 0f }, Modifier.fillMaxWidth().height(3.dp), drawStopIndicator = {}, gapSize = 0.dp)
            Row(Modifier.padding(start = 12.dp, end = 4.dp).heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
                SongArt(s.songId, 42); Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.song, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(s.line(), style = MaterialTheme.typography.bodySmall, color = if (s.lost) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton({ Tv.showCtl("toggle") }) { Icon(if (s.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (s.paused) "Play" else "Pause") }
                IconButton({ Tv.showCtl("next") }) { Icon(Icons.Rounded.SkipNext, "Next song") }
            }
        }
    }
    if (big) NowPlaying(s) { big = false }
}

@Composable
private fun NowPlaying(s: ShowState, close: () -> Unit) {
    var drag by remember { mutableStateOf<Float?>(null) }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(close) { Icon(Icons.Rounded.ExpandMore, "Close") }
                    Text("Playing on ${Tv.name.value}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(24.dp))
                Box(Modifier.fillMaxWidth(0.85f).aspectRatio(1f)) { SongArt(s.songId, 320, big = true) }
                Spacer(Modifier.height(28.dp))
                Text(s.song, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(s.line(), Modifier.padding(top = 4.dp), color = if (s.lost) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(20.dp))
                Slider(drag ?: if (s.dur > 0) (s.pos.toFloat() / s.dur).coerceIn(0f, 1f) else 0f, { drag = it },
                    onValueChangeFinished = { drag?.let { Tv.showCtl("seek", (it * s.dur).toLong()) }; drag = null }, enabled = s.dur > 0)
                Row(Modifier.fillMaxWidth()) {
                    Text(clock(drag?.let { (it * s.dur).toLong() } ?: s.pos), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.weight(1f)); Text(clock(s.dur), style = MaterialTheme.typography.bodySmall)
                }
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                    IconButton({ Tv.showCtl("skip", -10_000) }) { Icon(Icons.Rounded.Replay10, "Back 10 seconds") }
                    IconButton({ Tv.showCtl("prev") }, Modifier.size(56.dp)) { Icon(Icons.Rounded.SkipPrevious, "Song before", Modifier.size(36.dp)) }
                    FilledIconButton({ Tv.showCtl("toggle") }, Modifier.size(72.dp), colors = IconButtonDefaults.filledIconButtonColors()) {
                        Icon(if (s.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (s.paused) "Play" else "Pause", Modifier.size(40.dp))
                    }
                    IconButton({ Tv.showCtl("next") }, Modifier.size(56.dp)) { Icon(Icons.Rounded.SkipNext, "Next song", Modifier.size(36.dp)) }
                    IconButton({ Tv.showCtl("skip", 10_000) }) { Icon(Icons.Rounded.Forward10, "Forward 10 seconds") }
                }
                Spacer(Modifier.height(16.dp))
                if (s.songs > 1) Text("Song ${s.songIndex + 1} of ${s.songs}" + if (s.next.isNotEmpty()) "   ·   Next: ${s.next}" else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.weight(1f))
                OutlinedButton({ Tv.showCtl("stop"); close() }, Modifier.padding(bottom = 16.dp)) { Icon(Icons.Rounded.Stop, null); Spacer(Modifier.width(6.dp)); Text("Stop the music") }
            }
        }
    }
}
