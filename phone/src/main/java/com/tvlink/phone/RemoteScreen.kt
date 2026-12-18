package com.tvlink.phone

import kotlin.math.roundToInt
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.KeyboardReturn
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun RemoteScreen() {
    val link by Tv.link.collectAsState(); val info by Tv.info.collectAsState(); val player by Tv.player.collectAsState()
    var live by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        ShareScreenCard()
        if (live) LiveView(info.screen, link == Link.ON, info.touch)
        if (live && info.touch && info.screen) Text("Tap, hold or drag on the picture to touch the TV there. This also reaches menus the arrows cannot.",
            Modifier.fillMaxWidth().padding(bottom = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FilterChip(live, { live = !live }, { Text(if (live) "Hide the TV screen" else "Show the TV screen") })
        if (link == Link.ON && !info.keyboard) Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text("To use the arrows and typing: on the TV open Settings, Common, Input Method, and choose TV Link keyboard 2.", Modifier.padding(16.dp))
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.size(264.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
            Pad(Icons.Rounded.KeyboardArrowUp, "Up", "UP", Modifier.align(Alignment.TopCenter))
            Pad(Icons.Rounded.KeyboardArrowDown, "Down", "DOWN", Modifier.align(Alignment.BottomCenter))
            Pad(Icons.Rounded.KeyboardArrowLeft, "Left", "LEFT", Modifier.align(Alignment.CenterStart))
            Pad(Icons.Rounded.KeyboardArrowRight, "Right", "RIGHT", Modifier.align(Alignment.CenterEnd))
            Box(Modifier.align(Alignment.Center).size(96.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary).press("OK", "OK", false), Alignment.Center) { Text("OK", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.titleLarge) }
        }
        Row(Modifier.fillMaxWidth().padding(top = 20.dp), Arrangement.SpaceEvenly) {
            Key(Icons.AutoMirrored.Rounded.ArrowBack, "Back", "BACK")
            Key(Icons.Rounded.Home, "Home", "HOME")
            if (player.on) Key(Icons.Rounded.PlayArrow, "Play or pause", "") { Tv.play("toggle") } else Key(Icons.Rounded.PlayArrow, "Play or pause", "PLAY_PAUSE")
        }
        VolumeBar(Modifier.padding(top = 16.dp))
        var text by rememberSaveable { mutableStateOf("") }
        fun send() { if (text.isNotEmpty()) { Tv.text(text); text = "" } }
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().padding(top = 20.dp), label = { Text("Type on the TV") }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions { send() }, trailingIcon = { IconButton(::send, enabled = text.isNotEmpty()) { Icon(Icons.AutoMirrored.Rounded.Send, "Send") } })
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton({ Tv.key("DELETE") }, Modifier.weight(1f)) { Icon(Icons.AutoMirrored.Rounded.Backspace, null); Text("Delete", Modifier.padding(start = 8.dp)) }
            OutlinedButton({ Tv.key("ENTER") }, Modifier.weight(1f)) { Icon(Icons.AutoMirrored.Rounded.KeyboardReturn, null); Text("Enter", Modifier.padding(start = 8.dp)) }
        }
        var apps by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
        LaunchedEffect(link) { if (link == Link.ON) Tv.apps()?.let { apps = it } }
        if (apps.isNotEmpty()) {
            Text("Open on the TV", Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(apps, { it.first }) { (pkg, name) -> AssistChip({ Tv.launch(pkg) }, { Text(name) }) } }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun LiveView(allowed: Boolean, on: Boolean, touch: Boolean) {
    var img by remember { mutableStateOf<ImageBitmap?>(null) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(allowed, on) {
        if (!allowed || !on) { img = null; return@LaunchedEffect }
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val t = System.currentTimeMillis()
                val b = Tv.picture()
                if (b != null) BitmapFactory.decodeByteArray(b, 0, b.size)?.let { img = it.asImageBitmap() }
                delay((350 - (System.currentTimeMillis() - t)).coerceAtLeast(if (b == null) 500 else 50))
            }
        }
    }
    Box(Modifier.padding(bottom = 8.dp).fillMaxWidth().aspectRatio(16 / 9f).clip(RoundedCornerShape(12.dp)).background(Color.Black), Alignment.Center) {
        val i = img
        var finger by remember { mutableStateOf<Offset?>(null) }
        val buzz = LocalHapticFeedback.current
        if (i != null) Image(i, "The TV screen now", Modifier.fillMaxSize().then(if (!touch) Modifier else Modifier.pointerInput(Unit) {
            // The picture is the whole TV screen, so a spot on it is the same spot on the TV.
            fun at(p: Offset) = (p.x / size.width).coerceIn(0f, 1f) to (p.y / size.height).coerceIn(0f, 1f)
            awaitEachGesture {
                val down = awaitFirstDown(); down.consume()
                buzz.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                finger = down.position
                at(down.position).let { (x, y) -> Tv.touch("down", x, y) }
                var sent = down.position; var sentAt = System.currentTimeMillis()
                var last = down.position
                while (true) {
                    val e = awaitPointerEvent()
                    val c = e.changes.firstOrNull { it.id == down.id } ?: break
                    c.consume(); last = c.position; finger = last
                    if (!c.pressed) break
                    // Moves at most 25 times a second, and only when the finger really moved.
                    if ((last - sent).getDistance() > 3f && System.currentTimeMillis() - sentAt > 40) {
                        at(last).let { (x, y) -> Tv.touch("move", x, y) }; sent = last; sentAt = System.currentTimeMillis()
                    }
                }
                at(last).let { (x, y) -> Tv.touch("up", x, y) }
                finger = null
            }
        }))
        else if (!on) Text("Not connected", color = Color.White)
        else if (allowed) CircularProgressIndicator()
        else Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("The TV has to allow this first.", color = Color.White)
            Button({ Tv.askScreen() }, Modifier.padding(top = 8.dp)) { Text("Ask the TV") }
        }
        finger?.let { f -> Box(Modifier.fillMaxSize().drawBehind { drawCircle(Color.White.copy(alpha = 0.55f), 14.dp.toPx(), f); drawCircle(Color.Black.copy(alpha = 0.6f), 14.dp.toPx(), f, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx())) }) }
    }
}

