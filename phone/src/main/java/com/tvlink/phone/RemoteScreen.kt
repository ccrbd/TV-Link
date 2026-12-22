package com.tvlink.phone

import androidx.compose.foundation.layout.fillMaxHeight
import kotlin.math.roundToInt
import androidx.compose.animation.core.tween
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.draw.alpha
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Close
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RemoteScreen() {
    val link by Tv.link.collectAsState(); val info by Tv.info.collectAsState(); val player by Tv.player.collectAsState(); val name by Tv.name.collectAsState()
    val cast by CastService.state.collectAsState()
    var live by rememberSaveable { mutableStateOf(false) }
    var sheet by rememberSaveable { mutableStateOf("") }
    var how by remember { mutableStateOf(false) }
    val on = link == Link.ON
    // Keys go through the TV's keyboard; without it they do nothing, so they look switched off.
    val keys = on && info.keyboard
    val top: @Composable () -> Unit = {
        if (!on) Banner("Not connected to $name", "Try again", true) { Tv.retry() }
        else if (!info.keyboard) Banner("Arrows and typing need TV Link keyboard 2 on the TV", "How?", false) { how = true }
    }
    val tools: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tool(Icons.Rounded.Tv, if (live) "Hide TV" else "TV screen", live) { live = !live }
            Tool(Icons.Rounded.Keyboard, "Type", false) { sheet = "type" }
            Tool(Icons.Rounded.Apps, "Apps", false) { sheet = "apps" }
            Tool(Icons.Rounded.Language, "Web", false) { sheet = "web" }
            Tool(Icons.Rounded.ScreenShare, if (cast.on) "Casting" else "Cast", cast.on) { sheet = "cast" }
        }
    }
    val keysBlock: @Composable (androidx.compose.ui.unit.Dp) -> Unit = { pad ->
        Column(Modifier.alpha(if (keys) 1f else 0.4f), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(pad).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                val k = pad / 264.dp
                Pad(Icons.Rounded.KeyboardArrowUp, "Up", "UP", Modifier.align(Alignment.TopCenter), k)
                Pad(Icons.Rounded.KeyboardArrowDown, "Down", "DOWN", Modifier.align(Alignment.BottomCenter), k)
                Pad(Icons.Rounded.KeyboardArrowLeft, "Left", "LEFT", Modifier.align(Alignment.CenterStart), k)
                Pad(Icons.Rounded.KeyboardArrowRight, "Right", "RIGHT", Modifier.align(Alignment.CenterEnd), k)
                Box(Modifier.align(Alignment.Center).size(96.dp * k).clip(CircleShape).background(MaterialTheme.colorScheme.primary).press("OK", "OK", false), Alignment.Center) { Text("OK", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.titleLarge) }
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.SpaceEvenly) {
                Key(Icons.AutoMirrored.Rounded.ArrowBack, "Back", "BACK")
                Key(Icons.Rounded.Home, "Home", "HOME")
                if (player.on) Key(if (player.state == "playing") Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (player.state == "playing") "Pause" else "Play", "") { Tv.play("toggle") }
                else Key(Icons.Rounded.PlayArrow, "Play or pause", "PLAY_PAUSE", second = Icons.Rounded.Pause)
            }
        }
    }
    if (landscape()) {
        // Sideways: the keys on the left, at the height there is; the rest on the right.
        Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                keysBlock((maxHeight - 100.dp).coerceIn(140.dp, 264.dp))
            }
            Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                top(); tools()
                if (live) LiveView(info.screen, on, info.touch)
                VolumeBar(Modifier.padding(top = 8.dp, bottom = 16.dp).alpha(if (on) 1f else 0.4f))
            }
        }
    } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        top(); tools()
        if (live) LiveView(info.screen, on, info.touch)
        keysBlock(if (live) 196.dp else 264.dp)
        VolumeBar(Modifier.padding(top = 16.dp, bottom = 16.dp).alpha(if (on) 1f else 0.4f))
    }
    if (how) AlertDialog({ how = false }, { TextButton({ how = false; if (Tv.chooseKeyboard()) live = true }) { Text("Open it on the TV") } }, dismissButton = { TextButton({ how = false }) { Text("Close") } }, title = { Text("Turn on the arrows and typing") },
        text = { Text("On the TV: Settings, Common, Input Method, and choose TV Link keyboard 2.\n\nOr open that page from here, and tap the keyboard in the picture of the TV screen.\n\nThis also lets TV Link start together with the TV.") })
    if (sheet.isNotEmpty()) ModalBottomSheet({ sheet = "" }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
            when (sheet) {
                "type" -> TypeSheet()
                "apps" -> AppsSheet(on) { sheet = "" }
                "web" -> WebSheet(on) { sheet = ""; live = true }
                else -> CastPanel()
            }
        }
    }
}

