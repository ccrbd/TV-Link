package com.tvlink.phone

import androidx.compose.foundation.clickable
import androidx.compose.runtime.SideEffect
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarDuration
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.input.nestedscroll.nestedScroll

import androidx.compose.material3.RadioButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Checkbox

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.AddLink
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest

/** Something to play that is not from the list: a link, or a video another app shared. */
/** One video from another app: a file on this phone ([path]) or a web address ([url]), with subtitles the app gave along. */
class SharedVideo(val title: String, val url: String = "", val path: String = "", val subs: List<org.json.JSONObject> = emptyList())
/** What another app gave: videos go to the queue; photos make a slideshow, with the songs behind them; songs alone play as music. */
class Offer(val videos: List<SharedVideo> = emptyList(), val photos: List<String> = emptyList(), val songs: List<Triple<String, String, String>> = emptyList(), val skipped: Int = 0)

class MainActivity : ComponentActivity() {
    companion object { val offer = MutableStateFlow<Offer?>(null); @Volatile var volumeShown = false }

    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { Library.load(this) }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge()
        setContent { AppTheme { Root(::askVideos) } }
        if (b == null) take(intent)
        val want = buildList {
            if (!Library.allowed(this@MainActivity)) addAll(Library.permissions())
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (b == null && want.isNotEmpty()) ask.launch(want.toTypedArray())
    }

    private fun askVideos() {
        val never = !Library.allowed(this) && Library.permissions().none { shouldShowRequestPermissionRationale(it) } && getPreferences(0).getBoolean("asked", false)
        getPreferences(0).edit().putBoolean("asked", true).apply()
        if (never) startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) else ask.launch(Library.permissions())
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); take(i) }

    private fun take(i: Intent?) {
        i ?: return
        @Suppress("DEPRECATION")
        val uris: List<Uri> = when (i.action) {
            Intent.ACTION_VIEW -> listOfNotNull(i.data)
            Intent.ACTION_SEND -> listOfNotNull(i.getParcelableExtra(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else -> return
        }
        val o = if (uris.isEmpty()) link(i.getStringExtra(Intent.EXTRA_TEXT).orEmpty())?.let { Offer(listOf(it)) } else offerOf(i, uris)
        offer.value = o?.takeIf { it.videos.isNotEmpty() || it.photos.isNotEmpty() || it.songs.isNotEmpty() }
            ?: run { Tv.messages.tryEmit("There is no video, photo, song or link in that"); null }
    }

    private fun offerOf(i: Intent, uris: List<Uri>): Offer {
        val videos = mutableListOf<SharedVideo>(); val photos = mutableListOf<String>(); val songs = mutableListOf<Triple<String, String, String>>()
        var skipped = 0
        for (u in uris.take(1000)) {
            val web = u.scheme?.lowercase() in setOf("http", "https", "rtsp", "rtmp")
            val type = (if (uris.size == 1) i.type else null) ?: (if (web) null else runCatching { contentResolver.getType(u) }.getOrNull()) ?: typeOf(u.lastPathSegment.orEmpty())
            when {
                type.startsWith("image/") -> if (web) skipped++ else photos += FileServer.share(u, 'p')
                type.startsWith("audio/") -> if (web) skipped++ else songs += Triple(FileServer.share(u, 'a'), FileServer.nameOf(this, u), "")
                web -> videos += SharedVideo(i.getStringExtra("title") ?: (u.lastPathSegment ?: u.toString()), url = u.toString(), subs = subsFrom(i))
                else -> videos += SharedVideo(i.getStringExtra("title")?.takeIf { uris.size == 1 } ?: FileServer.nameOf(this, u), path = FileServer.share(u), subs = if (uris.size == 1) subsFrom(i) else emptyList())
            }
        }
        return Offer(videos, photos, songs, skipped)
    }

    /** Subtitles a player app hands over with "play in another player" (the way MX Player and VLC do it). */
    private fun subsFrom(i: Intent): List<org.json.JSONObject> = runCatching {
        @Suppress("DEPRECATION") val given = i.getParcelableArrayExtra("subs")?.mapNotNull { it as? Uri }.orEmpty() + listOfNotNull(i.getStringExtra("subtitles_location")?.let { Uri.parse(it) })
        val names = i.getStringArrayExtra("subs.name")
        given.take(8).mapIndexedNotNull { k, u ->
            val name = names?.getOrNull(k) ?: u.lastPathSegment?.substringAfterLast('/') ?: "Subtitles"
            val kind = name.substringAfterLast('.', "srt").lowercase().takeIf { it.length in 2..4 } ?: "srt"
            when (u.scheme?.lowercase()) {
                "http", "https" -> org.json.JSONObject().put("url", u.toString()).put("name", name).put("ext", kind)
                "content", "file" -> org.json.JSONObject().put("path", FileServer.shareSub(u, kind)).put("name", name).put("ext", kind)
                else -> null
            }
        }
    }.getOrDefault(emptyList())

    override fun onStart() { super.onStart(); LinkService.visible.value = true; Library.load(this); if (Tv.paired.value) LinkService.start(this) }
    override fun onStop() { LinkService.visible.value = false; super.onStop() }

    /** The phone's volume buttons change the TV's volume. */
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val d = when (e.keyCode) { KeyEvent.KEYCODE_VOLUME_UP -> 1; KeyEvent.KEYCODE_VOLUME_DOWN -> -1; else -> return super.dispatchKeyEvent(e) }
        if (Tv.link.value != Link.ON) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_DOWN) { val n = Tv.volumeStep(d); if (!volumeShown) Tv.messages.tryEmit("TV volume $n of ${Tv.info.value.volumeMax}") }
        return true
    }
}