/** Reacts when touched, not when let go, and repeats while held like a real remote. */
@Composable
private fun Modifier.press(label: String, key: String, repeat: Boolean, other: (() -> Unit)? = null): Modifier {
    val scope = rememberCoroutineScope(); val buzz = LocalHapticFeedback.current
    val act = rememberUpdatedState(other ?: { Tv.key(key) })
    return semantics { contentDescription = label; role = Role.Button; onClick { act.value(); true } }.pointerInput(key, repeat) {
        awaitEachGesture {
            awaitFirstDown()
            buzz.performHapticFeedback(HapticFeedbackType.TextHandleMove); act.value()
            val job: Job? = if (repeat) scope.launch { delay(450); while (true) { act.value(); delay(130) } } else null
            try { waitForUpOrCancellation() } finally { job?.cancel() }
        }
    }
}

@Composable
private fun Pad(i: ImageVector, label: String, key: String, modifier: Modifier) { Box(modifier.size(84.dp).clip(CircleShape).press(label, key, true), Alignment.Center) { Icon(i, null, Modifier.size(44.dp)) } }

/** The TV's volume: − and + (hold to repeat), a bar to drag, and how loud it is now. */
@Composable
fun VolumeBar(modifier: Modifier = Modifier) {
    val info by Tv.info.collectAsState()
    val max = maxOf(info.volumeMax, 1)
    var dragged by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(info.volume, dragged) { if (dragged != null) { delay(1200); dragged = null } }
    val now = (dragged?.roundToInt() ?: info.volume).coerceIn(0, max)
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(56.dp, 48.dp).clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .press("Volume down", "", true) { dragged = Tv.volumeStep(-1).toFloat() }, Alignment.Center) { Icon(Icons.AutoMirrored.Rounded.VolumeDown, null) }
            Slider(now.toFloat(), { n -> if (n.roundToInt() != dragged?.roundToInt()) Tv.volume(n.roundToInt()); dragged = n },
                Modifier.weight(1f).padding(horizontal = 8.dp), valueRange = 0f..max.toFloat())
            Box(Modifier.size(56.dp, 48.dp).clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .press("Volume up", "", true) { dragged = Tv.volumeStep(1).toFloat() }, Alignment.Center) { Icon(Icons.AutoMirrored.Rounded.VolumeUp, null) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (info.muted) "Muted · volume $now of $max" else "Volume $now of $max", style = MaterialTheme.typography.titleSmall)
            TextButton({ Tv.key("MUTE") }) {
                Icon(if (info.muted) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff, null, Modifier.size(18.dp))
                Text(if (info.muted) "Sound on" else "Mute", Modifier.padding(start = 6.dp))
            }
        }
    }
}

@Composable
private fun Key(i: ImageVector, label: String, key: String, repeat: Boolean = false, lit: Boolean = false, other: (() -> Unit)? = null) {
    Box(Modifier.size(88.dp, 56.dp).clip(RoundedCornerShape(28.dp)).background(if (lit) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh).press(label, key, repeat, other), Alignment.Center) { Icon(i, null) }
}
