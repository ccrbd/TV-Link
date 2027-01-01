package com.tvlink.tv

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.SystemClock
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Messages between the main process and the player process are small JSON texts. */
fun Messenger.post(o: JSONObject, reply: Messenger? = null): Boolean = runCatching {
    send(Message.obtain().apply { data = Bundle().apply { putString("j", o.toString()) }; replyTo = reply })
}.isSuccess

/** The player connects to this from its own process. */
class PlayerHub : Service() {
    private val inbox = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(m: Message) { Playback.received(JSONObject(m.data.getString("j") ?: return), m.replyTo) }
    })
    override fun onBind(i: Intent?): IBinder = inbox.binder
}

/**
 * Main process side of the player. It owns what is played and where it was, and watches the player:
 * a video decoder can freeze for good, and then only ending its process helps. The video then starts
 * again from the same place, while the remote and the queue keep working.
 */
@SuppressLint("StaticFieldLeak") // the application context
object Playback {
    private const val SILENT_MS = 12_000L
    private const val STUCK_MS = 6_000L
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val look = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val idle = JSONObject().put("state", "idle")
    private lateinit var app: Context
    private var peer: Messenger? = null
    private var pid = 0
    private var clip = false // the connected player is the one for YouTube and Facebook videos
    private var leaving = 0 // a player that said goodbye but may still be closing
    private var seen = 0L
    private var starting = 0L
    private var starts = 0
    private var freezes = 0
    private var frozeAt = -1L
    private var time = 0L
    private var length = 0L
    private var from = -1L // where to start instead of the saved place
    private var software = false
    @Volatile var active = false; private set
    @Volatile var snapshot: JSONObject = idle; private set
    @Volatile var onChange: () -> Unit = {}

    fun init(c: Context) { app = c }
    private fun now() = SystemClock.elapsedRealtime()
    private fun publish(o: JSONObject) { snapshot = o; onChange() }

    /** Plays the queue's current video. */
    /** Plays the queue's current video, from [at] ms when given (Undo goes back to the very spot), else where it was left. */
    fun load(c: Context, at: Long = -1) { app = c.applicationContext; main.post { software = false; from = at; freezes = 0; frozeAt = -1; begin() } }

    fun command(c: Context, a: String, v: Long): String {
        app = c.applicationContext
        if (active) { main.post { if (a == "next" || (a == "prev" && (time < 10_000 || live()))) step(if (a == "next") 1 else -1) else peer?.post(JSONObject().put("c", "act").put("a", a).put("v", v)) }; return "" }
        when (a) {
            "toggle", "play" -> {
                val cur = Queue.current()
                if (cur == null) Queue.first()?.let { Queue.jump(it.id) } ?: return "The queue is empty"
                else if (finished(cur.key)) Queue.step(1) // the last one was watched to the end, so go on with what was added later
                load(c)
            }
            "next", "prev" -> { if (!Queue.step(if (a == "next") 1 else -1)) return "No more videos in the queue"; load(c) }
            "stop", "pause" -> {}
            else -> return "Nothing is playing"
        }
        return ""
    }

    private fun finished(key: String) = Positions.one(key)?.let { it.getLong(1) > 0 && it.getLong(0) >= it.getLong(1) } == true

    private fun live() = Queue.current()?.key?.startsWith("live:") == true

    /** Plays a live TV channel; [list] are the channels around it, for changing channel with the remote. */
    fun channel(c: Context, list: List<Live.Ch>, i: Int) = tune(c, Live.start(list, i))

    /** Plays a channel of a list; the ones around it in that list (and group) come with up and down. */
    fun live(c: Context, l: String, group: String, url: String): String {
        val all = Lib.channels(l, false).optJSONArray("channels") ?: return "That list is not on the TV"
        // Channels that did not work when last tried are skipped, unless one is chosen.
        val list = (0 until all.length()).map { all.getJSONObject(it) }.filter { (group.isEmpty() || it.optString("group") == group) && (!it.optBoolean("dead") || it.optString("url") == url) }
            .map { Live.Ch(it.optString("name").ifEmpty { "Channel" }, it.getString("url"), it.optString("logo"), it.optString("group"), Lib.isWeb(it)) }
        val i = list.indexOfFirst { it.url == url }
        if (i < 0) return "That channel is no longer in the list"
        channel(c, list, i)
        return ""
    }

