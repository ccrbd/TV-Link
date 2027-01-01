package com.tvlink.phone

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

data class FoundTv(val id: String, val name: String, val host: String, val port: Int)
data class Track(val id: Int, val name: String)
data class Player(
    val state: String = "idle", val id: String = "", val title: String = "", val time: Long = 0, val length: Long = 0, val msg: String = "", val rate: Int = 100,
    val audio: List<Track> = emptyList(), val audioNow: Int = -1, val subs: List<Track> = emptyList(), val subNow: Int = -1, val delay: Long = 0, val clip: Boolean = false,
) { val on get() = state != "idle" }
data class QItem(val id: String, val key: String, val title: String, val ms: Long, val dev: String, val from: String) {
    val live get() = key.startsWith("live:")
}
data class Queue(val items: List<QItem> = emptyList(), val cur: String = "") {
    val index get() = items.indexOfFirst { it.id == cur }
    val current get() = items.getOrNull(index)
}
class Place(val pos: Long, val len: Long, val at: Long) {
    val done get() = len > 0 && pos >= len - maxOf(15_000, len / 33)
    val part get() = if (len > 0) (pos.toFloat() / len).coerceIn(0f, 1f) else 0f
}
data class TvInfo(val version: String = "", val keyboard: Boolean = true, val screen: Boolean = false, val volume: Int = 0, val volumeMax: Int = 100, val muted: Boolean = false,
                  val touch: Boolean = false, val style: SubStyle? = null, val fonts: List<String> = emptyList(), val choose: Boolean = false, val clips: Boolean = false)
/** How subtitles look on the TV. Null on a TV app too old to change it. */
data class SubStyle(val size: Int = 100, val color: Int = 0xFFFFFF, val font: String = "", val bold: Boolean = false, val outline: Int = 4, val box: Boolean = false, val margin: Int = 0) {
    fun json(): JSONObject = JSONObject().put("size", size).put("color", color).put("font", font).put("bold", bold).put("outline", outline).put("box", box).put("margin", margin)
    companion object {
        fun of(o: JSONObject?) = o?.let { SubStyle(it.optInt("size", 100), it.optInt("color", 0xFFFFFF), it.optString("font"), it.optBoolean("bold"), it.optInt("outline", 4), it.optBoolean("box"), it.optInt("margin")) }
    }
}
/** The slideshow on the TV. */
data class ShowState(val on: Boolean = false, val index: Int = 0, val count: Int = 0, val paused: Boolean = false, val secs: Int = 6,
                     val song: String = "", val songs: Int = 0, val musicOn: Boolean = false,
                     val music: Boolean = false, val artist: String = "", val songId: Long = 0, val songIndex: Int = 0, val next: String = "",
                     val loading: Boolean = false, val lost: Boolean = false, val pos: Long = 0, val dur: Long = 0)
enum class Link { OFF, SEARCHING, ON }
/**
 * How this phone reaches the TV: through the Wi-Fi, or any way the phone routes it, for example through a VPN to
 * the home network when away.
 */
enum class Route { WIFI, ANY }