fun link(text: String): SharedVideo? = Regex("(https?|rtsp|rtmp)://\\S+", RegexOption.IGNORE_CASE).find(text)?.value?.let { SharedVideo(Uri.parse(it).lastPathSegment ?: it, url = it) }

/** A web address of a video file or stream, not of a page. */
fun videoFile(url: String) = Uri.parse(url).let { u -> u.scheme?.lowercase() in setOf("rtsp", "rtmp") ||
    u.path.orEmpty().substringAfterLast('.', "").lowercase() in setOf("mp4", "mkv", "webm", "avi", "mov", "m4v", "ts", "m3u8", "flv", "3gp", "mpd", "wmv", "mpg", "mpeg") }

/** A file's type from its name, for apps that do not say. */
private fun typeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
    "jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp" -> "image/*"
    "mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "wma", "amr" -> "audio/*"
    else -> "video/*"
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = darkColorScheme(
        primary = Color(0xFF5EC8A8), onPrimary = Color(0xFF00382A), primaryContainer = Color(0xFF12483A), onPrimaryContainer = Color(0xFFB5F0DB),
        secondary = Color(0xFFA9CDC0), onSecondary = Color(0xFF12352B), secondaryContainer = Color(0xFF1F3D38), onSecondaryContainer = Color(0xFFCBE9DE),
        background = Color(0xFF0C181A), onBackground = Color(0xFFE0E9E7), surface = Color(0xFF0C181A), onSurface = Color(0xFFE0E9E7),
        surfaceVariant = Color(0xFF1D2D2F), onSurfaceVariant = Color(0xFFA3B5B3), outline = Color(0xFF5E7371), outlineVariant = Color(0xFF2A3B3D),
        inverseSurface = Color(0xFFD5E5E1), inverseOnSurface = Color(0xFF152022), inversePrimary = Color(0xFF0B6B53),
        surfaceContainerLowest = Color(0xFF081214), surfaceContainerLow = Color(0xFF101E20), surfaceContainer = Color(0xFF142426), surfaceContainerHigh = Color(0xFF1B2C2E), surfaceContainerHighest = Color(0xFF233638),
    )
    val light = lightColorScheme(
        primary = Color(0xFF0B6B53), onPrimary = Color.White, primaryContainer = Color(0xFFBDEEDC), onPrimaryContainer = Color(0xFF00382A),
        secondary = Color(0xFF3F6457), onSecondary = Color.White, secondaryContainer = Color(0xFFCFE8DE), onSecondaryContainer = Color(0xFF12352B),
        background = Color(0xFFF6FAF9), onBackground = Color(0xFF152022), surface = Color(0xFFF6FAF9), onSurface = Color(0xFF152022),
        surfaceVariant = Color(0xFFDFE8E6), onSurfaceVariant = Color(0xFF4A5B59), outline = Color(0xFF7A8C8A), outlineVariant = Color(0xFFCAD6D4),
        inverseSurface = Color(0xFF22322F), inverseOnSurface = Color(0xFFE8F1EF), inversePrimary = Color(0xFF5EC8A8),
        surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF0F5F4), surfaceContainer = Color(0xFFEAF1EF), surfaceContainerHigh = Color(0xFFE4ECEA), surfaceContainerHighest = Color(0xFFDDE7E5),
    )
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, content = content) }
}

@Composable
private fun Root(askVideos: () -> Unit) {
    val paired by Tv.paired.collectAsState()
    if (paired) Main(askVideos) else PairScreen()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Main(askVideos: () -> Unit) {
    val c = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var big by rememberSaveable { mutableStateOf(false) }
    var full by rememberSaveable { mutableStateOf(false) }
    var paste by remember { mutableStateOf(false) }
    var forget by remember { mutableStateOf(false) }
    var away by remember { mutableStateOf(false) }
    val player by Tv.player.collectAsState(); val queue by Tv.queue.collectAsState()
    val link by Tv.link.collectAsState(); val name by Tv.name.collectAsState(); val info by Tv.info.collectAsState(); val show by Tv.show.collectAsState()
    val offer by MainActivity.offer.collectAsState(); val cast by CastService.state.collectAsState()
    // The Remote and the player show the volume themselves, so the phone's volume keys need no message there.
    SideEffect { MainActivity.volumeShown = tab == 0 && !full || (big && player.on) }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        merge(Tv.messages.map { Tv.Note(it) }, Tv.notes).collectLatest { n ->
            var acted = false
            try {
                acted = snack.showSnackbar(n.text, n.action, withDismissAction = true, duration = if (n.action != null) SnackbarDuration.Long else SnackbarDuration.Short) == SnackbarResult.ActionPerformed
                if (acted) n.act?.invoke()
            } finally { if (!acted) n.done?.invoke() } // also when a newer message replaces this one
        }
    }
    LaunchedEffect(Unit) { LinkService.start(c) }

    val land = landscape()
    val dp = with(androidx.compose.ui.platform.LocalDensity.current) { 1.dp.toPx() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val bars = remember(dp) { Bars(scope, pull = 100 * dp, push = 24 * dp) }
    LaunchedEffect(tab, land) { bars.show() } // a new place starts with everything in sight
    val left = (queue.items.size - queue.index - 1).coerceAtLeast(0)
    // The six places: along the bottom upright, down the left side when the phone is on its side.
    val places = listOf(
        Triple("Remote", Icons.Rounded.SettingsRemote, 0), Triple("Videos", Icons.Rounded.VideoLibrary, 1), Triple("Library", Icons.Rounded.LiveTv, 2),
        Triple("Photos", Icons.Rounded.PhotoLibrary, 3), Triple("Music", Icons.Rounded.LibraryMusic, 4), Triple("Queue", Icons.AutoMirrored.Rounded.PlaylistPlay, 5))
    val placeIcon: @Composable (Triple<String, androidx.compose.ui.graphics.vector.ImageVector, Int>) -> Unit = { (_, icon, i) ->
        if (i == 5) BadgedBox({ if (left > 0) Badge(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) { Text("$left") } }) { Icon(icon, null) }
        else Icon(icon, null)
    }
    Row(Modifier.fillMaxSize()) {
    if (land) androidx.compose.material3.NavigationRail(Modifier.fillMaxHeight().verticalScroll(rememberScrollState())) {
        places.forEach { p -> androidx.compose.material3.NavigationRailItem(tab == p.third, { tab = p.third }, { placeIcon(p) }, label = { Text(p.first) }) }
    }
    Box(Modifier.weight(1f).fillMaxHeight()) {
        Scaffold(
            topBar = { androidx.compose.runtime.CompositionLocalProvider(LocalBars provides bars) {
                val status = if (link == Link.ON) "Connected to $name" else "Looking for $name… tap to try now"
                val statusColor = if (link == Link.ON) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                // The status bar keeps its strip; only the bar under it slides away.
                Column(Modifier.background(MaterialTheme.colorScheme.surface).windowInsetsPadding(androidx.compose.material3.TopAppBarDefaults.windowInsets.only(WindowInsetsSides.Top))) {
                TopAppBar(modifier = Modifier.hideUp(0), windowInsets = androidx.compose.material3.TopAppBarDefaults.windowInsets.only(WindowInsetsSides.Horizontal), expandedHeight = if (land) 48.dp else androidx.compose.material3.TopAppBarDefaults.TopAppBarExpandedHeight, title = {
                    if (land) Row(if (link == Link.ON) Modifier else Modifier.clickable { Tv.retry() }, verticalAlignment = Alignment.CenterVertically) {
                        Text(places[tab].first, style = MaterialTheme.typography.titleMedium)
                        Text("  ·  $status", style = MaterialTheme.typography.bodySmall, color = statusColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } else Column(if (link == Link.ON) Modifier else Modifier.clickable { Tv.retry() }) {
                        Text(places[tab].first)
                        Text(status, style = MaterialTheme.typography.bodySmall, color = statusColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }, actions = {
                    IconButton({ paste = true }) { Icon(Icons.Rounded.AddLink, "Play a link") }
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                        DropdownMenu(menu, { menu = false }) {
                            if (!unlimited(c)) DropdownMenuItem({ Text("Keep running in the background") }, { menu = false; askUnlimited(c) })
                            DropdownMenuItem({ Text("Videos away from home: ${Shrink.size(c).label}") }, { menu = false; away = true })
                            val buzz by Buzz.on.collectAsState()
                            DropdownMenuItem({ Text("Vibrate when a button is pressed") }, { Buzz.set(!buzz) }, trailingIcon = { Checkbox(buzz, { Buzz.set(it) }) })
                            DropdownMenuItem({ Text("Check for updates") }, { menu = false; Tv.checkUpdates() })
                            DropdownMenuItem({ Text("Use another TV") }, { menu = false; forget = true })
                            DropdownMenuItem({ Text("App ${BuildConfig.VERSION_NAME}, TV ${info.version.ifEmpty { "?" }}") }, {}, enabled = false)
                        }
                    }
                })
                }
            } },
            bottomBar = { androidx.compose.runtime.CompositionLocalProvider(LocalBars provides bars) {
                Column {
                    if (cast.on || cast.starting) CastBar(cast)
                    if (show.on) { if (show.music) MusicBar(show) else ShowBar(show) }
                    if (player.on) MiniPlayer(player) { big = true }
                    // What is playing stays; the tabs slide away, and the gesture strip keeps its place under them.
                    Column(if (land) Modifier else Modifier.background(androidx.compose.material3.NavigationBarDefaults.containerColor)) {
                        if (!land) NavigationBar(Modifier.hideDown(), windowInsets = WindowInsets(0, 0, 0, 0)) {
                            places.forEach { p -> NavigationBarItem(tab == p.third, { tab = p.third }, { placeIcon(p) }, label = { Text(p.first) }) }
                        }
                        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                    }
                }
            } },
            snackbarHost = { SnackbarHost(snack) { Message(it) } },
        ) { pad ->
            Box(Modifier.padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize().nestedScroll(bars.scroll)) {
                BackHandler(tab != 0 && !big) { tab = 0 }
                androidx.compose.runtime.CompositionLocalProvider(LocalBars provides bars) {
                    when (tab) { 0 -> RemoteScreen(full) { full = true }; 1 -> VideosScreen(askVideos); 2 -> OnlineScreen(); 3 -> PhotosScreen(); 4 -> MusicScreen(); else -> QueueScreen { tab = 1 } }
                }
            }
        }
    }
    }
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(big && player.on, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
            BackHandler { big = false }
            PlayerScreen(player) { big = false }
        }
    }
    if (full) {
        TvFull { full = false }
        Box(Modifier.fillMaxSize()) { SnackbarHost(snack, Modifier.align(Alignment.BottomCenter)) { Message(it) } }
    }
    LaunchedEffect(player.on) { if (!player.on) { delay(400); if (!Tv.player.value.on) big = false } }
    if (paste) PasteDialog { paste = false }
    offer?.let { o -> OfferDialog(o) { MainActivity.offer.value = null } }
    if (away) AlertDialog({ away = false }, title = { Text("Videos away from home") },
        text = {
            Column {
                Text("When the TV can reach this phone only through its own connection (mobile data, VPN), the phone makes a smaller copy as the video plays. At home on Wi-Fi videos always go as they are.", style = MaterialTheme.typography.bodyMedium)
                val now = Shrink.size(c)
                Shrink.Size.entries.forEach { s ->
                    Row(Modifier.fillMaxWidth().clickable { Shrink.setSize(c, s); away = false }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(s == now, { Shrink.setSize(c, s); away = false }); Text(s.label)
                    }
                }
            }
        }, confirmButton = { TextButton({ away = false }) { Text("Close") } })
    if (forget) AlertDialog({ forget = false }, title = { Text("Use another TV?") }, text = { Text("This phone forgets $name. To use it again, enter a new code from the TV.") },
        confirmButton = { TextButton({ forget = false; Tv.forget() }) { Text("Forget $name") } }, dismissButton = { TextButton({ forget = false }) { Text("Cancel") } })
}

fun unlimited(c: android.content.Context) = c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)
@SuppressLint("BatteryLife") // installed by hand, not from a store; without it many phones cut the video when the screen goes off
fun askUnlimited(c: android.content.Context) { runCatching { c.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${c.packageName}"))) } }

@Composable
private fun PasteDialog(close: () -> Unit) {
    @Suppress("DEPRECATION") val clip = LocalClipboardManager.current
    var text by rememberSaveable { mutableStateOf("") }
    // A copied link is usually why this opens, so it is filled in at once.
    LaunchedEffect(Unit) { if (text.isEmpty()) clip.getText()?.text?.let { link(it) }?.let { text = it.url } }
    val ok = link(text)
    AlertDialog(close, title = { Text("Play a link") }, text = {
        Column {
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text("https://…") }, maxLines = 4, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                supportingText = { Text(if (text.isNotBlank() && ok == null) "This is not a link" else "A YouTube or Facebook video, a video file or stream, or any web page") }, isError = text.isNotBlank() && ok == null,
                trailingIcon = { if (text.isNotEmpty()) IconButton({ text = "" }) { Icon(Icons.Rounded.Close, "Clear") } })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ text = clip.getText()?.text.orEmpty() }) { Icon(Icons.Rounded.ContentPaste, null); Text("Paste", Modifier.padding(start = 8.dp)) }
                // A page rather than a video: YouTube, Facebook, a file server's list.
                OutlinedButton({ Tv.web(ok!!.url); close() }, enabled = ok != null && !ok.url.startsWith("rt")) { Text("Open as web page") }
            }
        }
    }, confirmButton = {
        Row {
            TextButton(close) { Text("Cancel") }
            TextButton({ Tv.addLink(ok!!.url, "end"); close() }, enabled = ok != null) { Text("Add to queue") }
            TextButton({ Tv.addLink(ok!!.url, "now"); close() }, enabled = ok != null) { Text("Play now") }
        }
    })
}

@Composable
private fun OfferDialog(o: Offer, close: () -> Unit) {
    val link by Tv.link.collectAsState()
    val on = link == Link.ON
    val v = o.videos; val p = o.photos; val s = o.songs
    fun count(n: Int, one: String) = if (n == 1) "1 $one" else "$n ${one}s"
    val what = when {
        v.isNotEmpty() -> if (v.size == 1) v[0].title else count(v.size, "video")
        p.isNotEmpty() -> count(p.size, "photo") + if (s.isNotEmpty()) " with " + count(s.size, "song") else ""
        else -> if (s.size == 1) s[0].second else count(s.size, "song")
    }
    val left = o.skipped + if (v.isNotEmpty()) p.size + s.size else 0
    // One YouTube or Facebook video: the TV plays just that. Its name is looked up, to see that it is the right one.
    val info by Tv.info.collectAsState()
    val clip = if (v.size == 1 && v[0].url.isNotEmpty() && info.clips) Clip.site(v[0].url) else null
    var named by remember(o) { mutableStateOf("") }
    LaunchedEffect(o, clip) { if (clip != null) named = Clip.title(v[0].url) }
    fun send(at: String) { Tv.addShared(if (clip != null) listOf(SharedVideo(named, v[0].url)) else v, at); close() }
    AlertDialog(close, title = { Text(if (v.isEmpty() && p.isNotEmpty()) "Show on ${Tv.name.value}" else "Play on ${Tv.name.value}") }, text = {
        Column {
            Text(if (clip != null) named.ifEmpty { "$clip video" } else what, maxLines = 4, overflow = TextOverflow.Ellipsis)
            if (v.size in 2..5) Text(v.joinToString("\n") { "• " + it.title }, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, maxLines = 5, overflow = TextOverflow.Ellipsis)
            if (v.size == 1 && v[0].subs.isNotEmpty()) Text("With subtitles from the app", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (left > 0) Text("${count(left, "item")} left out: share photos and songs apart from videos; web photos and songs cannot be shown.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (clip != null) Text("The TV plays only this video from $clip, and nobody can go on to others there.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!on) Text("Connecting to the TV…", Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }, confirmButton = {
        Row {
            TextButton(close) { Text("Cancel") }
            when {
                // A link to a page (YouTube, Facebook) rather than a video file opens in the TV's browser.
                clip == null && v.size == 1 && v[0].url.isNotEmpty() && !videoFile(v[0].url) -> {
                    TextButton({ Tv.addShared(v, "now"); close() }, enabled = on) { Text("Play as video") }
                    TextButton({ Tv.web(v[0].url); close() }, enabled = on) { Text("Open page") }
                }
                v.isNotEmpty() -> {
                    TextButton({ send("end") }, enabled = on) { Text("Add to queue") }
                    TextButton({ send("now") }, enabled = on) { Text("Play now") }
                }
                p.isNotEmpty() -> TextButton({ Tv.showShared(p, s); close() }, enabled = on) { Text("Show") }
                else -> TextButton({ Tv.showShared(emptyList(), s); close() }, enabled = on) { Text("Play") }
            }
        }
    })
}

@Composable
private fun PairScreen() {
    val found by Tv.found.collectAsState()
    var chosen by remember { mutableStateOf<FoundTv?>(null) }
    var address by rememberSaveable { mutableStateOf("") }
    var manual by rememberSaveable { mutableStateOf(false) }
    var code by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    androidx.compose.runtime.DisposableEffect(Unit) { Tv.discover(true); onDispose { Tv.discover(false) } }
    LaunchedEffect(code, chosen) {
        val t = chosen
        if (code.length == 6 && t != null) { busy = true; error = Tv.pair(t, code).orEmpty(); busy = false; if (error.isNotEmpty()) code = "" }
    }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    BackHandler(chosen != null) { chosen = null; code = ""; error = "" }
    Column(Modifier.fillMaxSize().padding(24.dp).imePadding(), verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
        val t = chosen
        if (t == null) {
            Text("Find your TV", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(8.dp))
            Text("Turn the TV on, open TV Link on it, and connect this phone to the same Wi-Fi.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
            for (f in found) Button({ chosen = f; error = "" }, Modifier.fillMaxWidth().padding(bottom = 8.dp).height(56.dp)) { Text("${f.name}  ·  ${f.host}") }
            if (found.isEmpty()) Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(12.dp)); Text("Searching…") }
            Spacer(Modifier.height(16.dp))
            if (!manual) TextButton({ manual = true }) { Text("Enter the address instead") }
            else {
                OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), label = { Text("Address shown on the TV") }, placeholder = { Text("192.168.0.20:8770") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                Button({ busy = true; error = ""; scope.launch { val f = Tv.at(address); busy = false; if (f != null) chosen = f else error = "No TV Link at that address" } }, Modifier.padding(top = 8.dp), enabled = address.isNotBlank() && !busy) { Text("Connect") }
            }
        } else {
            Text("Enter the code", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(8.dp))
            Text("${t.name} shows a 6-digit code in TV Link.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            OutlinedTextField(code, { v -> code = v.filter { it.isDigit() }.take(6) }, Modifier.fillMaxWidth().focusRequester(focus), readOnly = busy, singleLine = true, label = { Text("Code") },
                textStyle = MaterialTheme.typography.headlineMedium.copy(letterSpacing = androidx.compose.ui.unit.TextUnit(8f, androidx.compose.ui.unit.TextUnitType.Sp)), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
            TextButton({ chosen = null; code = ""; error = "" }, Modifier.padding(top = 8.dp)) { Text("Choose another TV") }
        }
        if (error.isNotEmpty()) Text(error, Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.error)
    }
}

/** A message over the bottom of the page. A tap on it, its cross or a swipe to either side takes it away at once. */
@Composable
private fun Message(d: androidx.compose.material3.SnackbarData) = androidx.compose.runtime.key(d) {
    val swipe = androidx.compose.material3.rememberSwipeToDismissBoxState()
    LaunchedEffect(swipe.currentValue) { if (swipe.currentValue != androidx.compose.material3.SwipeToDismissBoxValue.Settled) d.dismiss() }
    androidx.compose.material3.SwipeToDismissBox(swipe, backgroundContent = {}) {
        androidx.compose.material3.Snackbar(d, Modifier.clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null) { d.dismiss() })
    }
}

/** While this phone shows on the TV: on every tab, with a way to stop. */
@Composable
private fun CastBar(cast: CastState) {
    val c = LocalContext.current
    Surface(color = MaterialTheme.colorScheme.primaryContainer) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.ScreenShare, null)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(if (cast.on) "This phone is showing on the TV" else "Starting…", maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (cast.on) Text(if (cast.sound) "With sound" else "Without sound", style = MaterialTheme.typography.bodySmall)
            }
            TextButton({ CastService.stop(c) }) { Text("Stop") }
        }
    }
}