    /** The next or previous channel, asked from the TV browser showing a web channel. */
    fun zap(c: Context, d: Int) { Log.add("channel ${if (d > 0) "up" else "down"} from the web page"); tune(c, Live.step(d) ?: return) }

    /** A stream plays in the player; a web channel (YouTube live, BTV's site) opens full screen in the TV browser. */
    private fun tune(c: Context, ch: Live.Ch) {
        app = c.applicationContext
        Lib.playedChannel(ch.name, ch.url, ch.logo, ch.group, ch.web)
        Log.add("channel: ${ch.name}" + if (ch.web) " (web page)" else "")
        if (ch.web) {
            main.post { if (active) end() } // the player makes way
            Live.webOn = true
            WebActivity.channel(c, ch.url, ch.name)
            return
        }
        if (live()) Queue.swap(Live.item(ch)) else Queue.add(listOf(Live.item(ch)), "now")
        load(c)
    }

    private fun step(d: Int) {
        if (live()) {
            val ch = Live.step(d) ?: return run { peer?.post(JSONObject().put("c", "say").put("text", "No other channels in this list")) }
            tune(app, ch)
            return
        }
        if (Queue.step(d)) { software = false; from = -1; freezes = 0; frozeAt = -1; begin() }
        else if (d < 0) peer?.post(JSONObject().put("c", "act").put("a", "seek").put("v", 0))
        else peer?.post(JSONObject().put("c", "say").put("text", "No more videos in the queue"))
    }

    private fun address(i: Item): String? {
        if (i.clip) return i.url
        if (i.dev.isEmpty()) return Reach.known(i.url) ?: i.url
        if (i.path.startsWith("/b/")) return Relay.address(i.dev, i.path)
        return Devices.fileUrl(i.dev, i.path)
    }

    private fun begin() {
        val i = Queue.current() ?: return end()
        if (Show.on) Show.stop() // a video ends the slideshow
        if (Cast.on) Cast.stop() // and screen sharing
        if (Live.webOn) { Live.webOn = false; WebActivity.close(app) } // and a web channel
        active = true
        if (peer != null && clip != i.clip) { // the other player makes way
            val old = pid
            peer?.post(JSONObject().put("c", "act").put("a", "stop").put("v", 0)); peer = null; pid = 0
            starting = now(); starts = 1
            main.postDelayed({ if (active && peer == null) open() }, 300)
            main.postDelayed({ if (pid != old) Process.killProcess(old) }, 5000)
        }
        val p = peer
        if (p == null) {
            if (starting == 0L) {
                starting = now(); starts = 1
                if (leaving > 0) { Process.killProcess(leaving); leaving = 0; main.postDelayed({ if (active && peer == null) open() }, 400) } else open()
            }
            publish(JSONObject().put("state", "opening").put("id", i.id).put("title", i.title).put("time", 0).put("length", i.ms).put("msg", ""))
        } else {
            time = if (from >= 0) from else Positions.resume(i.key); length = i.ms
            p.post(JSONObject().put("c", "load").put("id", i.id).put("title", i.title).put("ms", i.ms).put("phone", i.dev.isNotEmpty()).put("browser", i.path.startsWith("/b/")).put("from", i.from).put("live", i.key.startsWith("live:")).put("clip", if (i.clip) i.key else "")
                .put("url", address(i) ?: "").put("pos", time).put("software", software).put("next", Queue.following()?.title ?: "")
                .put("subs", i.subsJson()).put("pick", i.pick).put("delay", i.delay))
        }
        extras(i)
        main.removeCallbacks(watch); main.postDelayed(watch, 1000)
    }

    /** Looks up what YouTube and Facebook videos are called, when the phone did not say. */
    fun names(l: List<Item>) {
        for (i in l) if (i.title == Clip.siteName(i.key)) Subtitles.work.execute {
            val n = Clip.of(i.url)?.let { Clip.title(it) }.orEmpty()
            if (n.isNotEmpty() && Queue.edit(i.id) { it.title = n }) main.post { if (Queue.current()?.id == i.id) peer?.post(JSONObject().put("c", "title").put("title", n)) }
        }
    }

