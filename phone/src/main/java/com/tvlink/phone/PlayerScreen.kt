package com.tvlink.phone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Forward30
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.abs

private val Player.waiting get() = state == "opening" || state == "waiting" || state == "buffering"
private fun Player.line() = msg.ifEmpty { if (waiting) "Loading…" else if (length > 0) "${clock(time)} / ${clock(length)}" else clock(time) }

@Composable
private fun PlayIcon(p: Player, size: Int) {
    if (p.waiting && p.msg.isEmpty()) CircularProgressIndicator(Modifier.size((size * 0.8).dp), strokeWidth = 2.5.dp, color = LocalContentColor.current)
    else Icon(if (p.state == "playing") Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (p.state == "playing") "Pause" else "Play", Modifier.size(size.dp))
}

@Composable
fun MiniPlayer(p: Player, open: () -> Unit) {
    Surface(Modifier.clickable(onClick = open), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column {
            LinearProgressIndicator({ if (p.length > 0) (p.time.toFloat() / p.length).coerceIn(0f, 1f) else 0f }, Modifier.fillMaxWidth().height(3.dp), drawStopIndicator = {}, gapSize = 0.dp)
            Row(Modifier.padding(start = 16.dp, end = 4.dp).heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(p.line(), style = MaterialTheme.typography.bodySmall, color = if (p.state == "error") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton({ Tv.play("toggle") }) { PlayIcon(p, 28) }
                IconButton({ Tv.play("next") }) { Icon(Icons.Rounded.SkipNext, "Next") }
            }
        }
    }
}

@Composable
fun PlayerScreen(p: Player, close: () -> Unit) {
    val info by Tv.info.collectAsState(); val queue by Tv.queue.collectAsState()
    var subs by rememberSaveable { mutableStateOf(false) }
    if (subs) { SubtitlesScreen(p) { subs = false }; return }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().offset(x = (-12).dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(close) { Icon(Icons.Rounded.ExpandMore, "Close") }
                Text("Playing on ${Tv.name.value}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(48.dp))
            Text(p.title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis)
            Text(p.msg.ifEmpty { if (p.waiting) "Loading…" else "" }, Modifier.padding(top = 12.dp).heightIn(min = 24.dp), color = if (p.state == "error") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center)
            Spacer(Modifier.height(24.dp))

            // Holds the chosen place until the TV reports it, so the slider does not jump back.
            var want by remember(p.id) { mutableStateOf<Float?>(null) }
            var sent by remember(p.id) { mutableLongStateOf(0L) }
            LaunchedEffect(p.time, sent) { if (sent > 0 && want != null) { if (abs(p.time - want!!) < 3000) { want = null; sent = 0 } else { delay(4000); want = null; sent = 0 } } }
            val at = want ?: p.time.toFloat()
            Slider(at.coerceIn(0f, maxOf(p.length, 1).toFloat()), { want = it; sent = 0 }, Modifier.fillMaxWidth(), enabled = p.length > 0, valueRange = 0f..maxOf(p.length, 1).toFloat(),
                onValueChangeFinished = { want?.let { Tv.play("seek", it.toLong()); sent = System.nanoTime() } })
            Row(Modifier.fillMaxWidth()) {
                Text(clock(at.toLong()), style = MaterialTheme.typography.bodyMedium); Spacer(Modifier.weight(1f))
                Text(if (p.length > 0) clock(p.length) else "", style = MaterialTheme.typography.bodyMedium)
            }
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Big(Icons.Rounded.SkipPrevious, "Previous") { Tv.play("prev") }
                Big(Icons.Rounded.Replay10, "Back 10 seconds") { Tv.play("skip", -10_000) }
                FilledIconButton({ Tv.play("toggle") }, Modifier.size(76.dp)) { PlayIcon(p, 40) }
                Big(Icons.Rounded.Forward30, "Forward 30 seconds") { Tv.play("skip", 30_000) }
                Big(Icons.Rounded.SkipNext, "Next") { Tv.play("next") }
            }
            queue.items.getOrNull(queue.index + 1)?.takeIf { queue.index >= 0 }?.let { Text("Next: ${it.title}", Modifier.padding(top = 20.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }

            Row(Modifier.padding(top = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Rounded.VolumeUp, "Volume")
                var v by remember { mutableStateOf<Float?>(null) }
                LaunchedEffect(info.volume, v) { if (v != null) { delay(1200); v = null } }
                Slider((v ?: info.volume.toFloat()).coerceIn(0f, info.volumeMax.toFloat()), { n -> if (n.toInt() != v?.toInt()) Tv.volume(n.toInt()); v = n }, Modifier.weight(1f).padding(start = 12.dp), valueRange = 0f..maxOf(info.volumeMax, 1).toFloat())
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                Choice(Icons.Rounded.Audiotrack, "Audio", p.audio.map { it.id to it.name }, p.audioNow, p.audio.size > 2) { Tv.play("audio", it.toLong()) }
                Choice(Icons.Rounded.Subtitles, "Subtitles", emptyList(), 0, true) { subs = true }
                Choice(Icons.Rounded.Speed, if (p.rate == 100) "Speed" else "${p.rate / 100f}x", listOf(50, 75, 100, 125, 150, 175, 200).map { it to "${it / 100f}x" }, p.rate, true) { Tv.play("rate", it.toLong()) }
                Choice(Icons.Rounded.Stop, "Stop", emptyList(), 0, true) { Tv.play("stop"); close() }
            }
        }
    }
}

@Composable
private fun Big(i: ImageVector, label: String, f: () -> Unit) { IconButton(f, Modifier.size(56.dp)) { Icon(i, label, Modifier.size(36.dp)) } }

@Composable
private fun Choice(icon: ImageVector, label: String, all: List<Pair<Int, String>>, now: Int, on: Boolean, pick: (Int) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        TextButton({ if (all.isEmpty()) pick(0) else menu = true }, enabled = on) { Column(horizontalAlignment = Alignment.CenterHorizontally) { Icon(icon, null); Text(label, style = MaterialTheme.typography.labelMedium) } }
        DropdownMenu(menu, { menu = false }) { for ((id, n) in all) DropdownMenuItem({ Text(if (id == -1) "Off" else n, color = if (id == now) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) }, { menu = false; pick(id) }) }
    }
}
