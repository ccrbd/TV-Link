package com.tvlink.tv

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.json.JSONObject

/**
 * Plays one YouTube or Facebook video in the site's own embedded player, and answers the main process like
 * [PlayerActivity] does, so the queue, the phone and saved places work the same. In a process of its own (":clip").
 *
 * Made for children: keys and touches never reach the web page, the page cannot go anywhere else, and when the video
 * ends this closes or the next one of the queue comes, before the site can offer others.
 */
class ClipActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val inbox = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(m: Message) { if (!isDestroyed) told(JSONObject(m.data.getString("j") ?: return)) }
    })
    private val link = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName, b: IBinder) { hub = Messenger(b); tell("hello", JSONObject().put("id", id).put("clip", true)) }
        override fun onServiceDisconnected(n: ComponentName) { hub = null }
    }
    private var hub: Messenger? = null
    private var web: WebView? = null
    private lateinit var root: FrameLayout
    private lateinit var panel: LinearLayout
    private lateinit var title: TextView
    private lateinit var times: TextView
    private lateinit var bar: ProgressBar
    private lateinit var notice: TextView

    private var id = ""
    private var name = ""
    private var next = ""
    private var key = ""
    private var gen = 0 // what an earlier page says is ignored
    private var state = "opening"
    private var msg = ""
    private var time = 0L
    private var length = 0L
    private var target = -1L // where a seek is going
    private var opened = 0L
    private var heard = false
    private var savedAt = 0L

    private fun now() = SystemClock.elapsedRealtime()
    private fun tell(m: String, o: JSONObject = JSONObject()) { hub?.post(o.put("m", m).put("pid", Process.myPid()), inbox) }
    private fun log(s: String) = tell("log", JSONObject().put("text", s))

    private val hide = Runnable { if (state == "playing") panel.visibility = View.GONE }
    private val seek = Runnable { if (target >= 0) { js("seek", target / 1000.0); main.postDelayed(seekDone, 1500) } }
    private val seekDone = Runnable { target = -1 }
    private val skipOn = Runnable { tell("step", JSONObject().put("d", 1)) }
    private val tick = object : Runnable {
        override fun run() {
            if (id.isNotEmpty() && state == "opening" && !heard && now() - opened > 40_000) fail(if (site() == "Facebook") "Facebook does not show this video here; it may be private" else "YouTube does not answer")
            if (state == "playing" && now() - savedAt > 15_000) { savedAt = now(); publish(); tell("save") }
            publish(); main.postDelayed(this, 1000)
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        @Suppress("DEPRECATION")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_FULLSCREEN or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); overlay(this) }
        setContentView(root)
        alive++
        bindService(Intent(this, PlayerHub::class.java), link, Context.BIND_AUTO_CREATE)
        tick.run()
    }

    private fun told(o: JSONObject) {
        when (o.getString("c")) {
            "load" -> {
                id = o.getString("id"); name = o.getString("title"); next = o.optString("next"); key = o.optString("clip"); length = o.getLong("ms"); time = o.getLong("pos"); msg = ""
                open(o.getString("url"))
            }
            "act" -> act(o.getString("a"), o.getLong("v"))
            "say" -> { notice.text = o.getString("text"); notice.visibility = View.VISIBLE; main.postDelayed({ if (state == "playing") notice.visibility = View.GONE }, 2500) }
            "title" -> { name = o.getString("title"); refresh() }
            "next" -> next = o.getString("title")
        }
    }

    private fun site() = if (key.startsWith("yt:")) "YouTube" else "Facebook"

    @SuppressLint("SetJavaScriptEnabled")
    private fun open(url: String) {
        val g = ++gen
        main.removeCallbacks(skipOn); main.removeCallbacks(seek); target = -1
        state = "opening"; opened = now(); heard = false; show()
        val r = Clip.of(url) ?: return fail("This is not a YouTube or Facebook video")
        if (time == 0L) time = r.at
        val from = time
        // A new page view for each video: nothing of the last one stays.
        web?.let { root.removeView(it); it.destroy() }
        val w = WebView(this).apply {
            setBackgroundColor(Color.BLACK); isFocusable = false; isFocusableInTouchMode = false
            settings.javaScriptEnabled = true; settings.domStorageEnabled = true; settings.mediaPlaybackRequiresUserGesture = false
            settings.userAgentString = settings.userAgentString.replace("; wv", "")
            addJavascriptInterface(Bridge(), "TVLink")
            webViewClient = object : WebViewClient() {
                /** The page stays where it is; only the players inside it load their own things. */
                override fun shouldOverrideUrlLoading(v: WebView, q: WebResourceRequest) = q.isForMainFrame || q.url.scheme?.lowercase() !in setOf("http", "https")
            }
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        root.addView(w, 0, FrameLayout.LayoutParams(-1, -1)); web = w
        WebView.getCurrentWebViewPackage()?.let { log("${site()} video in web engine ${it.packageName} ${it.versionName}") }
        val agent = w.settings.userAgentString
        Thread {
            val u = Clip.real(r, agent)
            val data = JSONObject().put("g", g).put("site", r.site).put("id", r.id).put("url", u).put("at", from).toString().replace("<", "\\u003c")
            val html = (Content.text(this, "web/clip.html") ?: "").replace("/*DATA*/{}", data)
            // YouTube asks apps to say who they are this way.
            main.post { if (g == gen && !isDestroyed) w.loadDataWithBaseURL("https://$packageName/", html, "text/html", "utf-8", null) }
        }.start()
    }

    private inner class Bridge {
        /** The sites' own frames could call this too; all it can do is say how this video goes. */
        @android.webkit.JavascriptInterface fun say(s: String) { val o = runCatching { JSONObject(s) }.getOrNull() ?: return; main.post { if (!isDestroyed && o.optInt("g") == gen) heard(o) } }
    }

    private fun heard(o: JSONObject) {
        if (o.has("log")) return log("clip page: ${o.optString("log").take(200)}")
        if (o.has("error")) return fail(when (o.optString("error")) {
            "2", "100" -> "This video is private or no longer there"
            "101", "150" -> "YouTube does not let this video play here: it was removed, or its owner does not allow it"
            "net" -> "${site()} cannot be reached"
            "fb" -> "Facebook does not show this video to everybody"
            else -> "${site()} cannot play this video here (${o.optString("error").take(20)})"
        })
        if (state == "error") return
        val s = o.optString("state")
        if (s == "ended") { gen++; state = "opening"; publish(); tell("ended"); return }
        if (s !in setOf("opening", "playing", "paused", "buffering")) return
        if (!heard && s == "playing") { heard = true; log("${site()} video plays after ${(now() - opened) / 1000.0}s") }
        if (s != "opening") {
            length = (o.optDouble("length", 0.0) * 1000).toLong().coerceAtLeast(0)
            if (target < 0) time = (o.optDouble("time", 0.0) * 1000).toLong().coerceAtLeast(0)
        }
        if (s != state) { state = s; show(); publish() } else refresh()
    }

    private fun fail(why: String) {
        log("${site()} video: $why"); state = "error"; msg = why; show(); publish()
        if (next.isNotEmpty()) main.postDelayed(skipOn, 5000)
    }

    private fun js(a: String, v: Double = 0.0) { web?.evaluateJavascript("told('$a',$v)", null) }

    private fun act(a: String, v: Long) {
        when (a) {
            "stop" -> return finish()
            "next" -> return tell("step", JSONObject().put("d", 1))
            "prev" -> return if (time > 10_000) go(0) else tell("step", JSONObject().put("d", -1))
            "toggle" -> js(if (state == "playing" || state == "buffering") "pause" else "play")
            "play" -> js("play")
            "pause" -> js("pause")
            "seek" -> go(v)
            "skip" -> go((if (target >= 0) target else time) + v)
        }
        show()
    }

    private fun go(t: Long) {
        if (length <= 0) return
        target = t.coerceIn(0, (length - 2000).coerceAtLeast(0)); time = target
        main.removeCallbacks(seekDone); main.removeCallbacks(seek); main.postDelayed(seek, 350)
        show(); publish()
    }

    private fun publish() {
        if (isFinishing || isDestroyed) return
        tell("state", JSONObject().put("fine", state == "playing" && heard).put("s", JSONObject().put("state", state).put("id", id).put("title", name).put("time", time).put("length", length).put("clip", true)
            .put("msg", if (state == "error") msg else "")))
    }

    // ---- what is drawn over the video ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun label(size: Float) = TextView(this).apply { textSize = size; setTextColor(Color.WHITE); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }

    private fun overlay(root: FrameLayout) {
        title = label(24f); times = label(18f)
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(48), dp(64), dp(48), dp(36))
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xE6000000.toInt(), 0x00000000))
            addView(title); addView(bar, LinearLayout.LayoutParams(-1, dp(18)).apply { topMargin = dp(8) }); addView(times)
        }
        notice = label(22f).apply { gravity = Gravity.CENTER; setPadding(dp(28), dp(18), dp(28), dp(18)); background = GradientDrawable().apply { setColor(0xCC0C181A.toInt()); cornerRadius = dp(14).toFloat() } }
        root.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        root.addView(notice, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    }

    private fun show() {
        panel.visibility = View.VISIBLE
        notice.text = when (state) { "opening" -> "Starting…"; "error" -> msg; else -> "" }
        notice.visibility = if (notice.text.isEmpty()) View.GONE else View.VISIBLE
        main.removeCallbacks(hide); if (state == "playing") main.postDelayed(hide, 4000)
        refresh()
    }

    private fun refresh() {
        title.text = name
        bar.progress = if (length > 0) (time * 1000 / length).toInt() else 0
        times.text = (if (state == "paused") "Paused   " else "") + if (length > 0) "${clock(time)} / ${clock(length)}" else ""
    }
    private fun clock(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

    // ---- the TV's own remote; nothing reaches the page ----

    override fun dispatchTouchEvent(e: MotionEvent): Boolean { if (e.action == MotionEvent.ACTION_DOWN) show(); return true }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val jump = when { e.repeatCount > 25 -> 60_000L; e.repeatCount > 8 -> 30_000L; else -> 10_000L }
        val a: Pair<String, Long> = when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> "toggle" to 0L
            KeyEvent.KEYCODE_MEDIA_PLAY -> "play" to 0L
            KeyEvent.KEYCODE_MEDIA_PAUSE -> "pause" to 0L
            KeyEvent.KEYCODE_MEDIA_STOP -> "stop" to 0L
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP -> "next" to 0L
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN -> "prev" to 0L
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> "skip" to -jump
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "skip" to jump
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_SEARCH -> "show" to 0L
            else -> return super.dispatchKeyEvent(e) // Back, volume
        }
        if (e.action == KeyEvent.ACTION_DOWN && (a.first == "skip" || e.repeatCount == 0)) act(a.first, a.second)
        return true
    }

    override fun onPause() { super.onPause(); web?.onPause() }
    override fun onResume() { super.onResume(); web?.onResume() }
    override fun onStop() { super.onStop(); if (!isChangingConfigurations) finish() }

    private var said = false
    override fun finish() {
        if (!said) { said = true; tell("bye", JSONObject().put("id", id).put("time", time)) }
        super.finish()
    }

    override fun onDestroy() {
        gen++; main.removeCallbacksAndMessages(null)
        if (!said) { said = true; tell("bye") }
        alive--
        runCatching { unbindService(link) }
        runCatching { root.removeAllViews(); web?.destroy() }
        super.onDestroy()
        // The whole web engine goes, so its memory is free again.
        if (alive == 0) Process.killProcess(Process.myPid())
    }

    private companion object { var alive = 0 }
}