    /** What a site tells about a video besides the video: its own subtitles, or the name of a pasted link. Asked for once, when it plays. */
    private fun extras(i: Item) {
        if (i.clip) return names(listOf(i))
        val page = i.page
        if (page.isEmpty()) return
        i.page = ""
        Subtitles.work.execute {
            runCatching {
                if (page == "?") {
                    val n = Dflix.fileName(i.url)
                    if (n.isNotEmpty()) { Sites.name(i.url, n); Queue.edit(i.id) { it.title = n }; main.post { if (Queue.current()?.id == i.id) peer?.post(JSONObject().put("c", "title").put("title", n)) } }
                } else Dflix.subs(page).forEachIndexed { k, (name, url, _) ->
                    runCatching { Subtitles.fetch(url, "vtt") }.onSuccess { addSub(i.id, Sub(name, it.path), k == 0 && i.pick.isEmpty()) }.onFailure { Log.add("subtitle $name of ${i.title.take(60)} not added: $it") }
                }
            }.onFailure { Log.add("dflix did not tell more about ${i.title.take(60)}: $it") }
        }
    }

    // ---- subtitles looked for with the TV's own remote ----

    private val finder = java.util.concurrent.Executors.newSingleThreadExecutor()

    private fun findSubs(o: JSONObject) {
        val i = Queue.current()?.takeIf { it.id == o.optString("id") } ?: return
        val lang = o.optString("lang").ifEmpty { SubSearch.lang }.also { if (o.has("lang")) SubSearch.lang = it }
        val url = if (i.dev.isEmpty()) i.url else address(i).orEmpty()
        finder.execute {
            val r = JSONObject().put("c", "found").put("id", i.id).put("lang", lang).put("langs", org.json.JSONArray(SubSearch.LANGS.map { org.json.JSONArray(listOf(it.first, it.second)) }))
            runCatching { r.put("items", SubSearch.search(i.title, url, lang)) }.onFailure { Log.add("subtitle search: ${it.message}"); r.put("error", it.message ?: "The search did not work") }
            main.post { peer?.post(r) }
        }
    }

    private fun getSub(o: JSONObject) {
        val id = o.optString("id")
        finder.execute {
            runCatching { SubSearch.get(o.getLong("file")) }
                .onSuccess { addSub(id, Sub(o.optString("name").take(120).ifEmpty { "Added subtitles" }, it.path), true); Subtitles.clean(Queue.subFiles() + it.path); main.post { peer?.post(JSONObject().put("c", "got").put("error", "")) } }
                .onFailure { e -> Log.add("subtitle download: ${e.message}"); main.post { peer?.post(JSONObject().put("c", "got").put("error", e.message ?: "The subtitle could not be added")) } }
        }
    }

