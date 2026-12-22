package com.tvlink.phone

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AddLink
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.util.Locale

private enum class Page { MAIN, SEARCH, STYLE }

/** Everything about subtitles for the video playing now. */
@Composable
fun SubtitlesScreen(p: Player, close: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(Page.MAIN) }
    BackHandler { if (page == Page.MAIN) close() else page = Page.MAIN }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.safeDrawingPadding().imePadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ if (page == Page.MAIN) close() else page = Page.MAIN }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Text(when (page) { Page.MAIN -> "Subtitles"; Page.SEARCH -> "Search online"; Page.STYLE -> "Subtitle style" }, style = MaterialTheme.typography.titleLarge)
            }
            when (page) {
                Page.MAIN -> MainPage(p) { page = it }
                Page.SEARCH -> SearchPage(p) { page = Page.MAIN }
                Page.STYLE -> StylePage { page = Page.MAIN }
            }
        }
    }
}

@Composable
private fun Section(t: String) = Text(t, Modifier.padding(start = 16.dp, top = 20.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

@Composable
private fun MainPage(p: Player, go: (Page) -> Unit) {
    val c = LocalContext.current
    var askLink by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val name = FileServer.fullName(c, uri); val kind = name.substringAfterLast('.', "").lowercase()
        if (kind !in SUB_KINDS) Tv.messages.tryEmit("Choose a subtitle file: .srt, .ass, .ssa, .vtt or .sub")
        else if (Tv.addSub(name, kind, path = FileServer.shareSub(uri, kind))) Tv.messages.tryEmit("Adding $name…")
    }
    val folders by SubFolders.folders.collectAsState()
    val allow = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree: Uri? -> if (tree != null) SubFolders.add(c, tree) }
    var allFiles by remember { mutableStateOf(SubFolders.allFiles()) }
    val allowAll = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { allFiles = SubFolders.allFiles() }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Section("Showing")
        val tracks = p.subs.ifEmpty { listOf(Track(-1, "Off")) }
        for (t in tracks) Row(Modifier.fillMaxWidth().clickable { Tv.play("sub", t.id.toLong()) }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(t.id == p.subNow || (t.id == -1 && p.subNow < 0), { Tv.play("sub", t.id.toLong()) })
            Text(if (t.id == -1) "Off" else t.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (p.subs.size <= 1) Text("This video has no subtitles of its own. Add some below.", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        Section("Add subtitles")
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AddButton(Icons.Rounded.Search, "Search online", Modifier.weight(1f)) { go(Page.SEARCH) }
            AddButton(Icons.Rounded.FolderOpen, "From this phone", Modifier.weight(1f)) { pick.launch(arrayOf("*/*")) }
            AddButton(Icons.Rounded.AddLink, "From a link", Modifier.weight(1f)) { askLink = true }
        }

        Section("Timing")
        Text(when {
            p.delay == 0L -> "On time"
            p.delay > 0 -> "%.1f s later".format(Locale.US, p.delay / 1000f)
            else -> "%.1f s earlier".format(Locale.US, -p.delay / 1000f)
        }, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyLarge)
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((label, d) in listOf("−1 s" to -1000L, "−0.1" to -100L, "+0.1" to 100L, "+1 s" to 1000L))
                OutlinedButton({ Tv.play("subdelay", p.delay + d) }, Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) { Text(label) }
        }
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Words come before the voice? Press +. After it? Press −.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton({ Tv.play("subdelay", 0) }, enabled = p.delay != 0L) { Text("Reset") }
        }

        Section("Look")
        ListItem({ Text("Size, colour, font and position") }, Modifier.clickable { go(Page.STYLE) }, leadingContent = { Icon(Icons.Rounded.Palette, null) })

        Section("Subtitle files next to your videos")
        Text("A subtitle file next to a video is added by itself when the video is sent to the TV: Film.srt or Film.en.srt next to Film.mp4, a name that starts the same, or any subtitle file in a folder with only that one video.",
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            if (allFiles) ListItem({ Text("✓  Works in every folder") }, supportingContent = { Text("TV Link may read files on this phone. It only looks for subtitle files next to videos.") })
            else {
                Text("Android lets the app see subtitle files only with one of these:", Modifier.padding(16.dp, 8.dp, 16.dp, 0.dp), style = MaterialTheme.typography.bodySmall)
                TextButton({
                    val pkg = Uri.parse("package:" + c.packageName)
                    runCatching { allowAll.launch(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg)) }
                        .onFailure { allowAll.launch(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                }, Modifier.padding(horizontal = 8.dp)) { Icon(Icons.Rounded.Folder, null); Spacer(Modifier.width(8.dp)); Text("Every folder: allow all files (one switch)") }
            }
        }
        if (!allFiles) {
            for (f in folders) ListItem({ Text(SubFolders.label(f)) }, trailingContent = { IconButton({ SubFolders.remove(c, f) }) { Icon(Icons.Rounded.Close, "Remove") } })
            TextButton({ allow.launch(null) }, Modifier.padding(horizontal = 8.dp)) { Icon(Icons.Rounded.CreateNewFolder, null); Spacer(Modifier.width(8.dp)); Text("Or allow one folder at a time") }
        }
    }
    if (askLink) LinkDialog { askLink = false }
}

