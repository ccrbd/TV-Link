package com.tvlink.tv

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import java.util.concurrent.Executors

/** What to play, as told by the main process. */
/**
 * Player settings that can be changed from a paired computer while finding what works on a TV.
 * Kept in a file so the player process reads them at each start.
 */
class PlayerTest(val args: List<String> = emptyList(), val subs: Boolean = true, val texture: Boolean = false, val mainThread: Boolean = false) {
    fun describe() = "args=$args subs=$subs texture=$texture main=$mainThread"
    fun json() = JSONObject().put("args", JSONArray(args)).put("subs", subs).put("texture", texture).put("main", mainThread)
    companion object {
        private val ARG = Regex("^-{1,2}[a-z0-9][a-z0-9-]{0,40}(=[A-Za-z0-9._:,-]{0,40})?$")
        fun from(o: JSONObject): PlayerTest {
            val a = o.optJSONArray("args") ?: JSONArray()
            val args = (0 until minOf(a.length(), 12)).map { a.getString(it) }
            require(args.all { ARG.matches(it) }) { "bad player setting" }
            return PlayerTest(args, o.optBoolean("subs", true), o.optBoolean("texture"), o.optBoolean("main"))
        }
        fun read(c: Context) = runCatching { from(JSONObject(java.io.File(c.filesDir, "player-test.json").readText())) }.getOrDefault(PlayerTest())
        fun write(c: Context, t: PlayerTest) = java.io.File(c.filesDir, "player-test.json").writeText(t.json().toString())
    }
}

class Play(val id: String, var title: String, val phone: Boolean, val from: String, var url: String, var next: String, val browser: Boolean = false, val live: Boolean = false) {
    /** Added subtitle files (name, file on the TV), which one is shown, and how late in ms. See [Item]. */
    val subs = ArrayList<Pair<String, String>>()
    var pick = ""
    var delay = 0L
}

/**
 * Shows one video at a time and tells the main process how it goes. When a phone or link drops out it
 * waits and goes on from the same place. Runs in its own process, see [Playback].
 */
class PlayerActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    /** VLC can block for seconds when a connection hangs, so it never runs on the main thread. */
    private val work = Executors.newSingleThreadExecutor()
    private val net = Executors.newSingleThreadExecutor()
    private val inbox = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(m: Message) { if (!isDestroyed) told(JSONObject(m.data.getString("j") ?: return)) }
    })
    private val link = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName, b: IBinder) { hub = Messenger(b); tell("hello", JSONObject().put("id", item?.id ?: "")) }
        override fun onServiceDisconnected(n: ComponentName) { hub = null } // Android connects it again by itself
    }
    private var vlc: LibVLC? = null
    private var player: MediaPlayer? = null

    private var item: Play? = null
    private var hub: Messenger? = null
    private var busySince = 0L // when the video engine started on something that has not finished
    private var recovery = Recovery(false)
    private var gen = 0 // events from an earlier video are ignored
    private var state = "opening"
    private var msg = ""
    private var time = 0L
    private var length = 0L
    private var buffer = 0
    private var target = -1L // where a seek is going
    private var moved = 0L // when the time last went forward
    private var steady = 0L // when it started to play without trouble
    private var savedAt = 0L
    private var paused = false
    private var software = false
    private var rate = 1f
    private var repeats = 0

    private lateinit var panel: LinearLayout
    private lateinit var title: TextView
    private lateinit var times: TextView
    private lateinit var upNext: TextView
    private lateinit var bar: ProgressBar
    private lateinit var notice: TextView
    private lateinit var menu: PlayerMenu
    private var menuAt = "" // which of its lists is open
    private var found: JSONObject? = null // what the last subtitle search brought

    private val hide = Runnable { if (state == "playing") { panel.visibility = View.GONE; subView.lift = 0 } }
    private val applySeek = Runnable {
        val t = target; val p = player; val len = length
        if (t >= 0 && p != null) { engine { if (bySpot && len > 0) p.position = (t.toDouble() / len).toFloat() else p.time = t }; moved = now(); main.postDelayed(seekDone, 1500) }
    }
    /** A phone's smaller copy: jumps go by position (time / length), and a start in the middle waits for the length. */
    @Volatile private var bySpot = false
    @Volatile private var startAt = 0L
    /** The jump to where a smaller copy should start, once the engine plays it and knows its length. */
    private fun startSpot() {
        val at = startAt
        if (at <= 0 || state != "playing" || length <= 0 || player == null) return
        startAt = 0; target = at; time = at
        main.removeCallbacks(seekDone); main.removeCallbacks(applySeek); main.post(applySeek)
    }
    private val seekDone = Runnable { target = -1 }
    private var retry: Runnable? = null
    private val tick = object : Runnable { override fun run() { watch(); main.postDelayed(this, 1000) } }

    private fun now() = SystemClock.elapsedRealtime()
    private fun tell(m: String, o: JSONObject = JSONObject()) { hub?.post(o.put("m", m).put("pid", Process.myPid()), inbox) }
    private fun log(s: String) = tell("log", JSONObject().put("text", s))
    private var test = PlayerTest()
    private fun engine(f: () -> Unit) {
        val job = Runnable {
            busySince = now()
            try { f() } catch (e: Exception) { log("player: $e") } finally { busySince = 0 }
        }
        if (test.mainThread) main.post(job) else work.execute(job)
    }
    private var opened = 0L
    /**
     * The video engine builds a list of the TV's fonts the first time it plays, which took more than
     * 30 seconds on the Rangs TV. Until that has worked once, a start gets much longer before it counts as stuck.
     */
    private var ready = true
    private fun readyFile() = java.io.File(filesDir, "player-ready")
    private var vouts = 0
    private var dumped = false
    /** Counts from the video engine, a few seconds after a start, to see where a video gets stuck. */
    private fun report(g: Int, always: Boolean = false) {
        val p = player ?: return
        Thread {
            val st = runCatching { val m = p.media; val x = m?.stats; m?.release(); x }.getOrNull()
            val line = if (st == null) "no counts" else "read ${st.readBytes / 1024} KB, video decoded ${st.decodedVideo} shown ${st.displayedPictures} lost ${st.lostPictures}, audio decoded ${st.decodedAudio} played ${st.playedAbuffers} lost ${st.lostAbuffers}"
            main.post { if (always || g == gen) log("player after ${(now() - opened) / 1000}s: $state, time ${time / 1000}s, outputs $vouts, $line") }
        }.start()
    }
    /** Keeps the video engine's own messages from this process, for the computer to read. */
    private fun dump(why: String) {
        if (dumped) return
        dumped = true
        val pid = Process.myPid()
        Thread {
            runCatching {
                val pr = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "time", "-t", "1500", "--pid=$pid"))
                val text = pr.inputStream.bufferedReader().readText()
                java.io.File(filesDir, "engine.log").writeText("$why\n$text")
            }.onFailure { log("could not keep the engine log: $it") }
        }.start()
    }

    private fun told(o: JSONObject) {
        when (o.getString("c")) {
            "load" -> {
                item = Play(o.getString("id"), o.getString("title"), o.getBoolean("phone"), o.getString("from"), o.getString("url"), o.getString("next"), o.optBoolean("browser"), o.optBoolean("live")).apply {
                    o.optJSONArray("subs")?.let { a -> for (n in 0 until a.length()) a.getJSONObject(n).let { subs.add(it.getString("name") to it.getString("file")) } }
                    pick = o.optString("pick"); delay = o.optLong("delay")
                }
                recovery = Recovery(o.getBoolean("phone"), o.optBoolean("browser")); length = o.getLong("ms"); time = o.getLong("pos"); software = o.getBoolean("software")
                paused = false; msg = ""; rate = 1f
                found = null; menu.close()
                show("opening")
                if (player != null) open(time, software)
            }
            "act" -> act(o.getString("a"), o.getLong("v"))
            "say" -> say(o.getString("text"))
            "title" -> { item?.title = o.getString("title"); refresh(); publish() }
            "found" -> if (o.optString("id") == item?.id) { found = o; if (menu.open && menuAt == "find") findMenu() }
            "got" -> if (menu.open && menuAt == "find") { val e = o.optString("error"); if (e.isEmpty()) { menu.close(); say("Subtitles added") } else { found = (found ?: JSONObject()).put("error", e); findMenu() } }
            "next" -> { item?.next = o.getString("title"); refresh() }
            "subadd" -> {
                val i = item ?: return; val n = o.getInt("n"); val sel = o.getBoolean("select")
                if (n != i.subs.size) return // the list is out of step; it comes right with the next video
                i.subs.add(o.getString("name") to o.getString("file"))
                if (sel) { i.pick = "x$n"; if (applied) pickSub() }
                choice(); publish()
            }
            "style" -> { styleSubs(SubStyle.from(o.getJSONObject("v"))); if (item?.pick?.startsWith("t") == true) tell("restart") }
            "source" -> { val i = item ?: return; val u = o.getString("url"); if (u != i.url && !i.phone) recovery = Recovery(false, i.browser); i.url = u; if (state == "waiting") { gen++; cancelRetry(); check() } }
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        @Suppress("DEPRECATION")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_FULLSCREEN or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        val video = VLCVideoLayout(this)
        videoBox = video
        setContentView(FrameLayout(this).apply { setBackgroundColor(Color.BLACK); addView(video, FrameLayout.LayoutParams(-1, -1)); overlay(this) })
        alive++
        bindService(Intent(this, PlayerHub::class.java), link, Context.BIND_AUTO_CREATE)
        ready = readyFile().exists()
        val t = PlayerTest.read(this)
        test = t
        work.execute {
            val t0 = now()
            val all = listOf("--http-reconnect") + SubStyle.read(this).args() + t.args
            android.util.Log.i("TVLink", "engine args $all")
            val v = runCatching { LibVLC(applicationContext, ArrayList(all)) }.onFailure { android.util.Log.e("TVLink", "player engine failed", it) }.getOrNull()
            log("player engine ready in ${now() - t0} ms, settings ${t.describe()}")
            main.post {
                if (v == null) { finish(); return@post }
                if (isDestroyed) { work.execute { v.release() }; return@post }
                vlc = v
                player = MediaPlayer(v).also { it.attachViews(video, null, t.subs, t.texture) }
                texture = t.texture
                if (item != null) open(time, software)
            }
        }
        tick.run(); subTick.run()
    }

    private fun open(from: Long, software: Boolean) {
        val i = item ?: return; val p = player ?: return; val v = vlc ?: return
        val g = ++gen
        cancelRetry()
        state = "opening"; buffer = 0; target = -1; steady = 0; moved = now(); time = from
        opened = now(); vouts = 0; applied = false
        main.postDelayed({ report(g) }, 8000)
        val url = i.url.ifEmpty { return trouble(Probe.UNREACHABLE) }
        val wantPause = paused
        val tex = test.texture || i.id in tall
        if (tex != texture) {
            p.detachViews(); p.attachViews(videoBox, null, test.subs, tex); texture = tex; surfaces()
            log(if (tex) "turned or tall video: drawing it the slower way that this TV turns and sizes right" else "back to the fast way of drawing video")
        }
        engine {
                p.setEventListener(null)
                p.stop()
                val m = Media(v, Uri.parse(url))
                m.setHWDecoderEnabled(!software, false)
                val small = url.contains("/z/")
                bySpot = small; startAt = if (small) from else 0
                m.addOption(":network-caching=" + if (small) 3000 else if (i.phone) 1500 else 4000)
                // A phone's smaller copy is made as it plays, from the spot asked for: jump by position, not by searching
                // for a time (the engine cannot jump by time in it; see seekTo and startAt).
                if (small) m.addOption(":ts-seek-percent")
                if (from > 0 && !small) m.addOption(":start-time=" + from / 1000.0)
                if (wantPause) m.addOption(":start-paused")
                p.media = m
                m.release()
                p.setEventListener { e -> if (g == gen) event(e) }
                p.play()
                if (rate != 1f) p.rate = rate
        }
        publish()
    }

    private fun event(e: MediaPlayer.Event) {
        when (e.type) {
            MediaPlayer.Event.Vout -> { vouts = e.voutCount; return }
            MediaPlayer.Event.Playing -> {
                if (!applied) { applied = true; applySubs() }
                state = "playing"; moved = now(); if (steady == 0L) steady = now(); show("playing"); startSpot() }
            MediaPlayer.Event.Paused -> { state = "paused"; show("paused") }
            MediaPlayer.Event.TimeChanged -> if (target < 0 && e.timeChanged > 0) {
                if (!ready) { ready = true; log("player ready after ${(now() - opened) / 1000}s"); runCatching { readyFile().createNewFile() } }
                if (e.timeChanged != time) moved = now(); time = e.timeChanged; timeAt = now(); return }
            MediaPlayer.Event.LengthChanged -> if (e.lengthChanged > 0) { length = e.lengthChanged; startSpot() }
            MediaPlayer.Event.Buffering -> { buffer = e.buffering.toInt(); if (buffer in 1..99) moved = now(); return }
            MediaPlayer.Event.EndReached -> { if (length > 0 && time < length - 15_000) failed("stopped early at ${time / 1000} of ${length / 1000}s") else ended(); return }
            MediaPlayer.Event.EncounteredError -> { failed("error at ${time / 1000}s"); return }
            else -> return
        }
        publish()
    }

    /** Once a second: saves the place, and notices when a video hangs without telling. */
    private fun watch() {
        val n = now()
        if (state == "playing") {
            if (n - moved > 12_000 && target < 0) failed("hung at ${time / 1000}s")
            else if (steady > 0 && n - steady > 15_000 && n - moved < 3000) recovery.fine()
            if (n - savedAt > 10_000) { savedAt = n; tell("save") }
        } else if (state == "opening" && player != null && n - moved > (if (ready) 30_000 else 240_000)) failed("did not start")
        else if (state == "opening" && player != null && n - moved > 5_000 && asked != gen && item?.phone == false) { // no need to wait long for a server that is off
            asked = gen; val g = gen; val url = item?.url.orEmpty()
            net.execute { if (Probe.off(url)) main.post { if (g == gen && !isDestroyed && state == "opening") failed("its server does not answer", Probe.UNREACHABLE) } }
        }
        refresh(); publish()
    }

    private var asked = -1
    private fun failed(why: String, known: Probe? = null) {
        val i = item ?: return
        log("playback ${i.title.take(60)}: $why")
        report(gen, true); dump(why)
        gen++; state = "waiting"; steady = 0
        player?.let { p -> engine { p.setEventListener(null); p.stop() } }
        if (known == null) check() else answered(known, item?.url.orEmpty())
    }

    private fun check() {
        val g = gen; val url = item?.url ?: return
        net.execute { val r = if (url.isEmpty()) Probe.UNREACHABLE else Probe.check(url); main.post {
            if (g != gen || isDestroyed) return@post
            answered(r, url)
        } }
    }

    private fun answered(r: Probe, url: String) {
        if (r == Probe.UNREACHABLE && item?.phone == false && !url.startsWith("http://127.0.0.1")) tell("lost", JSONObject().put("id", item?.id))
        trouble(r)
    }

    private fun trouble(p: Probe) {
        val i = item ?: return
        state = "waiting"
        when (val s = recovery.next(p, time, now())) {
            is Recovery.Step.Again -> { msg = "Connecting again…"; later(s.ms) { open(time, s.software || software) } }
            is Recovery.Step.Wait -> { msg = if (!i.phone) "The server of this video does not answer.\nTrying again…" else if (i.browser) "Waiting for ${i.from}…\nKeep the TV Link page open on it" else "Waiting for ${i.from}…\nOpen TV Link on it and keep it on the same Wi-Fi"; later(s.ms) { check() } }
            is Recovery.Step.Ended -> ended()
            is Recovery.Step.GiveUp -> {
                log("gave up: ${s.why}")
                state = "error"; msg = s.why
                if (i.next.isNotEmpty()) later(5000) { tell("step", JSONObject().put("d", 1)) }
            }
        }
        show(state); publish()
    }

    private fun later(ms: Long, f: () -> Unit) { cancelRetry(); retry = Runnable { retry = null; f() }.also { main.postDelayed(it, ms) } }
    private fun cancelRetry() { retry?.let(main::removeCallbacks); retry = null }

    private fun ended() { gen++; state = "opening"; tellState(); tell("ended") }

    fun act(a: String, v: Long) {
        val p = player
        when (a) {
            "stop" -> { finish(); return }
            "freeze" -> if (BuildConfig.DEBUG) engine { Thread.sleep(600_000) }
            "crash" -> if (BuildConfig.DEBUG) Process.killProcess(Process.myPid())
            "next" -> { tell("step", JSONObject().put("d", 1)); return }
            "prev" -> { if (time > 10_000 && item?.live != true) seekTo(0) else tell("step", JSONObject().put("d", -1)); return }
        }
        if (p == null) return
        when (a) {
            "toggle" -> if (state == "error") { recovery = Recovery(item?.phone == true, item?.browser == true); open(time, software) } else pause(!paused)
            "pause" -> pause(true)
            "play" -> if (state == "error") { recovery = Recovery(item?.phone == true, item?.browser == true); open(time, software) } else pause(false)
            "seek" -> seekTo(v)
            "skip" -> seekTo((if (target >= 0) target else time) + v)
            "audio" -> engine { p.setAudioTrack(v.toInt()); main.post { publish() } }
            "sub" -> {
                val i = item ?: return; val id = v.toInt()
                i.pick = when { id < 0 -> "off"; id >= ADDED -> "x${id - ADDED}"; else -> "t$id" }
                choice(); pickSub(); publish()
            }
            "subdelay" -> { val i = item ?: return; i.delay = v.coerceIn(-600_000, 600_000); choice(); engine { p.setSpuDelay(i.delay * 1000) }; publish() }
            "rate" -> { rate = (v / 100f).coerceIn(0.5f, 2f); engine { p.rate = rate }; publish() }
        }
    }

    private fun pause(on: Boolean) {
        paused = on
        val p = player ?: return
        if (state == "playing" || state == "paused") engine { if (on) p.pause() else p.play() }
        if (on) tell("save") else moved = now()
    }

    private fun seekTo(t: Long) {
        if (state != "playing" && state != "paused") return
        target = t.coerceIn(0, if (length > 0) (length - 3000).coerceAtLeast(0) else Long.MAX_VALUE)
        time = target
        main.removeCallbacks(seekDone); main.removeCallbacks(applySeek); main.postDelayed(applySeek, 300)
        show(state); publish()
    }

    private fun tracks(now: Int, a: Array<MediaPlayer.TrackDescription>?) =
        JSONObject().put("now", now).put("all", JSONArray().apply { a?.forEach { put(JSONObject().put("id", it.id).put("name", it.name)) } })

    private var lastTracks = JSONObject()
    private lateinit var videoBox: VLCVideoLayout
    private var fitted = ""

    // On this TV the fast way of drawing video skips the TV's graphics, and the panel then ignored a phone video's
    // "turn me" note and the room it was given: tall videos came out on their side and stretched over the screen
    // (while the TV's own screenshots showed them right). Drawn the slower way they go through the graphics like
    // everything else. That way loses frames on 1080p 60 fps films, so it is kept for turned or tall videos.
    private var texture = false
    private val tall = HashSet<String>()

    /** Hides the way of drawing not in use, or its last picture stays on the screen. */
    private fun surfaces() {
        val g = videoBox.getChildAt(0) as? android.view.ViewGroup ?: return
        var first = true
        for (k in 0 until g.childCount) {
            val c = g.getChildAt(k)
            when {
                c is android.view.TextureView -> c.visibility = if (texture) View.VISIBLE else View.GONE
                c is android.view.SurfaceView && first -> { c.visibility = if (texture) View.GONE else View.VISIBLE; first = false } // video; the next one is subtitles
            }
        }
    }

    /** Notes each video's shape once, and moves a tall one to the slower way of drawing. */
    private fun fit(t: org.videolan.libvlc.interfaces.IMedia.VideoTrack) {
        val shown = (videoBox.getChildAt(0) as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).map { g.getChildAt(it) }.firstOrNull { it.width > 0 && it.height > 0 } }
        val key = "${t.width}x${t.height} sar ${t.sarNum}:${t.sarDen} turn ${t.orientation}, shown ${shown?.width}x${shown?.height}"
        if (key != fitted) { fitted = key; log("picture $key") }
        val i = item ?: return
        // A "turn me" note (phone held sideways, or a tall picture meant to be shown wide) or a tall picture.
        val turned = t.orientation != 0
        if ((turned || (shown != null && shown.height > shown.width * 1.05)) && !texture && i.id !in tall && state == "playing") {
            tall.add(i.id)
            main.post { if (item === i) open(time, software) }
        }
    }

    // ---- subtitles ----
    // Subtitles in the video file are drawn by the video engine. Added subtitle files are drawn here,
    // with Android's own text drawing: the size is right on every screen, Bangla letters join properly,
    // and a new style shows at once.
    private var applied = false // the choice made before was put back for this video
    private var cues: List<Cue> = emptyList()
    private var cuesOf = "" // which file [cues] came from
    private var timeAt = 0L // when [time] was last reported
    private lateinit var subView: SubView
    private val subTick = object : Runnable {
        override fun run() {
            val i = item
            val t = if (state == "playing") time + ((now() - timeAt) * rate).toLong() else time
            subView.show(if (i == null || cues.isEmpty() || state == "opening" || state == "waiting") "" else SubText.at(cues, t - i.delay))
            main.postDelayed(this, 80)
        }
    }

    /** Once a video plays: puts back the subtitle choice and delay made before. */
    private fun applySubs() {
        val i = item ?: return; val p = player ?: return
        val delay = i.delay
        pickSub()
        if (delay != 0L) engine { p.setSpuDelay(delay * 1000) }
    }

    /** Shows the chosen subtitle: an added file here, or a track of the video in the engine. */
    private fun pickSub() {
        val i = item ?: return; val p = player ?: return
        val pick = i.pick
        val n = if (pick.startsWith("x")) pick.drop(1).toIntOrNull() else null
        val file = n?.let { i.subs.getOrNull(it)?.second }
        if (file == null) { cues = emptyList(); cuesOf = "" }
        else if (file != cuesOf) {
            cuesOf = file; cues = emptyList()
            net.execute {
                val c = runCatching { SubText.parse(java.io.File(file).readBytes(), file.substringAfterLast('.')) }.onFailure { log("subtitle could not be read: $it") }.getOrDefault(emptyList())
                main.post { if (cuesOf == file) { cues = c; if (c.isEmpty()) say("This subtitle file has no lines it can show") } }
            }
        }
        when {
            file != null || pick == "off" -> engine { p.setSpuTrack(-1) }
            pick.startsWith("t") -> pick.drop(1).toIntOrNull()?.let { engine { p.setSpuTrack(it) } }
        }
    }

    private fun styleSubs(s: SubStyle) {
        val h = resources.displayMetrics.heightPixels.toFloat()
        val face = when (s.font) {
            "Noto Serif" -> "serif"; "Droid Sans Mono" -> "monospace"; "Cutive Mono" -> "serif-monospace"; "Coming Soon" -> "casual"
            "Dancing Script" -> "cursive"; "Carrois Gothic SC" -> "sans-serif-smallcaps"; else -> "sans-serif"
        }
        val size = h * 0.052f * s.size / 100f
        subView.style(size, s.color or 0xFF000000.toInt(), Typeface.create(face, if (s.bold) Typeface.BOLD else Typeface.NORMAL),
            size * 0.022f * s.outline, s.box, (h * 0.055f + s.margin * h / 1080f).toInt())
    }
    private fun choice() { val i = item ?: return; tell("subchoice", JSONObject().put("id", i.id).put("pick", i.pick).put("delay", i.delay)) }
    private fun publish() { if (!isDestroyed && !isFinishing) tellState() }
    private fun tellState() {
        val i = item ?: return tell("state", JSONObject().put("s", JSONObject().put("time", 0).put("length", 0)))
        val o = JSONObject().put("state", state).put("id", i.id).put("title", i.title).put("time", time).put("length", length)
            .put("buffer", buffer).put("msg", msg.takeIf { state == "waiting" || state == "error" }?.lineSequence()?.first() ?: "").put("rate", (rate * 100).toInt()).put("delay", i.delay)
        val p = player
        val busy = busySince
        // Asking the engine while it is busy could block this thread as well.
        if (p != null && busy == 0L && (state == "playing" || state == "paused")) runCatching {
            val subs = tracks(if (i.pick.startsWith("x")) ADDED + (i.pick.drop(1).toIntOrNull() ?: 0) else p.spuTrack, p.spuTracks)
            if (i.subs.isNotEmpty()) {
                val all = subs.getJSONArray("all")
                if (all.length() == 0) all.put(JSONObject().put("id", -1).put("name", "Disable"))
                i.subs.forEachIndexed { n, x -> all.put(JSONObject().put("id", ADDED + n).put("name", x.first)) }
            }
            lastTracks = JSONObject().put("audio", tracks(p.audioTrack, p.audioTracks)).put("subs", subs)
            p.currentVideoTrack?.let { lastTracks.put("size", "${it.width}x${it.height}"); fit(it) }
        }
        if (state != "opening") for (k in lastTracks.keys()) o.put(k, lastTracks.get(k))
        if (busy != 0L && now() - busy > 4000 && !dumped) { log("player engine busy for ${(now() - busy) / 1000}s"); dump("engine busy") }
        tell("state", JSONObject().put("s", o).put("stuck", if (busy == 0L) 0 else now() - busy))
    }

    // ---- what is drawn over the video ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun label(size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
    }

    private fun overlay(root: FrameLayout) {
        title = label(24f, Color.WHITE, true); times = label(18f, Color.WHITE); upNext = label(16f, Color.rgb(170, 190, 190))
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(48), dp(64), dp(48), dp(36))
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xE6000000.toInt(), 0x00000000))
            addView(title); addView(bar, LinearLayout.LayoutParams(-1, dp(18)).apply { topMargin = dp(8) })
            addView(LinearLayout(context).apply { addView(times); addView(upNext, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(24) }); upNext.gravity = Gravity.END })
        }
        notice = label(22f, Color.WHITE).apply { maxLines = 4; gravity = Gravity.CENTER; setPadding(dp(28), dp(18), dp(28), dp(18)); background = GradientDrawable().apply { setColor(0xCC0C181A.toInt()); cornerRadius = dp(14).toFloat() } }
        subView = SubView(this)
        styleSubs(SubStyle.read(this))
        root.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        root.addView(subView, FrameLayout.LayoutParams(-1, -1))
        root.addView(notice, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        menu = PlayerMenu(this).apply { onClose = { menuAt = ""; roomForMenu(false); show(state) } }
        root.addView(menu, FrameLayout.LayoutParams(dp(400), -1, Gravity.END))
    }

    private fun show(s: String) {
        panel.visibility = View.VISIBLE
        panel.post { if (panel.visibility == View.VISIBLE) subView.lift = panel.height } // subtitles go above the bar
        notice.text = when (s) { "opening" -> if (ready) "Starting…" else "Getting the player ready for its first use.\nThis takes about a minute and happens only once."; "waiting", "error" -> msg; "paused" -> "Paused"; else -> "" }
        notice.visibility = if (notice.text.isEmpty()) View.GONE else View.VISIBLE
        main.removeCallbacks(hide); if (s == "playing") main.postDelayed(hide, 4000)
        refresh()
    }

    private fun say(s: String) { notice.text = s; notice.visibility = View.VISIBLE; main.postDelayed({ if (state == "playing") notice.visibility = View.GONE }, 2500) }

    private fun refresh() {
        if (panel.visibility != View.VISIBLE) return
        title.text = item?.title ?: ""
        times.text = clock(time) + if (length > 0) " / " + clock(length) else ""
        bar.progress = if (length > 0) (time * 1000 / length).toInt() else 0
        upNext.text = listOfNotNull(item?.next?.takeIf { it.isNotEmpty() }?.let { "Next: $it" }, "▼ Subtitles and more".takeIf { item?.live != true }).joinToString("      ")
    }

    private fun clock(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

    // ---- the menu for the TV's own remote ----

    private fun mainMenu() {
        val i = item ?: return
        menuAt = "main"
        fun names(k: String) = lastTracks.optJSONObject(k)?.let { t -> val a = t.optJSONArray("all") ?: JSONArray(); (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optInt("id") == t.optInt("now") } }
        val sub = if (i.pick == "off") null else names("subs")?.takeIf { it.optInt("id") >= 0 }
        val l = arrayListOf(PlayerMenu.Row("Subtitles", sub?.optString("name") ?: "Off") { subMenu() })
        if ((lastTracks.optJSONObject("audio")?.optJSONArray("all")?.length() ?: 0) > 2) l.add(PlayerMenu.Row("Sound", names("audio")?.optString("name") ?: "") { audioMenu() })
        if (!i.live) {
            if (i.next.isNotEmpty()) l.add(PlayerMenu.Row("Next video", i.next) { menu.close(); act("next", 0) })
            l.add(PlayerMenu.Row("Play from the start") { menu.close(); act("seek", 0) })
            l.add(PlayerMenu.Row("Previous video") { menu.close(); tell("step", JSONObject().put("d", -1)) })
        }
        l.add(PlayerMenu.Row("Stop") { act("stop", 0) })
        menu.show(i.title, l); roomForMenu(true)
    }

    /** Added subtitles move aside, so a change of their time can be seen beside the menu. */
    private fun roomForMenu(on: Boolean) { subView.layoutParams = (subView.layoutParams as FrameLayout.LayoutParams).apply { rightMargin = if (on) dp(400) else 0 } }

    private fun audioMenu() {
        menuAt = "audio"
        val t = lastTracks.optJSONObject("audio"); val a = t?.optJSONArray("all") ?: JSONArray()
        menu.show("Sound", (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optInt("id") >= 0 }
            .map { x -> PlayerMenu.Row(x.optString("name"), on = x.optInt("id") == t!!.optInt("now")) { act("audio", x.optLong("id")); menu.close() } }) { mainMenu() }
    }

    private fun subMenu() {
        val i = item ?: return
        menuAt = "subs"
        val t = lastTracks.optJSONObject("subs"); val a = t?.optJSONArray("all") ?: JSONArray()
        val all = (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optInt("id") >= 0 }
        val now = if (i.pick == "off") -1 else t?.optInt("now", -1) ?: -1
        val l = arrayListOf(PlayerMenu.Row("Off", on = now < 0) { act("sub", -1); menu.close() })
        all.forEach { x -> l.add(PlayerMenu.Row(x.optString("name"), on = x.optInt("id") == now) { act("sub", x.optLong("id")); menu.close() }) }
        if (!i.live) l.add(PlayerMenu.Row("Search online…", "OpenSubtitles") { findMenu(true) })
        if (now >= 0) {
            val d = i.delay; val s = if (d == 0L) "On time" else "%.1f seconds %s".format(kotlin.math.abs(d) / 1000.0, if (d > 0) "later" else "earlier")
            l.add(PlayerMenu.Row("Show earlier", s) { act("subdelay", i.delay - 500); subMenu() })
            l.add(PlayerMenu.Row("Show later", s) { act("subdelay", i.delay + 500); subMenu() })
        }
        menu.show("Subtitles", l) { mainMenu() }; roomForMenu(true)
    }

    /** What OpenSubtitles has for this video. [look] asks again, in [lang] when given. */
    private fun findMenu(look: Boolean = false, lang: String = "") {
        val i = item ?: return
        menuAt = "find"
        if (look && (found == null || found!!.has("error") || lang.isNotEmpty())) {
            found = null
            tell("subfind", JSONObject().put("id", i.id).apply { if (lang.isNotEmpty()) put("lang", lang) })
        }
        val f = found ?: return menu.show("Subtitles online", listOf(PlayerMenu.Row("", "Searching…"))) { subMenu() }
        val langs = f.optJSONArray("langs") ?: JSONArray(); val now = f.optString("lang")
        val pairs = (0 until langs.length()).map { langs.getJSONArray(it).let { p -> p.getString(0) to p.getString(1) } }
        val l = ArrayList<PlayerMenu.Row>()
        l.add(PlayerMenu.Row("Language", pairs.firstOrNull { it.first == now }?.second ?: now) {
            menuAt = "lang"
            menu.show("Language", pairs.map { (c, n) -> PlayerMenu.Row(n, on = c == now) { findMenu(true, c) } }) { findMenu() }
        })
        f.optString("error").takeIf { it.isNotEmpty() }?.let { l.add(PlayerMenu.Row("", it)) }
        val a = f.optJSONArray("items") ?: JSONArray()
        if (a.length() == 0 && !f.has("error")) l.add(PlayerMenu.Row("", "Nothing found in this language"))
        for (k in 0 until a.length()) {
            val x = a.getJSONObject(k)
            val about = listOfNotNull("made for this file".takeIf { x.optBoolean("exact") }, "${x.optInt("downloads")} downloads", "with sounds described".takeIf { x.optBoolean("hearing") }, "translated by a machine".takeIf { x.optBoolean("machine") })
            l.add(PlayerMenu.Row(x.optString("name"), about.joinToString(" · ")) {
                tell("subget", JSONObject().put("id", i.id).put("file", x.getLong("file")).put("name", (pairs.firstOrNull { it.first == now }?.second ?: now) + " · " + x.optString("name")))
                f.remove("error"); menu.show("Subtitles online", listOf(PlayerMenu.Row("", "Downloading…"))) { findMenu() }
            })
        }
        menu.show("Subtitles online", l, if (a.length() > 0 && !f.has("error")) 1 else 0) { subMenu() }
    }

    // ---- the TV's own remote ----

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (menu.open && menu.key(e)) return true
        return super.dispatchKeyEvent(e)
    }

    override fun onKeyDown(k: Int, e: KeyEvent): Boolean {
        repeats = e.repeatCount
        val jump = when { repeats > 25 -> 60_000L; repeats > 8 -> 30_000L; else -> 10_000L }
        when (k) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> if (repeats == 0) act("toggle", 0)
            KeyEvent.KEYCODE_MEDIA_PLAY -> act("play", 0)
            KeyEvent.KEYCODE_MEDIA_PAUSE -> act("pause", 0)
            KeyEvent.KEYCODE_MEDIA_STOP -> act("stop", 0)
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP -> if (repeats == 0) act("next", 0)
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN -> if (repeats == 0) act("prev", 0)
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> act("skip", -jump)
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> act("skip", jump)
            KeyEvent.KEYCODE_MENU -> if (repeats == 0) mainMenu()
            KeyEvent.KEYCODE_CAPTIONS -> if (repeats == 0) subMenu()
            // Live TV: up and down change the channel. Otherwise down opens the menu and up shows the time.
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> if (item?.live == true) { if (repeats == 0) tell("step", JSONObject().put("d", if (k == KeyEvent.KEYCODE_DPAD_UP) 1 else -1)) }
                else if (k == KeyEvent.KEYCODE_DPAD_DOWN) { if (repeats == 0) mainMenu() } else show(state)
            else -> return super.onKeyDown(k, e)
        }
        return true
    }

    override fun onStop() { super.onStop(); if (!isChangingConfigurations) finish() }

    private var said = false
    override fun finish() {
        if (!said) { said = true; tell("bye", JSONObject().put("id", item?.id ?: "").put("time", time)) }
        super.finish()
    }

    override fun onDestroy() {
        gen++
        main.removeCallbacksAndMessages(null)
        if (!said) { said = true; tell("bye") }
        alive--
        runCatching { unbindService(link) }
        val p = player; val v = vlc
        player = null
        // Ending the process gives all of the video engine's memory back to this small TV.
        work.execute { runCatching { p?.setEventListener(null); p?.stop(); p?.release(); v?.release() }; Handler(Looper.getMainLooper()).post { if (alive == 0) Process.killProcess(Process.myPid()) } }
        net.shutdown()
        super.onDestroy()
    }

    private companion object {
        var alive = 0
        /** Added subtitle files are told apart from the video's own tracks by these numbers. */
        const val ADDED = 1000
    }
}