/** One line at the top, only when something needs doing. */
@Composable
private fun Banner(text: String, action: String, bad: Boolean, act: () -> Unit) {
    val fg = if (bad) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer
    Surface(Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(12.dp), color = if (bad) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f).padding(vertical = 10.dp), style = MaterialTheme.typography.bodyMedium, color = fg)
            TextButton(act) { Text(action, color = fg) }
        }
    }
}

@Composable
private fun RowScope.Tool(icon: ImageVector, label: String, lit: Boolean, act: () -> Unit) {
    Surface({ Buzz.tap(); act() }, Modifier.weight(1f).height(64.dp), shape = RoundedCornerShape(16.dp),
        color = if (lit) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null)
            // Shrinks to fit: with large letters "TV screen" used to break after "TV", which then sat at the left.
            val s = MaterialTheme.typography.labelMedium
            androidx.compose.foundation.text.BasicText(label, Modifier.fillMaxWidth().padding(top = 4.dp, start = 2.dp, end = 2.dp), s.copy(color = androidx.compose.material3.LocalContentColor.current, textAlign = TextAlign.Center),
                softWrap = false, maxLines = 1, autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(8.sp, s.fontSize, 0.5.sp))
        }
    }
}

@Composable
private fun TypeSheet() {
    var text by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(300); runCatching { focus.requestFocus() } }
    fun send() { if (text.isNotEmpty()) { Tv.text(text); text = "" } }
    Text("Type on the TV", style = MaterialTheme.typography.titleMedium)
    Text("Goes into the box that is selected on the TV, such as a search box.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().padding(top = 12.dp).focusRequester(focus), placeholder = { Text("Text to send") }, singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions { send() }, trailingIcon = { IconButton(::send, enabled = text.isNotEmpty()) { Icon(Icons.AutoMirrored.Rounded.Send, "Send") } })
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton({ Tv.key("DELETE") }, Modifier.weight(1f)) { Icon(Icons.AutoMirrored.Rounded.Backspace, null); Text("Delete", Modifier.padding(start = 8.dp)) }
        OutlinedButton({ Tv.key("ENTER") }, Modifier.weight(1f)) { Icon(Icons.AutoMirrored.Rounded.KeyboardReturn, null); Text("Enter", Modifier.padding(start = 8.dp)) }
    }
}

/** Places to start from; the browser keeps its own back and forward. */
private val SITES = listOf("YouTube" to "https://m.youtube.com", "Facebook" to "https://m.facebook.com", "Google" to "https://www.google.com", "ISP files" to "https://fs.plus.net.bd")