/** The connection to the TV. Finds it again by itself when the Wi-Fi drops or an address changes. */
object Tv {
    private lateinit var app: Context
    private lateinit var prefs: SharedPreferences
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val base = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).pingInterval(4, TimeUnit.SECONDS).build()
    @Volatile private var wifi: Network? = null
    private var ws: WebSocket? = null
    /** The second connection, only for the TV's requests for this phone's files. See [openData]. */
    private var data: WebSocket? = null
    private var loop: Job? = null
    private var server: FileServer? = null
    private val hurry = Channel<Unit>(Channel.CONFLATED)
    private var discovery: NsdManager.DiscoveryListener? = null

    val paired = MutableStateFlow(false)
    val name = MutableStateFlow("TV")
    /**
     * The TV's name for notifications. A model name with digits ("…arm64", "T03") can look like a one-time code to
     * Android, which then hides this whole app from screen sharing; "the TV" is safe.
     */
    fun noteName(): String = name.value.takeIf { n -> n.isNotBlank() && n.none { it.isDigit() } } ?: "the TV"
    val found = MutableStateFlow<List<FoundTv>>(emptyList())
    val link = MutableStateFlow(Link.OFF)
    val player = MutableStateFlow(Player())
    val queue = MutableStateFlow(Queue())
    val places = MutableStateFlow<Map<String, Place>>(emptyMap())
    val info = MutableStateFlow(TvInfo())
    val show = MutableStateFlow(ShowState())
    /** The address of the connection in use, for the other requests to the TV. */
    @Volatile private var now: Pair<String, Int>? = null
    @Volatile private var nowRoute = Route.WIFI
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Messages with a button, like Undo. [done] runs when the message goes away without the button pressed. */
    class Note(val text: String, val action: String? = null, val act: (() -> Unit)? = null, val done: (() -> Unit)? = null)
    val notes = MutableSharedFlow<Note>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** This phone's own id, and the password for its videos. */
    lateinit var me: String; private set
    private lateinit var key: String

    fun init(c: Context) {
        app = c.applicationContext
        prefs = app.getSharedPreferences("tv", Context.MODE_PRIVATE)
        fun own(k: String, n: Int) = prefs.getString(k, null) ?: ByteArray(n).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }.also { prefs.edit().putString(k, it).apply() }
        me = own("me", 12); key = own("key", 24)
        prefs.edit().remove("farIp").remove("farName").apply() // left by version 1.3
        paired.value = prefs.contains("token"); name.value = prefs.getString("name", "TV")!!
        // Without this, a Wi-Fi without internet would be skipped in favour of mobile data.
        val m = app.getSystemService(ConnectivityManager::class.java)
        val want = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        m.registerNetworkCallback(want, object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) { wifi = n; hurry.trySend(Unit) }
            override fun onLost(n: Network) { if (wifi == n) wifi = null }
        })
    }

    private fun http(viaWifi: Boolean): OkHttpClient { val w = wifi; return if (viaWifi && w != null) base.newBuilder().socketFactory(w.socketFactory).build() else base }
    private fun <T> anyWay(f: (OkHttpClient) -> T): T = try { f(http(true)) } catch (e: java.io.IOException) { if (wifi == null) throw e; f(http(false)) }

    // ---- finding TVs ----

    fun discover(on: Boolean) {
        val m = app.getSystemService(NsdManager::class.java)
        discovery?.let { runCatching { m.stopServiceDiscovery(it) } }; discovery = null
        if (!on) return
        val todo = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) { todo.close() }
            override fun onStartDiscoveryFailed(t: String, e: Int) { todo.close() }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceFound(i: NsdServiceInfo) { todo.trySend(i) }
            override fun onServiceLost(i: NsdServiceInfo) {}
        }
        discovery = l
        // Older phones can only look up one at a time.
        scope.launch { for (i in todo) for (n in 1..4) { if (resolve(m, i)) break; delay(400L * n) } }
        runCatching { m.discoverServices("_tvlink._tcp", NsdManager.PROTOCOL_DNS_SD, l) }
    }

    private suspend fun resolve(m: NsdManager, i: NsdServiceInfo): Boolean {
        val done = CompletableDeferred<NsdServiceInfo?>()
        @Suppress("DEPRECATION")
        runCatching { m.resolveService(i, object : NsdManager.ResolveListener {
            override fun onResolveFailed(s: NsdServiceInfo, e: Int) { done.complete(null) }
            override fun onServiceResolved(s: NsdServiceInfo) { done.complete(s) }
        }) }.onFailure { return false }
        val s = withTimeoutOrNull(5000) { done.await() } ?: return false
        @Suppress("DEPRECATION") val h = s.host?.hostAddress ?: return false
        fun a(k: String) = s.attributes[k]?.decodeToString()
        add(FoundTv(a("id") ?: return true, a("name") ?: "TV", h, s.port))
        return true
    }

    private fun add(t: FoundTv) {
        found.update { l -> l.filter { it.id != t.id } + t }
        if (t.id == prefs.getString("id", null) && link.value != Link.ON) { prefs.edit().putString("host", t.host).putInt("port", t.port).apply(); hurry.trySend(Unit) }
    }

    /** For when the TV cannot be found by itself: the address it shows. */
    suspend fun at(address: String): FoundTv? = withContext(Dispatchers.IO) {
        val a = address.trim().removePrefix("http://").trimEnd('/'); val host = a.substringBefore(':'); val port = a.substringAfter(':', "").toIntOrNull() ?: 8770
        runCatching {
            anyWay { it.newCall(Request.Builder().url("http://$host:$port/api/hello").build()).execute() }.use { r ->
                val o = JSONObject(r.body!!.string()); if (o.getString("app") != "tvlink") null else FoundTv(o.getString("id"), o.getString("name"), host, port)
            }
        }.getOrNull()
    }?.also { add(it) }

    /** Returns what went wrong, or null. */
    suspend fun pair(t: FoundTv, code: String): String? = withContext(Dispatchers.IO) {
        try {
            val phone = Build.MODEL.let { if (it.startsWith(Build.MANUFACTURER, true)) it else "${Build.MANUFACTURER.replaceFirstChar(Char::uppercase)} $it" }
            val b = JSONObject().put("code", code).put("id", me).put("name", phone).toString().toRequestBody()
            anyWay { it.newCall(Request.Builder().url("http://${t.host}:${t.port}/api/pair").post(b).build()).execute() }.use { r ->
                val o = JSONObject(r.body!!.string())
                if (!r.isSuccessful) return@withContext o.optString("error", "That did not work")
                prefs.edit().putString("token", o.getString("token")).putString("id", t.id).putString("name", t.name).putString("host", t.host).putInt("port", t.port).apply()
            }
            withContext(Dispatchers.Main) { paired.value = true; name.value = t.name; stop(); start() }
            null
        } catch (e: Exception) { "The TV did not answer. Is the phone on the same Wi-Fi?" }
    }

    fun forget() {
        stop(); prefs.edit().remove("token").remove("id").remove("host").apply()
        paired.value = false; queue.value = Queue(); places.value = emptyMap()
    }

    // ---- staying connected ----

    fun start() {
        if (!paired.value || loop?.isActive == true) return
        if (server?.isAlive != true) server = listOf(8771, 8772, 0).firstNotNullOfOrNull { p -> runCatching { FileServer(app, p, key).also { it.start(30_000, true) } }.getOrNull() }
        link.value = Link.SEARCHING
        loop = scope.launch {
            var wait = 300L; var n = 0
            while (true) {
                // Through the Wi-Fi first, then any way (a VPN when away from home).
                val routes = Route.entries
                val t = System.nanoTime()
                val closed = session(routes[n % routes.size])
                if (closed == 1008) { forgetToken(); return@launch }
                link.value = Link.SEARCHING
                if (System.nanoTime() - t > 20_000_000_000) { wait = 300; n = 0 } else n++
                if (discovery == null) discover(true)
                withTimeoutOrNull(wait) { hurry.receive() }
                wait = (wait * 2).coerceAtMost(4000)
            }
        }
    }

    private fun forgetToken() { prefs.edit().remove("token").apply(); paired.value = false; link.value = Link.OFF; player.value = Player(); messages.tryEmit("Pair with the TV again") }

    private fun address(): Pair<String, Int>? = prefs.getString("host", null)?.let { it to prefs.getInt("port", 8770) }

    /** Through a VPN the phone's own routing must be used: a socket tied to the Wi-Fi would go around it. */
    private fun client(r: Route) = http(r == Route.WIFI)

    /** One connection, until it ends. Returns the closing code. */
    private suspend fun session(route: Route): Int {
        val end = CompletableDeferred<Int>()
        val (host, port) = address() ?: return 0
        val req = Request.Builder().url("ws://$host:$port/").build()
        val s = client(route).newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(w: WebSocket, r: Response) {
                w.send(JSONObject().put("t", "auth").put("token", prefs.getString("token", "")).put("port", server?.listeningPort ?: 0).put("key", key).toString())
            }
            override fun onMessage(w: WebSocket, text: String) { val m = runCatching { JSONObject(text) }.getOrNull() ?: return; scope.launch { if (ws === w) { now = host to port; nowRoute = route; got(m) } } }
            override fun onClosing(w: WebSocket, code: Int, reason: String) { w.close(1000, null); end.complete(code) }
            override fun onClosed(w: WebSocket, code: Int, reason: String) { end.complete(code) }
            override fun onFailure(w: WebSocket, t: Throwable, r: Response?) { end.complete(0) }
        })
        ws = s
        try { return end.await() } finally { if (ws === s) ws = null; s.cancel(); data?.cancel(); data = null }
    }

    /** A second connection, only for screen sharing. Null when no TV is known. */
    fun castSocket(l: WebSocketListener): WebSocket? {
        val (host, port) = now ?: address() ?: return null
        val req = Request.Builder().url("ws://$host:$port/").build()
        val ws = client(nowRoute).newBuilder().pingInterval(3, TimeUnit.SECONDS).build().newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(w: WebSocket, r: Response) { w.send(JSONObject().put("t", "auth").put("token", prefs.getString("token", "")).put("cast", true).toString()); l.onOpen(w, r) }
            override fun onMessage(w: WebSocket, text: String) = l.onMessage(w, text)
            override fun onClosing(w: WebSocket, code: Int, reason: String) = l.onClosing(w, code, reason)
            override fun onClosed(w: WebSocket, code: Int, reason: String) = l.onClosed(w, code, reason)
            override fun onFailure(w: WebSocket, t: Throwable, r: Response?) = l.onFailure(w, t, r)
        })
        return ws
    }

    fun stop() { loop?.cancel(); loop = null; ws?.cancel(); ws = null; data?.cancel(); data = null; Shrink.stopAll(); link.value = Link.OFF; player.value = Player(); show.value = ShowState(); server?.stop(); server = null }

    private val local by lazy { OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build() }
    private val FILE_PATH = Regex("/[a-z]/[A-Za-z0-9._-]{1,100}")
    /** Pieces are read and sent two at a time, in the order asked, so the one needed first goes first. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val reads = Dispatchers.IO.limitedParallelism(2)
    private val shrinkReads = Dispatchers.IO.limitedParallelism(1)
    private val cancelled = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Int, Boolean>())
    private val told = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    /** Tells the TV's log about a file this phone could not send, once per file. */
    private fun tellTv(path: String, why: String) {
        if (told.add(path)) ws?.send(JSONObject().put("t", "log").put("text", "could not send $path: $why").toString())
    }

    /**
     * The TV could not open a connection to this phone (some VPNs only let the phone open them), so it asks for
     * bytes [o, o+n) of a file over this connection. Answer: request number (4 bytes), 0 = here they are (1 byte),
     * the file's size (8 bytes), the bytes; or a 1 in place of the 0 when it cannot be read.
     */
    /**
     * A second connection for files the TV cannot fetch from this phone itself (over some VPNs only the phone can
     * open connections). Pieces of a video can take seconds to go out over mobile data; on their own connection
     * they never hold up commands, and nothing takes the connection for a dead one while it is busy.
     */
    private fun openData() {
        if (data != null) return
        val (host, port) = now ?: return
        val req = Request.Builder().url("ws://$host:$port/").build()
        data = client(nowRoute).newBuilder().pingInterval(0, TimeUnit.SECONDS).build().newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(w: WebSocket, r: Response) {
                w.send(JSONObject().put("t", "auth").put("token", prefs.getString("token", "")).put("data", true).put("files", true).put("small", true).toString())
            }
            override fun onMessage(w: WebSocket, text: String) {
                val m = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (m.optString("t")) {
                    "read" -> serveRead(m, w)
                    "cancel" -> m.optJSONArray("r")?.let { a -> for (i in 0 until a.length()) cancelled.add(a.optInt(i)); if (cancelled.size > 500) cancelled.clear() }
                }
            }
            override fun onClosing(w: WebSocket, code: Int, reason: String) { w.close(1000, null); ended(w) }
            override fun onClosed(w: WebSocket, code: Int, reason: String) = ended(w)
            override fun onFailure(w: WebSocket, t: Throwable, r: Response?) = ended(w)
            private fun ended(w: WebSocket) { scope.launch { if (data === w) { data = null; delay(2000); if (link.value == Link.ON && ws != null) openData() } } }
        })
    }

    private fun serveRead(m: JSONObject, w: WebSocket) {
        val r = m.optInt("r"); val path = m.optString("f"); val o = m.optLong("o"); val n = m.optInt("n")
        val port = server?.listeningPort ?: 0
        // Smaller copies one read at a time, in the TV's order: a copy starts where the first read asks.
        scope.launch(if (path.startsWith("/z/")) shrinkReads else reads) {
            if (cancelled.remove(r)) return@launch
            val small = path.startsWith("/z/") && !Shrink.asIs(app, path.removePrefix("/z/"))
            val got: Pair<Long, ByteArray>? = if (small) runCatching { Shrink.read(app, path.removePrefix("/z/"), o, n) ?: error("could not make a smaller copy") }
                .onFailure { tellTv(path, it.toString().take(200)) }.getOrNull() else runCatching {
                val path = if (path.startsWith("/z/")) "/v/" + path.removePrefix("/z/") else path
                require(port > 0 && o >= 0 && n in 1..(1 shl 20) && FILE_PATH.matches(path))
                val req = Request.Builder().url("http://127.0.0.1:$port$path?k=$key" + if (path.startsWith("/p/")) "&s=1" else "").header("Range", "bytes=$o-${o + n - 1}").build()
                local.newCall(req).execute().use { res ->
                    val body = res.body ?: error("no body")
                    when (res.code) {
                        206 -> (res.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: error("no size")) to body.bytes()
                        416 -> (res.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: error("no size")) to ByteArray(0)
                        200 -> {
                            val total = body.contentLength().takeIf { it >= 0 } ?: error("no size")
                            val src = body.source(); src.skip(minOf(o, total))
                            total to src.readByteArray(minOf(n.toLong(), maxOf(0, total - o)))
                        }
                        else -> error("answered ${res.code}")
                    }
                }
            }.onFailure { tellTv(path, it.toString().take(200)) }.getOrNull()
            if (cancelled.remove(r)) return@launch
            val out = ByteArray(if (got == null) 5 else 13 + got.second.size)
            out[0] = (r ushr 24).toByte(); out[1] = (r ushr 16).toByte(); out[2] = (r ushr 8).toByte(); out[3] = r.toByte()
            if (got == null) out[4] = 1
            else { for (i in 0 until 8) out[5 + i] = (got.first ushr (56 - 8 * i)).toByte(); got.second.copyInto(out, 13) }
            w.send(out.toByteString())
        }
    }

    private fun got(m: JSONObject) {
        when (m.optString("t")) {
            "state" -> {
                if (link.value != Link.ON) {
                    link.value = Link.ON; discover(false); openData(); scope.launch { OpenSubs.share() }
                    // A crash since the last connection goes to the TV's log, where it can be read.
                    val f = java.io.File(app.filesDir, "crash.txt")
                    if (f.exists()) { val t = runCatching { f.readText() }.getOrDefault(""); f.delete(); if (t.isNotEmpty()) ws?.send(JSONObject().put("t", "log").put("text", t.take(6000)).toString()) }
                }
                info.value = TvInfo(m.optString("version"), m.optBoolean("keyboard"), m.optBoolean("screen"), m.optInt("volume"), m.optInt("volumeMax", 100), m.optBoolean("muted"), m.optBoolean("touch"),
                    SubStyle.of(m.optJSONObject("subStyle")), m.optJSONArray("fonts")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(), m.optBoolean("choose"), m.optBoolean("clips"))
                show.value = m.optJSONObject("show")?.let { o -> ShowState(o.optBoolean("on"), o.optInt("index"), o.optInt("count"), o.optBoolean("paused"), o.optInt("secs", 6),
                    o.optString("song"), o.optInt("songs"), o.optBoolean("musicOn"), o.optString("mode") == "music", o.optString("artist"),
                    o.optString("songPath").substringAfterLast('/').toLongOrNull() ?: 0, o.optInt("songIndex"), o.optString("next"),
                    o.optBoolean("loading"), o.optBoolean("lost"), o.optLong("pos"), o.optLong("dur")) } ?: ShowState()
                val p = m.getJSONObject("player")
                fun tracks(k: String) = p.optJSONObject(k)?.optJSONArray("all")?.objects()?.map { Track(it.getInt("id"), it.getString("name")) } ?: emptyList()
                player.value = Player(p.optString("state", "idle"), p.optString("id"), p.optString("title"), p.optLong("time"), p.optLong("length"), p.optString("msg"), p.optInt("rate", 100),
                    tracks("audio"), p.optJSONObject("audio")?.optInt("now", -1) ?: -1, tracks("subs"), p.optJSONObject("subs")?.optInt("now", -1) ?: -1, p.optLong("delay"), p.optBoolean("clip"))
            }
            "queue" -> queue.value = Queue(m.getJSONArray("items").objects().map { QItem(it.getString("id"), it.getString("key"), it.getString("title"), it.optLong("ms"), it.optString("dev"), it.optString("from")) }, m.optString("cur"))
            "positions" -> { val o = m.getJSONObject("map"); places.value = o.keys().asSequence().associateWith { place(o.getJSONArray(it)) } }
            "position" -> places.update { it + (m.getString("key") to place(m.getJSONArray("v"))) }
            "res" -> m.optString("msg").takeIf { it.isNotEmpty() }?.let { messages.tryEmit(it) }
        }
    }
    private fun place(a: JSONArray) = Place(a.getLong(0), a.getLong(1), a.getLong(2))
    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    // ---- telling the TV what to do ----

    private fun send(t: String, vararg v: Pair<String, Any>): Boolean {
        val o = JSONObject().put("t", t); v.forEach { o.put(it.first, it.second) }
        val ok = link.value == Link.ON && ws?.send(o.toString()) == true
        if (!ok) messages.tryEmit("Not connected to the TV")
        return ok
    }

    /** [at] is "now", "next" or "end". */
    fun add(v: List<Video>, at: String) {
        scope.launch {
            // Subtitle files next to the videos go with them, when the person allowed their folder.
            val items = withContext(Dispatchers.IO) {
                v.map { x ->
                    val subs = if (!SubFolders.any()) emptyList() else SubFolders.besides(app, x)
                    JSONObject().put("path", x.path).put("title", x.title).put("ms", x.ms).put("subs", JSONArray(subs.map { s ->
                        JSONObject().put("path", FileServer.shareSub(s.uri, s.kind)).put("name", "Next to the video: ${s.name}").put("ext", s.kind)
                    }))
                }
            }
            addItems(items, at)
        }
    }
    fun addLink(url: String, at: String) = addItems(listOf(JSONObject().put("url", url)), at)
    /** Videos from another app's share menu, with any subtitles that app gave. */
    fun addShared(v: List<SharedVideo>, at: String) = addItems(v.map { x ->
        JSONObject().put("title", x.title).apply { if (x.path.isNotEmpty()) put("path", x.path) else put("url", x.url) }.put("subs", JSONArray(x.subs))
    }, at)
    /** Photos (and songs) from another app's share menu as a slideshow; songs alone play as music. */
    fun showShared(photos: List<String>, songs: List<Triple<String, String, String>>) {
        val s = JSONArray(songs.take(3000).map { (p, t, a) -> JSONObject().put("p", p).put("title", t).put("artist", a) })
        if (photos.isEmpty()) send("show", "photos" to JSONArray(), "songs" to s, "song" to 0)
        else send("show", "photos" to JSONArray(photos.take(5000)), "songs" to s, "secs" to 6, "shuffle" to false, "first" to 0)
    }
    private fun addItems(l: List<JSONObject>, at: String) {
        if (l.isEmpty()) return
        if (send("add", "at" to at, "items" to JSONArray(l)) && at != "now") messages.tryEmit((if (l.size == 1) "Added" else "${l.size} videos added") + if (at == "next") " to play next" else " to the queue")
    }
    fun jump(id: String, at: Long = -1) { if (at >= 0) send("jump", "id" to id, "at" to at) else send("jump", "id" to id) }

    /** Plays at once and offers to go back: a tap on the wrong row (children!) is easy to undo. */
    fun playNow(v: List<Video>) {
        if (v.isEmpty()) return
        val before = if (player.value.on) queue.value.cur else ""; val at = player.value.time
        val had = queue.value.items.map { it.id }.toSet()
        add(v, "now")
        if (link.value != Link.ON) return
        notes.tryEmit(Note("Playing ${v.first().title}", "Undo", {
            val added = queue.value.items.filter { it.id !in had }.map { it.id }
            if (before.isNotEmpty()) jump(before, at) else play("stop")
            if (added.isNotEmpty()) remove(added)
        }))
    }

    /** Plays a video from the queue, with a way back to the one before. */
    fun jumpTo(i: QItem) {
        val before = if (player.value.on) queue.value.cur else ""; val at = player.value.time
        if (before == i.id) return
        jump(i.id)
        if (before.isNotEmpty() && link.value == Link.ON) notes.tryEmit(Note("Playing ${i.title}", "Undo", { jump(before, at) }))
    }
    fun move(id: String, before: String) { send("move", "id" to id, "before" to before) }
    fun remove(ids: List<String>) { send("remove", "ids" to JSONArray(ids)) }
    fun clear() { send("clear") }
    fun play(a: String, v: Long = 0) { send("player", "a" to a, "v" to v) }
    /** Tries to connect now instead of waiting for the next try. */
    fun retry() { hurry.trySend(Unit) }
    fun key(k: String) { send("key", "k" to k) }
    /** A touch on the TV screen: [a] is down, move or up; [x] and [y] go from 0 to 1 across the screen. */
    fun touch(a: String, x: Float, y: Float) { send("touch", "a" to a, "x" to x.toDouble(), "y" to y.toDouble()) }
    fun text(s: String) { send("text", "s" to s) }
    fun volume(v: Int) { send("volume", "v" to v) }
    @Volatile private var volumeWant: Int? = null
    private var volumeJob: Job? = null
    /** One step up or down from the volume asked for last, so quick presses add up before the TV answers. Returns it. */
    fun volumeStep(d: Int): Int {
        val i = info.value
        val n = ((volumeWant ?: i.volume) + d).coerceIn(0, maxOf(i.volumeMax, 1))
        volumeWant = n; volume(n)
        volumeJob?.cancel(); volumeJob = scope.launch { delay(1500); volumeWant = null }
        return n
    }
    fun launch(pkg: String) { send("launch", "pkg" to pkg) }
    /** A web page in TV Link's browser on the TV; video files it links to play in the TV's player. */
    fun web(url: String) { send("web", "url" to url) }
    fun webClose() { send("webclose") }
    fun askScreen() { send("screen") }
    /** Turns the TV's link to Tailscale on or off. Off also takes the TV out of the Tailscale network. */
    /** A subtitle for the video playing now: a file on this phone ([path] from [FileServer.shareSub]) or a web address. */
    fun addSub(name: String, kind: String, path: String = "", url: String = ""): Boolean =
        send("subadd", "name" to name, "ext" to kind, "path" to path, "url" to url, "select" to true)
    fun subStyle(s: SubStyle) { send("substyle", "v" to s.json()) }
    /** Starts a slideshow of [photos] on the TV, [secs] each, with [songs] behind it. */
    fun slideshow(photos: List<Photo>, songs: List<Song>, secs: Int, shuffle: Boolean, first: Int = 0) {
        send("show", "photos" to JSONArray(photos.take(5000).map { it.path }), "songs" to songList(songs),
            "secs" to secs, "shuffle" to shuffle, "first" to first)
    }
    /** Plays [songs] on the TV with no photos, from song number [first]. */
    fun music(songs: List<Song>, first: Int, shuffle: Boolean) {
        send("show", "photos" to JSONArray(), "songs" to songList(songs), "shuffle" to shuffle, "song" to first.coerceIn(0, 2999))
    }
    private fun songList(songs: List<Song>) = JSONArray(songs.take(3000).map { JSONObject().put("p", it.path).put("title", it.title).put("artist", it.artist) })
    /** next, prev, toggle, song (v -1 for the one before), music (on or off), secs (v), stop */
    fun showCtl(a: String, v: Long = 0) { send("showctl", "a" to a, "v" to v) }

    private suspend fun <T> get(path: String, f: (Response) -> T): T? = withContext(Dispatchers.IO) {
        runCatching {
            val (host, port) = now ?: address() ?: return@runCatching null
            val r = Request.Builder().url("http://$host:$port$path").header("X-Token", prefs.getString("token", "")!!).build()
            (if (nowRoute == Route.ANY) client(Route.ANY).newCall(r).execute() else anyWay { it.newCall(r).execute() }).use(f)
        }.getOrNull()
    }
    /** Asks the TV to look for a soft update now (web page, channel lists); it also looks once a day by itself. */
    fun background(f: suspend () -> Unit) { scope.launch { f() } }
    /** Makes the TV choose TV Link's keyboard again, for the arrows and typing. */
    fun chooseKeyboard() = send("keyboard")
    fun checkUpdates() {
        notes.tryEmit(Note("Checking for updates…"))
        scope.launch {
            val o = lib("/api/content?check=1")
            val r = o?.optString("result").orEmpty()
            notes.tryEmit(Note(when {
                o == null -> "Could not reach the TV"
                r.startsWith("took") -> "The TV is updated (version ${o.optInt("version")})"
                r.startsWith("up to date") -> "The TV is up to date"
                r.contains("newer app") -> "This update needs a newer TV app first"
                else -> "Could not check: ${o.optString("error").ifEmpty { r }.take(120)}"
            }))
        }
    }
    /** The TV's library: the TV fetches server folders and channel lists itself, so this works away from home too. */
    suspend fun lib(path: String, change: JSONObject? = null): JSONObject? = withContext(Dispatchers.IO) {
        runCatching {
            val (host, port) = now ?: address() ?: return@runCatching null
            val b = Request.Builder().url("http://$host:$port$path").header("X-Token", prefs.getString("token", "")!!)
            if (change != null) b.post(change.toString().toByteArray().toRequestBody(null))
            val r = b.build()
            fun go(c: OkHttpClient) = c.newBuilder().readTimeout(60, TimeUnit.SECONDS).build().newCall(r).execute()
            (if (nowRoute == Route.ANY) go(client(Route.ANY)) else anyWay { go(it) }).use { JSONObject(it.body!!.string()) }
        }.getOrNull()
    }
    /** A small file from the TV, such as a poster. */
    fun bytes(path: String): ByteArray? = runCatching {
        val (host, port) = now ?: address() ?: return null
        val r = Request.Builder().url("http://$host:$port$path").build()
        fun go(c: OkHttpClient) = c.newBuilder().readTimeout(30, TimeUnit.SECONDS).build().newCall(r).execute()
        (if (nowRoute == Route.ANY) go(client(Route.ANY)) else anyWay { go(it) }).use { if (it.isSuccessful) it.body!!.bytes() else null }
    }.getOrNull()
    /** A live TV channel, with the others of its list and group for changing channel from the TV's remote. */
    fun live(list: String, group: String, url: String, name: String) {
        val before = if (player.value.on) queue.value.cur else ""; val at = player.value.time
        if (!send("live", "l" to list, "group" to group, "url" to url)) return
        if (before.isNotEmpty() && queue.value.items.firstOrNull { it.id == before }?.live != true) notes.tryEmit(Note("Playing $name", "Undo", { jump(before, at) }))
    }
    /** Videos from a file server: the first plays now (or all go to the queue), with Undo like [playNow]. */
    fun playFiles(l: List<JSONObject>, at: String) {
        if (l.isEmpty()) return
        val before = if (player.value.on) queue.value.cur else ""; val pos = player.value.time
        val had = queue.value.items.map { it.id }.toSet()
        addItems(l, at)
        if (at != "now" || link.value != Link.ON) return
        notes.tryEmit(Note("Playing ${l.first().optString("title")}", "Undo", {
            val added = queue.value.items.filter { it.id !in had }.map { it.id }
            if (before.isNotEmpty()) jump(before, pos) else play("stop")
            if (added.isNotEmpty()) remove(added)
        }))
    }
    /** The TV's screen now. A TV app that does not know [wide] sends the usual size. */
    suspend fun picture(wide: Boolean = false): ByteArray? = get(if (wide) "/api/screen?w=1280" else "/api/screen") { r -> if (r.code == 200) r.body?.bytes() else null }
    suspend fun apps(): List<Pair<String, String>>? = get("/api/apps") { r -> JSONObject(r.body!!.string()).getJSONArray("apps").objects().map { it.getString("pkg") to it.getString("name") } }
}
