package com.tvlink.phone

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.BitmapFactory
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Gamepad
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/** The TV's screen as last seen, shared by the small and the full view, so going from one to the other shows no gap. */
object TvPicture {
    var img by mutableStateOf<ImageBitmap?>(null)

    /** Fetches it again and again while [on]; [wide] asks for a sharper one, more often. */
    @Composable
    fun Watch(on: Boolean, wide: Boolean) {
        val owner = LocalLifecycleOwner.current
        LaunchedEffect(on, wide) {
            if (!on) return@LaunchedEffect
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    val t = System.currentTimeMillis()
                    val b = Tv.picture(wide)
                    if (b != null) withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(b, 0, b.size) }?.let { img = it.asImageBitmap() }
                    delay(((if (wide) 200 else 350) - (System.currentTimeMillis() - t)).coerceAtLeast(if (b == null) 500 else 50))
                }
            }
        }
    }
}

/** Fingers on the picture touch the TV at the same spot; [finger] shows where. */
fun Modifier.tvTouch(finger: (Offset?) -> Unit) = pointerInput(Unit) {
    // The picture is the whole TV screen, so a spot on it is the same spot on the TV.
    fun at(p: Offset) = (p.x / size.width).coerceIn(0f, 1f) to (p.y / size.height).coerceIn(0f, 1f)
    awaitEachGesture {
        val down = awaitFirstDown(); down.consume()
        Buzz.tap()
        finger(down.position)
        at(down.position).let { (x, y) -> Tv.touch("down", x, y) }
        var sent = down.position; var sentAt = System.currentTimeMillis()
        var last = down.position
        try {
            while (true) {
                val e = awaitPointerEvent()
                val c = e.changes.firstOrNull { it.id == down.id } ?: break
                c.consume(); last = c.position; finger(last)
                if (!c.pressed) break
                // Moves at most 25 times a second, and only when the finger really moved.
                if ((last - sent).getDistance() > 3f && System.currentTimeMillis() - sentAt > 40) {
                    at(last).let { (x, y) -> Tv.touch("move", x, y) }; sent = last; sentAt = System.currentTimeMillis()
                }
            }
        } finally { // also when the view goes away under the finger: the TV must not keep a finger down
            at(last).let { (x, y) -> Tv.touch("up", x, y) }
            finger(null)
        }
    }
}

@Composable
fun FingerMark(f: Offset) = Box(Modifier.fillMaxSize().drawBehind {
    drawCircle(Color.White.copy(alpha = 0.55f), 14.dp.toPx(), f); drawCircle(Color.Black.copy(alpha = 0.6f), 14.dp.toPx(), f, style = Stroke(2.dp.toPx()))
})

/** The way a stick is pushed: LEFT, RIGHT, UP, DOWN, or "" near the middle. The way it had ([was]) holds on a little, so a slanted push does not flicker. */
fun stickWay(x: Float, y: Float, reach: Float, was: String = ""): String {
    val ax = abs(x); val ay = abs(y)
    if (maxOf(ax, ay) < reach * (if (was.isEmpty()) 0.38f else 0.28f)) return ""
    val side = if (was == "LEFT" || was == "RIGHT") ax * 1.35f > ay else if (was == "UP" || was == "DOWN") ax > ay * 1.35f else ax > ay
    return if (side) (if (x < 0) "LEFT" else "RIGHT") else if (y < 0) "UP" else "DOWN"
}