/** An address, or words to search for. */
fun webAddress(t: String): String {
    val s = t.trim()
    return when {
        Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(s) -> s
        !s.contains(' ') && Regex("^[\\w-]+(\\.[\\w-]+)+(:\\d+)?(/.*)?$").matches(s) -> "https://$s"
        else -> "https://www.google.com/search?q=" + android.net.Uri.encode(s)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WebSheet(on: Boolean, done: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    fun go(url: String) { Tv.web(url); done() }
    Text("Web on the TV", style = MaterialTheme.typography.titleMedium)
    Text("Opens in TV Link's browser. Tap on the TV screen to click, and use Type for search boxes. Video files play in TV Link's player.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().padding(top = 12.dp), placeholder = { Text("Address or search") }, singleLine = true, enabled = on,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go), keyboardActions = KeyboardActions { if (text.isNotBlank()) go(webAddress(text)) },
        trailingIcon = { IconButton({ go(webAddress(text)) }, enabled = on && text.isNotBlank()) { Icon(Icons.AutoMirrored.Rounded.Send, "Open") } })
    FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((n, u) in SITES) FilledTonalButton({ go(u) }, enabled = on) { Text(n) }
    }
    OutlinedButton({ Tv.webClose(); done() }, Modifier.padding(top = 8.dp), enabled = on) { Icon(Icons.Rounded.Close, null); Text("Close the browser", Modifier.padding(start = 8.dp)) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppsSheet(on: Boolean, done: () -> Unit) {
    var apps by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    LaunchedEffect(on) { if (on) apps = Tv.apps() ?: emptyList() }
    Text("Open on the TV", style = MaterialTheme.typography.titleMedium)
    val a = apps
    when {
        !on -> Text("Not connected to the TV.", Modifier.padding(top = 12.dp))
        a == null -> Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator() }
        a.isEmpty() -> Text("No apps found on the TV.", Modifier.padding(top = 12.dp))
        else -> FlowRow(Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((pkg, n) in a) FilledTonalButton({ Tv.launch(pkg); done() }) { Text(n, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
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
    Box(Modifier.padding(bottom = 12.dp).fillMaxWidth().aspectRatio(16 / 9f).clip(RoundedCornerShape(12.dp)).background(Color.Black), Alignment.Center) {
        val i = img
        var finger by remember { mutableStateOf<Offset?>(null) }
        val buzz = LocalHapticFeedback.current
        if (i != null) Image(i, "The TV screen now", Modifier.fillMaxSize().then(if (!touch) Modifier else Modifier.pointerInput(Unit) {
            // The picture is the whole TV screen, so a spot on it is the same spot on the TV.
            fun at(p: Offset) = (p.x / size.width).coerceIn(0f, 1f) to (p.y / size.height).coerceIn(0f, 1f)
            awaitEachGesture {
                val down = awaitFirstDown(); down.consume()
                Buzz.tap()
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
        var hint by remember { mutableStateOf(true) }
        LaunchedEffect(i != null) { if (i != null) { delay(4000); hint = false } }
        if (i != null && touch && hint) Text("Tap, hold or drag here to touch the TV. Reaches menus the arrows cannot.",
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.65f)).padding(8.dp), color = Color.White, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        finger?.let { f -> Box(Modifier.fillMaxSize().drawBehind { drawCircle(Color.White.copy(alpha = 0.55f), 14.dp.toPx(), f); drawCircle(Color.Black.copy(alpha = 0.6f), 14.dp.toPx(), f, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx())) }) }
    }
}

/** Reacts when touched, not when let go, and repeats while held like a real remote. */
@Composable
private fun Modifier.press(label: String, key: String, repeat: Boolean, other: (() -> Unit)? = null): Modifier {
    val scope = rememberCoroutineScope()
    val act = rememberUpdatedState(other ?: { Tv.key(key) })
    // Lights up at once while the finger is on it and fades after, so a press that took can be seen.
    var down by remember { mutableStateOf(false) }
    val glow by animateColorAsState(if (down) LocalContentColor.current.copy(alpha = 0.28f) else Color.Transparent, tween(if (down) 0 else 300), label = "press")
    return semantics { contentDescription = label; role = Role.Button; onClick { act.value(); true } }.drawBehind { drawRect(glow) }.pointerInput(key, repeat) {
        awaitEachGesture {
            awaitFirstDown()
            down = true; Buzz.tap(); act.value()
            val job: Job? = if (repeat) scope.launch { delay(450); while (true) { act.value(); delay(130) } } else null
            try { waitForUpOrCancellation() } finally { job?.cancel(); down = false }
        }
    }
}

@Composable
private fun Pad(i: ImageVector, label: String, key: String, modifier: Modifier, k: Float = 1f) { Box(modifier.size(84.dp * k).clip(CircleShape).press(label, key, true), Alignment.Center) { Icon(i, null, Modifier.size(44.dp * k)) } }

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
            // Lit while muted, so one look shows whether the TV is silent.
            FilledIconToggleButton(info.muted, { Buzz.tap(); Tv.key("MUTE") }, Modifier.padding(end = 6.dp).size(48.dp)) {
                Icon(Icons.AutoMirrored.Rounded.VolumeOff, if (info.muted) "Sound on" else "Mute")
            }
            Box(Modifier.size(56.dp, 48.dp).clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .press("Volume down", "", true) { dragged = Tv.volumeStep(-1).toFloat() }, Alignment.Center) { Icon(Icons.AutoMirrored.Rounded.VolumeDown, null) }
            Slider(now.toFloat(), { n -> if (n.roundToInt() != dragged?.roundToInt()) Tv.volume(n.roundToInt()); dragged = n },
                Modifier.weight(1f).padding(horizontal = 8.dp).semantics { contentDescription = "TV volume" }, valueRange = 0f..max.toFloat())
            Box(Modifier.size(56.dp, 48.dp).clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .press("Volume up", "", true) { dragged = Tv.volumeStep(1).toFloat() }, Alignment.Center) { Icon(Icons.AutoMirrored.Rounded.VolumeUp, null) }
        }
        Text(if (info.muted) "Muted · volume $now of $max" else "Volume $now of $max", style = MaterialTheme.typography.labelMedium,
            color = if (info.muted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Key(i: ImageVector, label: String, key: String, repeat: Boolean = false, lit: Boolean = false, second: ImageVector? = null, other: (() -> Unit)? = null) {
    Box(Modifier.size(88.dp, 56.dp).clip(RoundedCornerShape(28.dp)).background(if (lit) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh).press(label, key, repeat, other), Alignment.Center) {
        if (second == null) Icon(i, null)
        else Row(verticalAlignment = Alignment.CenterVertically) { Icon(i, null, Modifier.size(20.dp)); Icon(second, null, Modifier.size(20.dp)) }
    }
}

/** The phone is on its side: little height, so bars go to the side and screens use two columns. */
@Composable
fun landscape(): Boolean { val c = androidx.compose.ui.platform.LocalConfiguration.current; return c.screenWidthDp > c.screenHeightDp && c.screenHeightDp < 520 }
