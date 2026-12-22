package com.tvlink.tv

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.view.KeyEvent
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoWSD
import fi.iki.elonen.NanoWSD.WebSocket
import fi.iki.elonen.NanoWSD.WebSocketFrame
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The only way in from the network. Everything except pairing and the static page needs a paired device's token. */
class ControlServer(private val c: Context) : NanoWSD(PORT) {
    companion object {
        private val sockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
        /** Phones' second connections, only for sending files this TV cannot fetch from them. */
        private val files: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
        private val out = Executors.newSingleThreadExecutor()
        /**
         * Every few seconds the TV checks each connection itself. Browsers answer by themselves, even in a background
         * tab, where Chrome runs the page's own timers only once a minute and the connection would time out.
         */
        private val beats = Executors.newSingleThreadScheduledExecutor().apply {
            scheduleWithFixedDelay({ if (sockets.isNotEmpty() || files.isNotEmpty()) out.execute { sockets.forEach { it.beat() }; files.forEach { it.beat() } } }, 5, 5, TimeUnit.SECONDS)
        }
        val connected get() = sockets.map { it.name }.distinct().sorted()

        fun dropAll() = sockets.forEach { runCatching { it.close(WebSocketFrame.CloseCode.PolicyViolation, "forgotten", false) } }

        private var volumeWatched = false
        /** Volume changes from anywhere (the TV's own remote too) go to the phones and computers at once. */
        private fun watchVolume(c: Context) {
            if (volumeWatched) return
            volumeWatched = true
            val f = android.content.IntentFilter().apply { addAction("android.media.VOLUME_CHANGED_ACTION"); addAction("android.media.STREAM_MUTE_CHANGED_ACTION") }
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            val send = Runnable { onVolume?.invoke() }
            c.applicationContext.registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(x: Context, i: android.content.Intent) { main.removeCallbacks(send); main.postDelayed(send, 150) }
            }, f)
        }
        @Volatile private var onVolume: (() -> Unit)? = null
        /** Tells the phones and computers at once when something in the state changed outside a command. */
        fun stateChanged() { onVolume?.invoke() }

        fun broadcast(o: JSONObject) {
            if (sockets.isEmpty()) return
            val s = o.toString()
            out.execute { sockets.forEach { it.push(s) } }
        }
    }

    init {
        watchVolume(c)
        onVolume = { broadcast(state()) }
        Queue.onChange = { broadcast(queue()); Playback.queueChanged() }
        Playback.onChange = { broadcast(state()) }
        Show.onChange = { broadcast(state()) }
        Cast.onChange = { broadcast(state()) }
    }

    override fun openWebSocket(h: NanoHTTPD.IHTTPSession): WebSocket = Socket(h)

    override fun serveHttp(s: NanoHTTPD.IHTTPSession): NanoHTTPD.Response = try { route(s) } catch (e: Exception) {
        Log.add("request ${s.uri} failed: $e")
        json(NanoHTTPD.Response.Status.INTERNAL_ERROR, JSONObject().put("error", e.message ?: "failed"))
    }

    private fun route(s: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        if (s.uri == "/" && s.method == NanoHTTPD.Method.GET)
            return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "text/html; charset=utf-8", Content.text(c, "index.html") ?: "")
        if (s.uri.startsWith("/b/")) return relay(s)
        if (s.uri.startsWith("/r/")) return phoneRelay(s)
        if (s.uri == "/api/hello") return json(JSONObject().put("app", "tvlink").put("id", Devices.tvId).put("name", Build.MODEL).put("version", BuildConfig.VERSION_NAME))
        if (s.uri == "/api/pair" && s.method == NanoHTTPD.Method.POST) {
            val b = body(s)
            val t = Devices.pair(b.optString("code"), b.optString("id"), b.optString("name"))
                ?: return json(NanoHTTPD.Response.Status.FORBIDDEN, JSONObject().put("error", "Wrong code. Check the TV and try again."))
            return json(JSONObject().put("token", t).put("id", Devices.tvId).put("name", Build.MODEL))
        }
        if (Devices.find(s.headers["x-token"]) == null) return json(NanoHTTPD.Response.Status.UNAUTHORIZED, JSONObject().put("error", "not paired"))
        if (s.uri == "/api/content") { // soft updates: what is in use, and ?check=1 looks now
            val r = if (s.parameters["check"] != null) Content.check(c) else ""
            return json(JSONObject().put("version", Content.version(c)).put("bundled", Content.BUNDLED).put("checked", Content.checked).put("error", Content.lastError).put("result", r))
        }
        if (s.method == NanoHTTPD.Method.POST) return when (s.uri) {
            "/api/update" -> json(JSONObject().put("result", Updater.install(c, s.inputStream, length(s))))
            "/api/lib" -> {
                val b = body(s, 4_000_000) // a channel list from the phone can be large
                val e = if (b.optString("op") == "tmdb") Tmdb.setKey(b.optString("key")) else Lib.change(b)
                json(Lib.home().put("tmdb", Tmdb.on).put("error", e))
            }
            "/api/subkey" -> json(JSONObject().put("error", Subtitles.setKey(body(s).optString("key"))))
            else -> json(NanoHTTPD.Response.Status.NOT_FOUND, JSONObject().put("error", "not found"))
        }
        return when (s.uri) {
            "/api/subkey" -> json(JSONObject().put("key", Subtitles.key()))
            "/api/screen" -> {
                val jpg = ScreenView.jpeg(c)
                if (jpg == null) json(NanoHTTPD.Response.Status.NO_CONTENT, JSONObject())
                else NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "image/jpeg", jpg.inputStream(), jpg.size.toLong()).apply { addHeader("Cache-Control", "no-store") }
            }
            "/api/apps" -> json(JSONObject().put("apps", apps()))
            "/api/lib" -> json(Lib.home().put("tmdb", Tmdb.on))
            "/api/meta" -> json(Tmdb.meta(s.parameters["u"]?.firstOrNull() ?: ""))
            "/api/ls" -> json(Lib.list(s.parameters["u"]?.firstOrNull() ?: "", s.parameters["r"] != null))
            "/api/ch" -> json(Lib.channels(s.parameters["l"]?.firstOrNull() ?: "", s.parameters["r"] != null))
            "/api/log" -> json(JSONObject().put("log", JSONArray(Log.tail())))
            "/api/pkgs" -> json(JSONObject().put("pkgs", JSONArray(c.packageManager.getInstalledPackages(0).map { it.packageName }.sorted())))
            "/api/pkg" -> json(Diag.pkg(c, s.parameters["p"]?.firstOrNull() ?: ""))
            "/api/apk" -> Diag.apk(c, s.parameters["p"]?.firstOrNull() ?: "")
            "/api/engine" -> json(JSONObject().put("settings", PlayerTest.read(c).json())
                .put("files", JSONArray(c.dataDir.walkTopDown().maxDepth(6).filter { it.isFile }.take(300).map { "${it.path.removePrefix(c.dataDir.path)} ${it.length()} ${it.lastModified()}" }.toList()))
                .put("log", java.io.File(c.filesDir, "engine.log").takeIf { it.exists() }?.readText()?.takeLast(400_000) ?: ""))
            else -> json(NanoHTTPD.Response.Status.NOT_FOUND, JSONObject().put("error", "not found"))
        }
    }

    /** A file kept by a browser, for this TV's own player only. See [Relay]. */
    private fun relay(s: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        val k = s.parameters["k"]?.firstOrNull().orEmpty()
        if (!loopback(s.remoteIpAddress) || !java.security.MessageDigest.isEqual(k.toByteArray(), Relay.key.toByteArray()))
            return json(NanoHTTPD.Response.Status.FORBIDDEN, JSONObject().put("error", "not allowed"))
        val parts = s.uri.removePrefix("/b/").split('/')
        if (parts.size != 2 || !Relay.FILE.matches(parts[1])) return json(NanoHTTPD.Response.Status.NOT_FOUND, JSONObject())
        val (dev, file) = parts
        if (!Relay.online(dev)) return json(NanoHTTPD.Response.Status.SERVICE_UNAVAILABLE, JSONObject().put("error", "the computer is not connected"))
        val size = Relay.size(file)
        var from = 0L; var to = size - 1; var part = false
        Regex("bytes=(\\d*)-(\\d*)").find(s.headers["range"].orEmpty())?.let { m ->
            val (a, b) = m.destructured; part = true
            if (a.isEmpty()) { from = maxOf(0, size - (b.toLongOrNull() ?: 0)) } else { from = a.toLong(); b.toLongOrNull()?.let { to = minOf(it, size - 1) } }
        }
        if (from >= size || from > to) return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.RANGE_NOT_SATISFIABLE, "text/plain", "").apply { addHeader("Content-Range", "bytes */$size") }
        val len = to - from + 1
        val first = Relay.first(dev, file, from, len)?.bytes
            ?: return json(if (Relay.online(dev)) NanoHTTPD.Response.Status.NOT_FOUND else NanoHTTPD.Response.Status.SERVICE_UNAVAILABLE, JSONObject())
        val r = NanoHTTPD.newFixedLengthResponse(if (part) NanoHTTPD.Response.Status.PARTIAL_CONTENT else NanoHTTPD.Response.Status.OK, "application/octet-stream",
            Relay.stream(dev, file, from, to, first), len)
        r.addHeader("Accept-Ranges", "bytes")
        if (part) r.addHeader("Content-Range", "bytes $from-$to/$size")
        return r
    }

    /** A file on a phone this TV cannot reach directly, sent by the phone over its own connection. See [Relay]. */
    private fun phoneRelay(s: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        val k = s.parameters["k"]?.firstOrNull().orEmpty()
        if (!loopback(s.remoteIpAddress) || !java.security.MessageDigest.isEqual(k.toByteArray(), Relay.key.toByteArray()))
            return json(NanoHTTPD.Response.Status.FORBIDDEN, JSONObject().put("error", "not allowed"))
        val rest = s.uri.removePrefix("/r/")
        val dev = rest.substringBefore('/'); val path = "/" + rest.substringAfter('/', "")
        if (!Relay.PHONE_PATH.matches(path)) return json(NanoHTTPD.Response.Status.NOT_FOUND, JSONObject())
        if (!Relay.online(dev)) return json(NanoHTTPD.Response.Status.SERVICE_UNAVAILABLE, JSONObject().put("error", "the phone is not connected"))
        val m = Regex("bytes=(\\d*)-(\\d*)").find(s.headers["range"].orEmpty())
        val a = m?.groupValues?.get(1).orEmpty(); val b = m?.groupValues?.get(2).orEmpty()
        // The size comes with the first piece; a range from the end needs it before that.
        val size0 = if (m != null && a.isEmpty()) Relay.first(dev, path, 0, 1, true)?.total ?: -1 else -1
        val from = when { m == null -> 0L; a.isEmpty() -> maxOf(0, size0 - (b.toLongOrNull() ?: 0)); else -> a.toLong() }
        val want = b.takeIf { a.isNotEmpty() }?.toLongOrNull()?.let { it - from + 1 } ?: Long.MAX_VALUE
        val t0 = System.currentTimeMillis()
        val first = Relay.first(dev, path, from, want, true)
        val who = Devices.name(dev)
        if (first == null) Log.add("$who did not send $path from byte $from: " +
            if (!Relay.online(dev)) "it went away" else if (System.currentTimeMillis() - t0 > 20_000) "no answer in 25 s" else "it could not read it")
        else if (from == 0L) Log.add("getting $path from $who through its connection: first ${first.bytes.size / 1024} KB in ${System.currentTimeMillis() - t0} ms")
        first ?: return json(if (Relay.online(dev)) NanoHTTPD.Response.Status.NOT_FOUND else NanoHTTPD.Response.Status.SERVICE_UNAVAILABLE, JSONObject())
        val size = first.total
        if (size <= 0 || from >= size) return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.RANGE_NOT_SATISFIABLE, "text/plain", "").apply { addHeader("Content-Range", "bytes */$size") }
        val to = minOf(size - 1, if (want == Long.MAX_VALUE) size - 1 else from + want - 1)
        val head = if (first.bytes.size > to - from + 1) first.bytes.copyOf((to - from + 1).toInt()) else first.bytes
        val r = NanoHTTPD.newFixedLengthResponse(if (m != null) NanoHTTPD.Response.Status.PARTIAL_CONTENT else NanoHTTPD.Response.Status.OK,
            "application/octet-stream", Relay.stream(dev, path, from, to, head, true), to - from + 1)
        r.addHeader("Accept-Ranges", "bytes")
        if (m != null) r.addHeader("Content-Range", "bytes $from-$to/$size")
        return r
    }

    private fun length(s: NanoHTTPD.IHTTPSession) = s.headers["content-length"]?.toLongOrNull() ?: 0L
    private fun body(s: NanoHTTPD.IHTTPSession, max: Int = 65_536): JSONObject {
        val n = length(s); require(n in 1..max) { "bad body size $n" }
        val b = ByteArray(n.toInt()); var off = 0; val i: InputStream = s.inputStream
        while (off < b.size) { val r = i.read(b, off, b.size - off); if (r < 0) throw IOException("body ended early"); off += r }
        return JSONObject(String(b))
    }
    private fun json(o: JSONObject) = json(NanoHTTPD.Response.Status.OK, o)
    private fun json(st: NanoHTTPD.Response.Status, o: JSONObject) = NanoHTTPD.newFixedLengthResponse(st, "application/json; charset=utf-8", o.toString())

    private val audio get() = c.getSystemService(AudioManager::class.java)

    private fun state() = JSONObject().put("t", "state").put("version", BuildConfig.VERSION_NAME)
        .put("keyboard", KeyboardService.instance != null).put("screen", ScreenView.allowed).put("touch", touchable)
        .put("volume", audio.getStreamVolume(AudioManager.STREAM_MUSIC)).put("volumeMax", audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
        .put("muted", audio.isStreamMute(AudioManager.STREAM_MUSIC))
        .put("player", Playback.snapshot).put("show", Show.snapshot).put("cast", Cast.snapshot)
        .put("subStyle", SubStyle.read(c).json()).put("fonts", SubStyle.fontsJson())
    private fun queue() = Queue.json().put("t", "queue")

    private fun apps() = JSONArray().apply {
        val pm = c.packageManager; val seen = hashSetOf(c.packageName)
        // TV apps first in the search (their TV screen wins), then one list in name order.
        listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)
            .flatMap { cat -> pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(cat), 0).map { it.activityInfo.packageName to it.loadLabel(pm).toString() } }
            .filter { seen.add(it.first) }.sortedBy { it.second.lowercase() }
            .forEach { (p, n) -> put(JSONObject().put("pkg", p).put("name", n)) }
    }

    /** Runs one command. Returns a short message for the person, or nothing when all is well. */
    private val touchable by lazy { Touch.present(c) }

    private fun command(o: JSONObject, d: Devices.Device, reply: (String) -> Unit): String {
        when (o.getString("t")) {
            "add" -> {
                val a = o.getJSONArray("items")
                val items = (0 until minOf(a.length(), 1000)).map { item(a.getJSONObject(it), d) }
                val at = o.optString("at")
                val n = Queue.add(items, at)
                for (k in 0 until minOf(n, items.size)) subsFor(items[k], a.getJSONObject(k), d)
                if (n < items.size) return "The queue is full, $n of ${items.size} were added"
                if (at == "now") Playback.load(c)
            }
            "jump" -> { if (!Queue.jump(o.getString("id"))) return "That video is no longer in the queue"; Playback.load(c, o.optLong("at", -1)) }
            "move" -> if (!Queue.move(o.getString("id"), o.optString("before"))) return "The queue has changed, try again"
            "remove" -> {
                val a = o.getJSONArray("ids")
                if (Queue.remove((0 until a.length()).map { a.getString(it) }.toSet()) && Playback.active) { if (Queue.current() != null) Playback.load(c) else Playback.command(c, "stop", 0) }
            }
            "clear" -> Queue.clear()
            "player" -> return Playback.command(c, o.getString("a"), o.optLong("v"))
            "volume" -> { audio.setStreamVolume(AudioManager.STREAM_MUSIC, o.getInt("v").coerceIn(0, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), AudioManager.FLAG_SHOW_UI); broadcast(state()) }
            "key" -> return key(o.getString("k"))
            "keyboard" -> Chosen.open(c)
            "touch" -> return Touch.touch(c, o.optString("a"), o.optDouble("x"), o.optDouble("y"))
            "text" -> return KeyboardService.instance?.type(o.getString("s").take(2000)) ?: NO_KEYBOARD
            "launch" -> {
                val p = o.getString("pkg")
                val i = c.packageManager.run { getLeanbackLaunchIntentForPackage(p) ?: getLaunchIntentForPackage(p) } ?: return "This app cannot be opened"
                c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            "web" -> {
                val url = o.optString("url")
                if (url.length > 8000 || Uri.parse(url).scheme?.lowercase() !in setOf("http", "https")) return "Only web addresses can be opened"
                Log.add("browser: opening ${url.take(120)}")
                WebActivity.open(c, url)
            }
            "webclose" -> WebActivity.close(c)
            "live" -> {
                // The channels of one list (and group) around the chosen one, so up and down go through them.
                val all = Lib.channels(o.optString("l"), false).optJSONArray("channels") ?: return "That list is not on the TV"
                val g = o.optString("group")
                // Channels that did not work when last tried are skipped, unless one is chosen.
                val list = (0 until all.length()).map { all.getJSONObject(it) }.filter { (g.isEmpty() || it.optString("group") == g) && (!it.optBoolean("dead") || it.optString("url") == o.optString("url")) }
                    .map { Live.Ch(it.optString("name").ifEmpty { "Channel" }, it.getString("url"), it.optString("logo"), it.optString("group"), Lib.isWeb(it)) }
                val i = list.indexOfFirst { it.url == o.optString("url") }
                if (i < 0) return "That channel is no longer in the list"
                Playback.channel(c, list, i)
            }
            "screen" -> return ScreenView.ask(c)
            "subtext" -> {
                // Subtitles sent as text, from a browser, which cannot offer files to download.
                val id = o.optString("item").ifEmpty { Queue.current()?.id ?: return "Nothing is playing" }
                val f = Subtitles.save(bytes(o), Subtitles.kind(o.optString("ext"), ""))
                Playback.addSub(id, Sub(o.optString("name").take(120).ifEmpty { "Added subtitles" }, f.path), o.optBoolean("select", true))
                Subtitles.clean(Queue.subFiles() + f.path)
            }
            "subadd" -> {
                val id = o.optString("item").ifEmpty { Queue.current()?.id ?: return "Nothing is playing" }
                val name = o.optString("name").take(120).ifEmpty { "Added subtitles" }
                val src = source(o, d) ?: return "That subtitle address cannot be used"
                val kind = Subtitles.kind(o.optString("ext"), o.optString("url").ifEmpty { o.optString("path") })
                Subtitles.work.execute {
                    runCatching { Subtitles.fetch(src, kind) }
                        .onSuccess { Playback.addSub(id, Sub(name, it.path), o.optBoolean("select", true)); Subtitles.clean(Queue.subFiles() + it.path) }
                        .onFailure { Log.add("subtitle not added: $it"); reply(it.message ?: "The subtitle could not be added") }
                }
            }
            "substyle" -> { val st = SubStyle.from(o.getJSONObject("v")); SubStyle.write(c, st); broadcast(state()); Playback.restyle(st) }
            "show" -> {
                val ps = o.getJSONArray("photos"); val ss = o.optJSONArray("songs") ?: JSONArray()
                val photos = (0 until minOf(ps.length(), 5000)).map { ps.getString(it) }.filter { PHOTO.matches(it) }
                val songs = (0 until minOf(ss.length(), 3000)).map { ss.getJSONObject(it) }.filter { SONG.matches(it.optString("p")) }
                    .map { Show.Song(it.getString("p"), it.optString("title").take(200), it.optString("artist").take(200)) }
                if (photos.isEmpty() && songs.isEmpty()) return "Nothing to show or play"
                Devices.source(d.id) ?: return "The TV cannot reach this phone. Open TV Link on the phone."
                Show.start(c, d.id, photos, songs, o.optInt("secs", 6), o.optBoolean("shuffle"), o.optInt("first"), o.optInt("song"))
            }
            "showctl" -> return Show.control(o.getString("a"), o.optLong("v"))
            "log" -> { Log.add("from ${d.name}: " + o.optString("text").take(6000).replace("\n", " | ")); return "" }
            "playertest" -> { val t = PlayerTest.from(o.getJSONObject("v")); PlayerTest.write(c, t); Log.add("player settings: ${t.describe()}") }
            else -> return "This TV app is too old for that. Update it."
        }
        return ""
    }

    private fun bytes(o: JSONObject): ByteArray = android.util.Base64.decode(o.getString("b64"), android.util.Base64.DEFAULT)

    /** Where to download a subtitle from: a web address, or a file on the phone that sent it. */
    private fun source(o: JSONObject, d: Devices.Device): String? {
        val url = o.optString("url"); val path = o.optString("path")
        if (path.isNotEmpty()) {
            if (!path.startsWith("/s/") || path.length > 200) return null
            return Devices.fileUrl(d.id, path)
        }
        return url.takeIf { it.length < 8000 && Uri.parse(it).scheme?.lowercase() in setOf("http", "https") }
    }

    /** Subtitle files the phone found next to a video, or next to a video on the web. */
    private fun subsFor(i: Item, o: JSONObject, d: Devices.Device) {
        val given = o.optJSONArray("subs")
        if (given != null && given.length() > 0) {
            Subtitles.work.execute {
                for (k in 0 until minOf(given.length(), 8)) {
                    val g = given.getJSONObject(k)
                    val src = if (g.has("b64")) "" else source(g, d) ?: continue
                    runCatching { if (g.has("b64")) Subtitles.save(bytes(g), Subtitles.kind(g.optString("ext"), "")) else Subtitles.fetch(src, Subtitles.kind(g.optString("ext"), g.optString("path"))) }
                        .onSuccess { Playback.addSub(i.id, Sub(g.optString("name").take(120).ifEmpty { "Subtitles" }, it.path), k == 0 && i.pick.isEmpty()) }
                        .onFailure { Log.add("subtitle next to ${i.title.take(60)} not added: $it") }
                }
            }
        } else if (i.url.isNotEmpty()) {
            Subtitles.work.execute {
                for ((u, kind) in Subtitles.besides(i.url)) {
                    val f = runCatching { Subtitles.fetch(u, kind, quiet = true) }.getOrNull() ?: continue
                    Playback.addSub(i.id, Sub("Next to the video (.$kind)", f.path), i.pick.isEmpty())
                    Log.add("found subtitles next to ${i.title.take(60)}")
                    break
                }
            }
        }
    }

    private fun item(o: JSONObject, d: Devices.Device): Item {
        val url = o.optString("url"); val path = o.optString("path")
        val title = o.optString("title").take(300)
        val file = o.optString("file")
        if (file.isNotEmpty()) {
            require(Relay.FILE.matches(file)) { "bad file" }
            return Item(Queue.newId(), "${d.id}/b/$file", title.ifEmpty { "Video" }, o.optLong("ms"), "", d.id, "/b/$file", d.name)
        }
        if (path.isNotEmpty()) {
            require(path.startsWith("/v/") && path.length < 200) { "bad path" }
            return Item(Queue.newId(), "${d.id}$path", title, o.optLong("ms"), "", d.id, path, d.name)
        }
        require(url.length < 8000 && Uri.parse(url).scheme?.lowercase() in setOf("http", "https", "rtsp", "rtmp")) { "Only web addresses can be played" }
        return Item(Queue.newId(), url, title.ifEmpty { Uri.parse(url).lastPathSegment?.take(300) ?: url.take(100) }, o.optLong("ms"), url, "", "", d.name)
    }

    private fun key(k: String): String {
        val kb = KeyboardService.instance
        when (k) {
            "VOL_UP", "VOL_DOWN", "MUTE" -> {
                val dir = when (k) { "VOL_UP" -> AudioManager.ADJUST_RAISE; "VOL_DOWN" -> AudioManager.ADJUST_LOWER; else -> AudioManager.ADJUST_TOGGLE_MUTE }
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI); broadcast(state())
                return ""
            }
            "HOME" -> { c.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return "" }
        }
        kb ?: return NO_KEYBOARD
        return when (k) {
            "ENTER" -> kb.enter()
            "UP" -> kb.key(KeyEvent.KEYCODE_DPAD_UP)
            "DOWN" -> kb.key(KeyEvent.KEYCODE_DPAD_DOWN)
            "LEFT" -> kb.key(KeyEvent.KEYCODE_DPAD_LEFT)
            "RIGHT" -> kb.key(KeyEvent.KEYCODE_DPAD_RIGHT)
            "OK" -> kb.key(KeyEvent.KEYCODE_DPAD_CENTER)
            "BACK" -> kb.key(KeyEvent.KEYCODE_BACK)
            "DELETE" -> kb.key(KeyEvent.KEYCODE_DEL)
            "PLAY_PAUSE" -> kb.key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            else -> "Unknown key"
        }
    }

    private fun loopback(ip: String?) = ip == "127.0.0.1" || ip == "::1" || ip == "0:0:0:0:0:0:0:1"

    private val NO_KEYBOARD = "Arrows and typing need TV Link keyboard 2: on the TV open Settings, Common, Input Method"

    inner class Socket(h: NanoHTTPD.IHTTPSession) : WebSocket(h) {
        private val ip = h.remoteIpAddress
        private var dev: Devices.Device? = null
        private val since = System.currentTimeMillis()
        val name get() = dev?.name ?: ""

        @Synchronized fun beat() { try { ping(ByteArray(0)) } catch (e: Exception) { runCatching { close(WebSocketFrame.CloseCode.GoingAway, "ping failed", false) } } }
        @Synchronized fun push(s: String) { try { send(s) } catch (e: Exception) { runCatching { close(WebSocketFrame.CloseCode.GoingAway, "send failed", false) } } }

        override fun onOpen() {}
        private val relay: (String) -> Unit = { push(it) }
        /** A connection that only carries a phone's screen. See [Cast]. */
        private var cast = false
        override fun onMessage(f: WebSocketFrame) {
            try { message(f) } catch (e: Throwable) { Log.add("message from $name failed: $e ${e.stackTrace.take(4).joinToString(" < ")}") }
        }
        private fun message(f: WebSocketFrame) {
            if (f.opCode == WebSocketFrame.OpCode.Binary) { if (dev != null) { if (cast) Cast.data(f.binaryPayload) else Relay.got(f.binaryPayload) }; return }
            val o = runCatching { JSONObject(f.textPayload) }.getOrNull() ?: return
            val d = dev
            if (d == null) {
                val found = if (o.optString("t") == "auth") Devices.find(o.optString("token")) else null
                if (found == null) { close(WebSocketFrame.CloseCode.PolicyViolation, "not paired", false); return }
                dev = found
                if (o.optBoolean("cast")) { cast = true; return }
                // A phone's file connection: its files go here, so they never hold up the commands on its main one.
                if (o.optBoolean("data")) { if (o.optBoolean("small")) Devices.small.add(found.id) else Devices.small.remove(found.id); files.add(this); Relay.attach(found.id, relay); Log.add("${found.name} sends its files through its connection"); Playback.sourceBack(found.id); Show.sourceBack(found.id); return }
                val port = o.optInt("port"); val key = o.optString("key")
                val phone = port in 1..65535 && KEY.matches(key)
                if (phone) Devices.setSource(found.id, Devices.Source(ip, port, key))
                push(state().toString()); push(queue().toString())
                push(JSONObject().put("t", "positions").put("map", Positions.json()).toString())
                sockets.add(this); Log.add("connected ${found.name} ($ip)")
                if (o.optBoolean("files")) Relay.attach(found.id, relay)
                if (phone) Thread {
                    // Can this TV open a connection to the phone? Over some VPNs only the phone can open one.
                    val ok = runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress(ip, port), 2000) } }.isSuccess
                    if (Devices.direct.put(found.id, ok) != ok && !ok) Log.add("${found.name} cannot be reached at $ip:$port; its files come through its connection")
                    Playback.sourceBack(found.id); Show.sourceBack(found.id)
                }.start() else { Playback.sourceBack(found.id); Show.sourceBack(found.id) }
                return
            }
            if (cast) {
                when (o.optString("t")) {
                    "cast" -> Cast.start(c, this, d.name, o.optInt("w"), o.optInt("h"), o.optBoolean("sound"),
                        // Both are called on the main thread, where Android allows no network use.
                        { out.execute { runCatching { close(WebSocketFrame.CloseCode.NormalClosure, "stopped", false) } } },
                        { out.execute { push(JSONObject().put("t", "key").toString()) } })
                    "castfmt" -> Cast.format(o.optInt("w"), o.optInt("h"))
                }
                return
            }
            if (o.optString("t") == "ping") { push(JSONObject().put("t", "pong").put("id", o.optLong("id")).toString()); return }
            val r = runCatching { command(o, d) { m -> push(JSONObject().put("t", "res").put("msg", m).toString()) } }.getOrElse { Log.add("command ${o.optString("t")} failed: $it"); it.message ?: "That did not work" }
            if (r.isNotEmpty() || o.has("n")) push(JSONObject().put("t", "res").put("n", o.optLong("n")).put("msg", r).toString())
        }
        override fun onPong(f: WebSocketFrame) {}
        override fun onClose(code: WebSocketFrame.CloseCode?, reason: String?, remote: Boolean) {
            dev?.let { Relay.detach(it.id, relay) }
            if (cast) { Log.add("screen connection closed: $code $reason remote=$remote"); Cast.ended(this) }
            files.remove(this)
            if (sockets.remove(this)) Log.add("disconnected $name after ${(System.currentTimeMillis() - since) / 1000}s")
        }
        override fun onException(e: IOException) { dev?.let { Relay.detach(it.id, relay) }; if (files.remove(this)) Log.add("file connection of $name broke: ${e.message}"); if (cast) { Log.add("screen connection broke: $e"); Cast.ended(this) }; if (sockets.remove(this)) Log.add("connection to $name broke: ${e.message}") }
    }
    private val KEY = Regex("[0-9a-f]{16,128}")
    // A phone's own photo or song, or one shared to the phone from another app (s and 16 hex digits).
    private val PHOTO = Regex("/p/([0-9]{1,19}|s[0-9a-f]{16})")
    private val SONG = Regex("/a/([0-9]{1,19}|s[0-9a-f]{16})")
}