    private fun open() { runCatching { app.startActivity(Intent(app, if (Queue.current()?.clip == true) ClipActivity::class.java else PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { Log.add("player did not open: $it") } }

    private val watch = object : Runnable {
        override fun run() {
            if (!active) return
            val n = now()
            if (peer != null) { if (n - seen > SILENT_MS) again("player was silent") }
            else if (starting > 0 && n - starting > 15_000) { if (++starts > 3) { Log.add("player does not start"); end() } else { starting = n; open() } }
            main.postDelayed(this, 1000)
        }
    }

    /** Ends a player that froze or crashed, and continues from the same place. */
    private fun again(why: String) {
        freezes = if (time > frozeAt + 5000) 1 else freezes + 1
        frozeAt = time
        Log.add("$why at ${time / 1000}s, starting it again ($freezes)")
        save(); drop()
        if (freezes > 3) { if (Queue.step(1)) { freezes = 0; frozeAt = -1; from = -1; software = false } else return end() }
        else { from = time; software = freezes >= 2 }
        starting = now(); starts = 1
        publish(JSONObject(snapshot.toString()).put("state", "waiting").put("msg", "Starting the player again…"))
        main.postDelayed({ if (active && peer == null) open() }, 700)
    }

    /** Adds a subtitle file to a video; to the player as well when that video is playing. */
    fun addSub(id: String, s: Sub, select: Boolean) {
        main.post {
            var n = -1
            if (!Queue.edit(id) { n = it.subs.size; it.subs.add(s); if (select) it.pick = "x$n" }) return@post
            if (active && Queue.current()?.id == id) peer?.post(JSONObject().put("c", "subadd").put("name", s.name).put("file", s.file).put("n", n).put("select", select))
        }
    }

    /** A new subtitle style: added subtitles show it at once; the video's own need a restart, which the player asks for. */
    fun restyle(s: SubStyle) { main.post { if (active) peer?.post(JSONObject().put("c", "style").put("v", s.json())) } }

    /** Starts the player again at the same place, for settings it only reads when it starts. */
    fun restart() {
        main.post {
            if (!active || peer == null) return@post
            Log.add("player restarted for new settings")
            save(); from = time; drop()
            starting = now(); starts = 1
            publish(JSONObject(snapshot.toString()).put("state", "waiting").put("msg", "Changing the subtitle style…"))
            main.postDelayed({ if (active && peer == null) open() }, 500)
        }
    }

    private fun drop() { val p = pid; peer = null; pid = 0; if (p > 0 && p != Process.myPid()) Process.killProcess(p) }

    private fun end() { active = false; starting = 0; main.removeCallbacks(watch); peer?.post(JSONObject().put("c", "act").put("a", "stop").put("v", 0)); peer = null; publish(idle) }

    private fun save() {
        val i = Queue.current() ?: return
        if (time > 0 && !i.key.startsWith("live:")) { Positions.put(i.key, time, length); tell(i.key) }
    }
    private fun tell(key: String) { Positions.one(key)?.let { ControlServer.broadcast(JSONObject().put("t", "position").put("key", key).put("v", it)) } }

    /** A message from the player. */
    fun received(o: JSONObject, reply: Messenger?) {
        val who = o.getInt("pid")
        if (o.getString("m") == "log") { Log.add(o.getString("text")); return }
        if (o.getString("m") == "hello") {
            // The main process was started again while a video was playing: carry on with it.
            val goingOn = !active && o.optString("id").let { it.isNotEmpty() && it == Queue.current()?.id }
            if (goingOn) active = true
            val right = o.optBoolean("clip") == (Queue.current()?.clip == true)
            if (!active || reply == null || !right) { reply?.post(JSONObject().put("c", "act").put("a", "stop").put("v", 0)); return }
            if (leaving == who) leaving = 0
            peer = reply; pid = who; clip = o.optBoolean("clip"); seen = now(); starting = 0
            runCatching { reply.binder.linkToDeath({ main.post { if (pid == who && active) again("player crashed") } }, 0) }
            if (goingOn) { Log.add("found the video still playing"); main.removeCallbacks(watch); main.postDelayed(watch, 1000) } else begin()
            return
        }
        if (who != pid) return
        seen = now()
        when (o.getString("m")) {
            "state" -> {
                if (o.optLong("stuck") > STUCK_MS) return again("video decoder froze")
                val s = o.getJSONObject("s")
                if (s.optString("id") != Queue.current()?.id) return
                time = s.getLong("time"); length = s.getLong("length")
                if (o.optBoolean("fine")) { from = -1 }
                publish(s)
            }
            "save" -> save()
            // The player cannot reach a link: perhaps only the router does not know the site.
            "lost" -> {
                val i = Queue.current()?.takeIf { it.id == o.optString("id") && it.dev.isEmpty() } ?: return
                look.execute { val u = Reach.find(i.url) ?: return@execute; main.post { if (Queue.current()?.id == i.id) peer?.post(JSONObject().put("c", "source").put("url", u)) } }
            }
            "restart" -> restart()
            "subfind" -> findSubs(o)
            "subget" -> getSub(o)
            "subchoice" -> { val id = o.optString("id"); Queue.edit(id) { it.pick = o.optString("pick"); it.delay = o.optLong("delay") } }
            "ended" -> {
                Queue.current()?.let { val l = maxOf(length, time, 1); Positions.put(it.key, l, l); tell(it.key) }
                if (Queue.step(1)) { software = false; from = -1; freezes = 0; frozeAt = -1; begin() } else end()
            }
            "step" -> { if (live()) Log.add("channel ${if (o.getInt("d") > 0) "up" else "down"} from the player"); step(o.getInt("d")) }
            "bye" -> {
                if (active && o.has("time") && o.optString("id") == Queue.current()?.id && o.getLong("time") > 0) { time = o.getLong("time"); save() }
                active = false; peer = null; starting = 0; main.removeCallbacks(watch); publish(idle)
                // It ends itself once the video engine has stopped. If that hangs, end it here.
                leaving = pid; pid = 0
                val p = leaving
                main.postDelayed({ if (leaving == p) { leaving = 0; Process.killProcess(p) } }, 6000)
            }
        }
    }

    /** A phone is connected again, perhaps with a new address: a video waiting for it can go on at once. */
    fun sourceBack(dev: String) { main.post { val i = Queue.current() ?: return@post; if (i.dev == dev) peer?.post(JSONObject().put("c", "source").put("url", address(i) ?: "")) } }
    fun queueChanged() { main.post { peer?.post(JSONObject().put("c", "next").put("title", Queue.following()?.title ?: "")) } }
}

/** What went wrong with an address, found by asking for its first byte. */
enum class Probe { OK, GONE, REFUSED, WEBPAGE, UNREACHABLE;
    companion object {
        fun check(url: String): Probe {
            if (!url.startsWith("http", true)) return OK
            return runCatching {
                val h = URL(url).openConnection() as HttpURLConnection
                try {
                    h.connectTimeout = 5000; h.readTimeout = 8000
                    h.setRequestProperty("Range", "bytes=0-0")
                    of(h.responseCode, h.contentType)
                } finally { h.disconnect() }
            }.getOrDefault(UNREACHABLE)
        }
        /** Whether the server takes no connection at all. One that is only slow, or busy, is not off. */
        fun off(url: String): Boolean = runCatching {
            val u = URL(url); val port = if (u.port > 0) u.port else u.defaultPort
            java.net.InetAddress.getAllByName(u.host).take(3).none { ip -> runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress(ip, port), 4000) } }.isSuccess }
        }.getOrDefault(false)
        fun of(code: Int, type: String?) = when {
            code == 404 || code == 410 -> GONE
            code >= 500 -> UNREACHABLE
            code >= 400 -> REFUSED
            type?.startsWith("text/html", true) == true -> WEBPAGE
            else -> OK
        }
    }
}