/** The TV over the whole phone, on its side: touch it anywhere, with a joystick for the arrows that can be put where the thumb is. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TvFull(close: () -> Unit) {
    val c = LocalContext.current; val act = c as? Activity
    val link by Tv.link.collectAsState(); val info by Tv.info.collectAsState(); val player by Tv.player.collectAsState()
    val on = link == Link.ON
    val prefs = remember { c.getSharedPreferences("ui", 0) }
    var stick by remember { mutableStateOf(prefs.getBoolean("stick", true)) }
    var typing by remember { mutableStateOf(false) }
    BackHandler { close() }
    DisposableEffect(Unit) {
        val w = act?.window; val was = act?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        val bars = w?.let { WindowCompat.getInsetsController(it, it.decorView) }
        act?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        w?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            w?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            bars?.show(WindowInsetsCompat.Type.systemBars())
            act?.requestedOrientation = was
        }
    }
    TvPicture.Watch(on && info.screen, wide = true)

    Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { awaitEachGesture { awaitFirstDown() } }) {
        Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))) {
            Column(Modifier.width(56.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(vertical = 8.dp), Arrangement.SpaceEvenly, Alignment.CenterHorizontally) {
                Side(Icons.Rounded.FullscreenExit, "Leave full screen") { close() }
                Side(Icons.Rounded.Gamepad, if (stick) "Hide the joystick" else "Show the joystick", stick) { stick = !stick; prefs.edit().putBoolean("stick", stick).apply() }
                Side(Icons.Rounded.Keyboard, "Type") { typing = true }
                if (player.on) Side(if (player.state == "playing") Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (player.state == "playing") "Pause" else "Play") { Tv.play("toggle") }
                Side(Icons.AutoMirrored.Rounded.ArrowBack, "Back on the TV") { Tv.key("BACK") }
                Side(Icons.Rounded.Home, "Home on the TV") { Tv.key("HOME") }
            }
            Box(Modifier.weight(1f).fillMaxHeight(), Alignment.Center) {
                Box(Modifier.aspectRatio(16 / 9f), Alignment.Center) {
                    val i = TvPicture.img; var finger by remember { mutableStateOf<Offset?>(null) }
                    if (i != null && on && info.screen) Image(i, "The TV screen now", Modifier.fillMaxSize().then(if (info.touch) Modifier.tvTouch { finger = it } else Modifier))
                    else if (!on) Text("Not connected to the TV", color = Color.White)
                    else if (info.screen) CircularProgressIndicator()
                    else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("The TV has to allow this first.", color = Color.White)
                        Button({ Tv.askScreen() }, Modifier.padding(top = 8.dp)) { Text("Ask the TV") }
                    }
                    finger?.let { FingerMark(it) }
                }
            }
        }
        if (stick) Joystick(on && info.keyboard)
        var hint by remember { mutableStateOf(true) }
        LaunchedEffect(Unit) { delay(6000); hint = false }
        if (hint) Text(when {
            stick && !info.keyboard -> "The joystick needs TV Link keyboard 2 on the TV. Touching the picture works without it."
            stick -> "Touch the picture to touch the TV. Push the joystick for the arrows, tap it for OK, and drag its top handle to move it."
            else -> "Touch the picture to touch the TV."
        }, Modifier.align(Alignment.TopCenter).padding(top = 12.dp, start = 72.dp, end = 24.dp).clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.75f)).padding(12.dp, 8.dp),
            color = Color.White, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
    }
    if (typing) ModalBottomSheet({ typing = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) { TypeSheet() }
    }
}

@Composable
private fun Side(icon: ImageVector, name: String, lit: Boolean = false, act: () -> Unit) =
    IconButton({ Buzz.tap(); act() }, Modifier.size(48.dp)) { Icon(icon, name, tint = if (lit) MaterialTheme.colorScheme.primary else Color.White) }

/** Push for an arrow, hold to repeat (faster at the edge), tap the middle for OK. The handle on top moves it; its place is kept. */
@Composable
private fun BoxScope.Joystick(works: Boolean) {
    val c = LocalContext.current; val prefs = remember { c.getSharedPreferences("ui", 0) }
    val scope = rememberCoroutineScope()
    val base = 152.dp; val grip = 40.dp
    BoxWithConstraints(Modifier.matchParentSize().windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))) {
        val d = LocalDensity.current
        val roomX = with(d) { (maxWidth - base).toPx() }.coerceAtLeast(1f); val roomY = with(d) { (maxHeight - base - grip).toPx() }.coerceAtLeast(1f)
        // Kept as a part of the free room, so it is in sight on any screen.
        var fx by remember { mutableFloatStateOf(prefs.getFloat("stickX", 0.98f)) }; var fy by remember { mutableFloatStateOf(prefs.getFloat("stickY", 0.92f)) }
        var knob by remember { mutableStateOf(Offset.Zero) }
        var way by remember { mutableStateOf("") }
        var ok by remember { mutableStateOf(false) }
        Column(Modifier.offset { IntOffset((fx * roomX).roundToInt(), (fy * roomY).roundToInt()) }.width(base).alpha(if (works) 1f else 0.45f), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(72.dp, grip).semantics { contentDescription = "Move the joystick" }.pointerInput(roomX, roomY) {
                detectDragGestures(onDragEnd = { prefs.edit().putFloat("stickX", fx).putFloat("stickY", fy).apply() }) { ch, by ->
                    ch.consume(); fx = (fx + by.x / roomX).coerceIn(0f, 1f); fy = (fy + by.y / roomY).coerceIn(0f, 1f)
                }
            }, Alignment.Center) {
                Box(Modifier.size(44.dp, 24.dp).clip(CircleShape).background(Color(0x99000000)), Alignment.Center) { Icon(Icons.Rounded.OpenWith, null, Modifier.size(18.dp), tint = Color.White) }
            }
            Box(Modifier.size(base).clip(CircleShape).background(Color(0x8C1B2C2E)).drawBehind { drawCircle(Color.White.copy(alpha = 0.35f), size.minDimension / 2 - 1.dp.toPx(), style = Stroke(2.dp.toPx())) }
                .semantics { contentDescription = "Joystick" }
                .pointerInput(Unit) {
                    val mid = Offset(size.width / 2f, size.height / 2f); val reach = size.width / 2f - 30.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(); down.consume()
                        var pushed = false; var far = false
                        var job: kotlinx.coroutines.Job? = null
                        fun move(p: Offset) {
                            val v = p - mid; val len = v.getDistance()
                            knob = if (len > reach) v * (reach / len) else v
                            far = len > reach * 0.9f
                            val w = stickWay(v.x, v.y, reach, way)
                            if (w == way) return
                            way = w; job?.cancel(); job = null
                            if (w.isEmpty()) return
                            pushed = true; Tv.key(w); Buzz.tap()
                            job = scope.launch { delay(420); while (true) { Tv.key(w); Buzz.tap(); delay(if (far) 110 else 220) } }
                        }
                        try {
                            move(down.position); ok = !pushed
                            while (true) {
                                val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                ch.consume(); move(ch.position); if (pushed) ok = false
                                if (!ch.pressed) { if (!pushed) { Tv.key("OK"); Buzz.tap() }; break }
                            }
                        } finally { job?.cancel(); way = ""; knob = Offset.Zero; ok = false }
                    }
                }) {
                @Composable fun arrow(i: ImageVector, w: String, a: Alignment) =
                    Icon(i, null, Modifier.align(a).padding(2.dp).size(30.dp), tint = if (way == w) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.8f))
                arrow(Icons.Rounded.KeyboardArrowUp, "UP", Alignment.TopCenter); arrow(Icons.Rounded.KeyboardArrowDown, "DOWN", Alignment.BottomCenter)
                arrow(Icons.Rounded.KeyboardArrowLeft, "LEFT", Alignment.CenterStart); arrow(Icons.Rounded.KeyboardArrowRight, "RIGHT", Alignment.CenterEnd)
                Box(Modifier.align(Alignment.Center).offset { IntOffset(knob.x.roundToInt(), knob.y.roundToInt()) }.size(60.dp).clip(CircleShape)
                    .background(if (ok || way.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)), Alignment.Center) {
                    Text("OK", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}