@Composable
private fun AddButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, m: Modifier, f: () -> Unit) {
    FilledTonalButton(f, m.heightIn(min = 72.dp), shape = RoundedCornerShape(16.dp), contentPadding = PaddingValues(6.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) { Icon(icon, null); Text(label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center) }
    }
}

@Composable
private fun LinkDialog(close: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val ok = Regex("https?://\\S+", RegexOption.IGNORE_CASE).matches(text.trim())
    AlertDialog(close, title = { Text("Subtitles from a link") }, text = {
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text("https://…/film.srt") }, maxLines = 4,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), supportingText = { Text("A direct address of an .srt, .ass or .vtt file") }, isError = text.isNotBlank() && !ok)
    }, confirmButton = {
        TextButton({ val u = text.trim(); if (Tv.addSub(Uri.parse(u).lastPathSegment ?: "Subtitles from a link", "", url = u)) Tv.messages.tryEmit("Adding the subtitles…"); close() }, enabled = ok) { Text("Add") }
    }, dismissButton = { TextButton(close) { Text("Cancel") } })
}

// ---- searching online ----

/** The video playing now, as a file on this phone or a web address, to fingerprint it. */
private fun source(): Pair<Uri?, String?> {
    val q = Tv.queue.value; val cur = q.current ?: return null to null
    if (cur.dev.isEmpty()) return null to cur.key
    if (cur.dev != Tv.me) return null to null
    return FileServer.uriOf(cur.key.removePrefix(cur.dev)) to null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchPage(p: Player, done: () -> Unit) {
    val c = LocalContext.current
    val ready by OpenSubs.ready.collectAsState()
    var account by remember { mutableStateOf(false) }
    if (!ready || account) { AccountPage { account = false }; return }

    val first = remember(p.id) { guess(p.title) }
    var query by rememberSaveable(p.id) { mutableStateOf(first.query) }
    var season by rememberSaveable(p.id) { mutableStateOf(first.season?.toString().orEmpty()) }
    var episode by rememberSaveable(p.id) { mutableStateOf(first.episode?.toString().orEmpty()) }
    val langs by OpenSubs.langs.collectAsState()
    var moreLangs by remember { mutableStateOf(false) }
    var results by remember(p.id) { mutableStateOf<List<Found>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var getting by remember { mutableStateOf(-1L) }
    val scope = rememberCoroutineScope()
    var hash by remember(p.id) { mutableStateOf<String?>(null) }

    fun run() {
        busy = true; error = ""
        scope.launch {
            try {
                if (hash == null) hash = source().let { (u, url) -> OpenSubs.hashOf(c, u, url) }.orEmpty()
                results = OpenSubs.search(Guess(query.trim(), season.toIntOrNull(), episode.toIntOrNull(), first.year.takeIf { query.trim() == first.query }), hash?.ifEmpty { null }, langs)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) { error = (e as? Problem)?.message ?: "Search did not work: ${e.javaClass.simpleName} ${e.message.orEmpty()}".trim(); android.util.Log.w("TVLink", "subtitle search", e) }
            busy = false
        }
    }
    LaunchedEffect(p.id) { if (results == null) run() }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Film or series name") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { run() }))
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(season, { v -> season = v.filter(Char::isDigit).take(2) }, Modifier.weight(1f), label = { Text("Season") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(episode, { v -> episode = v.filter(Char::isDigit).take(3) }, Modifier.weight(1f), label = { Text("Episode") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Button({ run() }, enabled = !busy && query.isNotBlank()) { Text("Search") }
                }
                FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val shown = if (moreLangs) LANGS else LANGS.filter { it.first in langs || it.first in setOf("en", "bn", "hi") }
                    for ((code, name) in shown) FilterChip(code in langs, { OpenSubs.setLangs(if (code in langs) langs - code else langs + code) }, { Text(name) })
                    if (!moreLangs) AssistChip({ moreLangs = true }, { Text("More…") })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (OpenSubs.user().isEmpty()) "Not signed in: few downloads a day" else "Signed in as ${OpenSubs.user()}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    IconButton({ account = true }) { Icon(Icons.Rounded.Settings, "OpenSubtitles account") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                if (error.isNotEmpty()) Text(error, Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.error)
                if (results?.isEmpty() == true && !busy && error.isEmpty()) Text("Nothing found. Try a shorter name, or more languages.", Modifier.padding(vertical = 12.dp))
            }
        }
        items(results.orEmpty().distinctBy { it.fileId }, key = { it.fileId }) { f ->
            ListItem(
                headlineContent = { Text(f.title.ifEmpty { f.name }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                overlineContent = { Text(listOfNotNull(langName(f.lang), "${f.downloads} downloads", "hearing impaired".takeIf { f.hearing }, "machine translated".takeIf { f.machine }).joinToString(" · ")) },
                supportingContent = {
                    Column {
                        if (f.title.isNotEmpty() && f.name != f.title) Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (f.exact) Text("Made for this exact file", color = MaterialTheme.colorScheme.primary)
                    }
                },
                trailingContent = { if (getting == f.fileId) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) },
                modifier = Modifier.clickable(enabled = getting < 0) {
                    getting = f.fileId
                    scope.launch {
                        try {
                            val (link, left) = OpenSubs.link(f.fileId)
                            if (Tv.addSub("${langName(f.lang)} · ${f.name}".take(110), "", url = link)) { Tv.messages.tryEmit("Adding the subtitles…" + if (left.isNotEmpty()) " $left." else ""); done() }
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e
                        } catch (e: Exception) { error = (e as? Problem)?.message ?: "Could not get it: ${e.javaClass.simpleName} ${e.message.orEmpty()}".trim() }
                        getting = -1
                    }
                })
        }
    }
}

@Composable
private fun AccountPage(done: () -> Unit) {
    var key by rememberSaveable { mutableStateOf(OpenSubs.key()) }
    var user by rememberSaveable { mutableStateOf(OpenSubs.user()) }
    var pass by rememberSaveable { mutableStateOf("") }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Online search uses OpenSubtitles.com. It is free, but it needs your own account:", style = MaterialTheme.typography.bodyLarge)
        Text("1. Create a free account on opensubtitles.com.\n2. On the site, open your profile, then API consumers, and create one. Any name works, for example TV Link.\n3. Copy its API key here.\n\nWith your user name and password as well, downloads count on your account and you get more of them each day.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(key, { key = it.trim() }, Modifier.fillMaxWidth(), label = { Text("API key") }, singleLine = true)
        OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), label = { Text("User name (optional)") }, singleLine = true)
        OutlinedTextField(pass, { pass = it }, Modifier.fillMaxWidth(), label = { Text(if (OpenSubs.user().isNotEmpty()) "Password (empty keeps the saved one)" else "Password (optional)") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        Text("The API key is also kept on your TV, so your other paired phones can search too. The user name and password stay on this phone.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button({ OpenSubs.save(key, user, pass.ifEmpty { if (user == OpenSubs.user()) OpenSubs.pass() else "" }); Tv.background { OpenSubs.give() }; done() }, enabled = key.length >= 10) { Text("Save") }
    }
}

// ---- how subtitles look ----

private val COLOURS = listOf(0xFFFFFF to "White", 0xFFE14D to "Yellow", 0x7FE3F0 to "Cyan", 0x9BE38A to "Green", 0xFFB3D1 to "Pink")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StylePage(done: () -> Unit) {
    val info by Tv.info.collectAsState()
    val now = info.style
    if (now == null) { Text("Update the TV app to change how subtitles look.", Modifier.padding(16.dp)); return }
    var s by remember(now) { mutableStateOf(now) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // A rough picture of the TV, with the subtitle where it will be.
        Box(Modifier.fillMaxWidth().aspectRatio(16 / 9f).background(Color(0xFF34404A), RoundedCornerShape(8.dp)), contentAlignment = Alignment.BottomCenter) {
            val colour = Color(0xFF000000 or s.color.toLong())
            Text("Where are you going tonight?", Modifier.padding(bottom = (6 + s.margin / 6).dp).let { if (s.box) it.background(Color(0xAA000000)).padding(horizontal = 4.dp) else it },
                style = TextStyle(color = colour, fontSize = (11 * s.size / 100f).sp, fontWeight = if (s.bold) FontWeight.Bold else FontWeight.Normal,
                    fontFamily = when { s.font.contains("Serif") -> FontFamily.Serif; s.font.contains("Mono") -> FontFamily.Monospace; s.font == "Coming Soon" || s.font == "Dancing Script" -> FontFamily.Cursive; else -> FontFamily.SansSerif },
                    shadow = if (s.outline > 0) Shadow(Color.Black, blurRadius = s.outline * 1.5f) else null))
        }
        Text("Size: ${s.size}%", style = MaterialTheme.typography.titleSmall)
        Slider(s.size.toFloat(), { s = s.copy(size = (it / 10).toInt() * 10) }, valueRange = 50f..250f)
        Text("Colour", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for ((rgb, name) in COLOURS) Box(Modifier.size(40.dp).background(Color(0xFF000000 or rgb.toLong()), CircleShape)
                .border(if (s.color == rgb) 3.dp else 1.dp, if (s.color == rgb) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
                .clickable { s = s.copy(color = rgb) }) { }
        }
        Text("Font", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(s.font.isEmpty(), { s = s.copy(font = "") }, { Text("TV default") })
            for (f in info.fonts) FilterChip(s.font == f, { s = s.copy(font = f) }, { Text(f) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) { Text("Bold", Modifier.weight(1f)); Switch(s.bold, { s = s.copy(bold = it) }) }
        Text("Outline", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((v, n) in listOf(0 to "None", 2 to "Thin", 4 to "Normal", 6 to "Thick")) FilterChip(s.outline == v, { s = s.copy(outline = v) }, { Text(n) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) { Text("Dark box behind the words", Modifier.weight(1f)); Switch(s.box, { s = s.copy(box = it) }) }
        Text("Higher on the screen: ${s.margin}", style = MaterialTheme.typography.titleSmall)
        Slider(s.margin.toFloat(), { s = s.copy(margin = (it / 10).toInt() * 10) }, valueRange = 0f..300f)
        Text("Added subtitles change at once. Subtitles inside the video file need the video to restart at the same place, which takes a second.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ Tv.subStyle(s); done() }, enabled = s != now) { Text("Apply on the TV") }
            TextButton({ s = SubStyle() }) { Text("Default") }
        }
    }
}