/** Decides what to do when playback stops without reaching the end. */
class Recovery(private val fromPhone: Boolean, private val browser: Boolean = false) {
    private var since = 0L
    private var tries = 0
    private var stuck = 0
    private var lastPos = -1L

    sealed class Step {
        /** Play again from the same place after [ms]. */
        class Again(val ms: Long, val software: Boolean) : Step()
        /** The source is away: check again after [ms]. */
        class Wait(val ms: Long) : Step()
        class GiveUp(val why: String) : Step()
        object Ended : Step()
    }

    /** Called after the video played normally for a while. */
    fun fine() { since = 0; tries = 0; stuck = 0; lastPos = -1 }

    fun next(p: Probe, pos: Long, now: Long): Step {
        if (since == 0L) since = now
        tries++
        val wait = longArrayOf(500, 1000, 2000, 3000).getOrElse(tries - 1) { 5000 }
        return when (p) {
            Probe.GONE -> Step.GiveUp(if (browser) "The TV Link page on the computer does not have this file now. Add it there again" else if (fromPhone) "This video is no longer on the phone" else "Nothing was found at this link")
            Probe.REFUSED -> Step.GiveUp(if (fromPhone) "The phone did not allow this video. Pair again" else "This link does not allow playing")
            Probe.WEBPAGE -> Step.GiveUp("This link is a web page, not a video")
            Probe.UNREACHABLE -> if (now - since > if (fromPhone) 30 * 60_000 else 3 * 60_000) Step.GiveUp(if (browser) "The computer with this file cannot be reached" else if (fromPhone) "The phone cannot be reached" else "This link cannot be reached") else Step.Wait(wait)
            Probe.OK -> {
                if (pos > lastPos + 3000) stuck = 0
                lastPos = maxOf(pos, lastPos)
                // The source is fine but the video will not go on here: try the other decoder, then stop.
                when (++stuck) {
                    1 -> Step.Again(wait, false)
                    2 -> Step.Again(wait, true)
                    else -> if (pos > 60_000) Step.Ended else Step.GiveUp("This video cannot be played")
                }
            }
        }
    }
}
