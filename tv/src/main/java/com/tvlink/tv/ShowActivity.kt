package com.tvlink.tv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.content.res.ColorStateList
import android.graphics.Outline
import android.text.TextUtils
import android.view.ViewOutlineProvider
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Shows the slideshow's photos one after another, fading from one to the next; or, for music on its own, what is playing. See [Show]. */
class ShowActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val net = Executors.newSingleThreadExecutor()
    private lateinit var back: ImageView
    private lateinit var front: ImageView
    private lateinit var note: TextView
    private lateinit var badge: TextView
    private lateinit var hint: TextView
    private var shownIndex = -1
    private var shownPath = ""
    private var gen = 0
    private var song = ""
    private var paused = false
    @Volatile private var ahead: Pair<String, Bitmap>? = null // the next photo, fetched while this one shows
    private lateinit var root: FrameLayout
    // Music on its own
    private lateinit var panel: LinearLayout
    private lateinit var cover: ImageView
    private lateinit var title: TextView
    private lateinit var artist: TextView
    private lateinit var bar: ProgressBar
    private lateinit var times: TextView
    private lateinit var upNext: TextView
    private var coverPath = ""
    private var mode = ""

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        @Suppress("DEPRECATION")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_FULLSCREEN)
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        back = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        front = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        fun label() = TextView(this).apply {
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); setPadding(dp(18), dp(10), dp(18), dp(10))
            background = GradientDrawable().apply { setColor(0xA0000000.toInt()); cornerRadius = dp(10).toFloat() }
            visibility = View.GONE
        }
        note = label(); badge = label().apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f) }; hint = label()
        root.addView(back, FrameLayout.LayoutParams(-1, -1)); root.addView(front, FrameLayout.LayoutParams(-1, -1))
        root.addView(note, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(40), 0, 0, dp(36)) })
        root.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(32), dp(40), 0) })
        root.addView(hint, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { setMargins(0, dp(32), 0, 0) })
        buildPanel()
        setContentView(root)
        Show.screen = { main.post { update() } }
        update()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun update() {
        if (isFinishing || isDestroyed) return
        if (!Show.on) { finish(); return }
        val s = Show.snapshot
        val m = if (Show.musicOnly) "music" else "photos"
        if (m != mode) {
            mode = m
            val music = m == "music"
            panel.visibility = if (music) View.VISIBLE else View.GONE
            front.visibility = if (music) View.GONE else View.VISIBLE; back.visibility = front.visibility
            if (music) { gen++; main.removeCallbacks(advance); front.setImageDrawable(null); back.setImageDrawable(null); shownIndex = -1; shownPath = ""; ahead = null; note.visibility = View.GONE }
            else { coverPath = ""; root.setBackgroundColor(Color.BLACK) }
            paused = false; badge.visibility = View.GONE; song = ""
            hint.text = if (music) "◀ ▶ songs   ·   OK pause   ·   ▲ ▼ jump 10 seconds   ·   Back to stop"
                else "◀ ▶ photos   ·   OK pause   ·   ▲ next song   ·   ▼ where am I   ·   Back to stop"
            hint.visibility = View.VISIBLE; main.removeCallbacks(hideHint); main.postDelayed(hideHint, 8000)
        }
        if (m == "music") { showSong(s); return }
        val t = s.optString("song")
        if (t.isNotEmpty() && t != song) { song = t; say("♪  $t", 6000) }
        if (s.optBoolean("paused") != paused) {
            paused = s.optBoolean("paused")
            badge.text = "❚❚  Paused"; badge.visibility = if (paused) View.VISIBLE else View.GONE
            main.removeCallbacks(advance); if (!paused && shownIndex >= 0) main.postDelayed(advance, Show.secs * 1000L)
        }
        if (Show.index != shownIndex || Show.photos.getOrNull(Show.index) != shownPath) load(Show.index)
    }

    private val hideNote = Runnable { note.visibility = View.GONE }
    private val hideHint = Runnable { hint.visibility = View.GONE }
    private fun say(s: String, ms: Long) { note.text = s; note.visibility = View.VISIBLE; main.removeCallbacks(hideNote); main.postDelayed(hideNote, ms) }

    private val advance = Runnable { if (Show.on && !paused) Show.step(1) }

    private fun load(i: Int) {
        val path = Show.photos.getOrNull(i) ?: return
        val g = ++gen
        main.removeCallbacks(advance)
        shownIndex = i; shownPath = path
        val ready = ahead?.takeIf { it.first == path }?.second
        if (ready != null) { ahead = null; show(ready, g); return }
        net.execute {
            val bm = fetch(path)
            main.post {
                if (g != gen || isDestroyed) { bm?.recycle(); return@post }
                if (bm != null) show(bm, g)
                else { say("Waiting for the phone…", 4000); main.postDelayed({ if (g == gen) { shownIndex = -1; update() } }, 3000) }
            }
        }
    }

    private fun show(bm: Bitmap, g: Int) {
        // The photo on top moves behind, and the new one fades in over it.
        val old = (back.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
        back.setImageDrawable(front.drawable); front.setImageBitmap(bm)
        front.alpha = 0f
        front.animate().alpha(1f).setDuration(900).withEndAction { if (g == gen) { back.setImageDrawable(null); old?.takeIf { it !== bm }?.recycle() } }.start()
        if (!paused) main.postDelayed(advance, Show.secs * 1000L)
        if (Show.photos.size > 1) {
            val next = Show.photos[(shownIndex + 1) % Show.photos.size]
            // Not recycled by hand when replaced: the screen may be taking it at that moment. Memory comes back by itself.
            net.execute { if (ahead?.first != next) { val n = fetch(next); if (n != null) ahead = next to n } }
        }
    }

    private fun buildPanel() {
        panel = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
        val box = FrameLayout(this).apply {
            background = GradientDrawable().apply { setColor(0x33FFFFFF); cornerRadius = dp(16).toFloat() }
            outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(16).toFloat()) } }
            clipToOutline = true
        }
        box.addView(TextView(this).apply { text = "♪"; setTextColor(0x88FFFFFF.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 110f); gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
        cover = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        box.addView(cover, FrameLayout.LayoutParams(-1, -1))
        panel.addView(box, LinearLayout.LayoutParams(dp(300), dp(300)))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(48), 0, 0, 0) }
        fun text(sp: Float, color: Int, lines: Int) = TextView(this).apply {
            setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); maxLines = lines; ellipsize = TextUtils.TruncateAt.END
        }
        title = text(34f, Color.WHITE, 2).apply { paint.isFakeBoldText = true }
        artist = text(22f, 0xCCFFFFFF.toInt(), 1)
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000; progressTintList = ColorStateList.valueOf(Color.WHITE); progressBackgroundTintList = ColorStateList.valueOf(0x55FFFFFF)
        }
        times = text(16f, 0xB3FFFFFF.toInt(), 1)
        upNext = text(16f, 0x99FFFFFF.toInt(), 1)
        col.addView(title); col.addView(artist, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        col.addView(bar, LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(36) })
        col.addView(times, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        col.addView(upNext, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(28) })
        panel.addView(col, LinearLayout.LayoutParams(dp(480), -2))
        root.addView(panel, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        main.postDelayed(drift, 60_000)
    }

    // Moves the music screen a little each minute, so no picture stays still on the panel for hours.
    private val drift = object : Runnable {
        override fun run() {
            val r = java.util.Random(); panel.animate().translationX((r.nextInt(81) - 40) * resources.displayMetrics.density)
                .translationY((r.nextInt(49) - 24) * resources.displayMetrics.density).setDuration(3000).start()
            main.postDelayed(this, 60_000)
        }
    }

    private fun clock(ms: Long): String { val t = ms / 1000; return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%d:%02d".format(t / 60, t % 60) }

    private fun showSong(s: org.json.JSONObject) {
        val t = s.optString("song"); val n = s.optInt("songs"); val i = s.optInt("songIndex")
        title.text = t.ifEmpty { "Music" }
        artist.text = when { s.optBoolean("lost") -> "The phone cannot be reached. Open TV Link on the phone."; s.optBoolean("loading") -> "Loading…"; else -> s.optString("artist") }
        val pos = s.optLong("pos"); val dur = s.optLong("dur")
        bar.progress = if (dur > 0) (pos * 1000 / dur).toInt().coerceIn(0, 1000) else 0
        times.text = if (dur > 0) "${clock(pos)}  /  ${clock(dur)}" else ""
        upNext.text = listOfNotNull(if (n > 1) "Song ${i + 1} of $n" else null, s.optString("next").takeIf { it.isNotEmpty() }?.let { "Next: $it" }).joinToString("   ·   ")
        val p = s.optBoolean("paused")
        if (p != paused) { paused = p; badge.text = "❚❚  Paused"; badge.visibility = if (p) View.VISIBLE else View.GONE }
        val c = Show.current()?.cover ?: ""
        if (c != coverPath) {
            coverPath = c; cover.setImageDrawable(null); root.setBackgroundColor(0xFF15151C.toInt())
            if (c.isNotEmpty()) net.execute {
                val bm = fetch(c, quiet = true)
                main.post {
                    if (c != coverPath || isDestroyed) return@post
                    if (bm != null) { cover.setImageBitmap(bm); root.setBackgroundColor(shade(bm)) }
                }
            }
        }
    }

    /** A dark colour from the cover, for behind it. */
    private fun shade(bm: Bitmap): Int {
        val px = Bitmap.createScaledBitmap(bm, 1, 1, true).getPixel(0, 0)
        return Color.rgb(Color.red(px) * 30 / 100, Color.green(px) * 30 / 100, Color.blue(px) * 30 / 100)
    }

    /** One photo from the phone, or null when the phone cannot be reached. Tries twice. */
    private fun fetch(path: String, quiet: Boolean = false): Bitmap? {
        repeat(if (quiet) 1 else 2) {
            val u = Show.url(path) ?: return null
            runCatching {
                val c = URL(u).openConnection() as HttpURLConnection
                try {
                    c.connectTimeout = 5000; c.readTimeout = 15_000
                    if (c.responseCode != 200) { if (quiet) return null; throw IOException("photo ${c.responseCode}") }
                    val bytes = c.inputStream.use { i ->
                        val out = ByteArrayOutputStream(); val b = ByteArray(32_768)
                        while (true) { val n = i.read(b); if (n < 0) break; out.write(b, 0, n); if (out.size() > 20_000_000) throw IOException("photo too big") }
                        out.toByteArray()
                    }
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                    // The phone sends screen-sized photos; anything larger is shrunk here so it fits in memory.
                    var k = 1; while (o.outWidth / (k * 2) >= 1920 || o.outHeight / (k * 2) >= 1080) k *= 2
                    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = k })
                } finally { c.disconnect() }
            }.onFailure { if (!quiet) Log.add("photo not loaded: $it") }
        }
        return null
    }

    override fun onKeyDown(k: Int, e: KeyEvent): Boolean {
        if (Show.musicOnly) when (k) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { Show.control("skip", 10_000); return true }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MEDIA_REWIND -> { Show.control("skip", -10_000); return true }
        }
        when (k) {
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_NEXT -> Show.control("next")
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> Show.control("prev")
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> Show.control("toggle")
            KeyEvent.KEYCODE_DPAD_UP -> { Show.control("song"); if (Show.snapshot.optInt("songs") == 0) say("No music with this slideshow", 3000) }
            KeyEvent.KEYCODE_DPAD_DOWN -> say("${Show.index + 1} of ${Show.photos.size}" + if (song.isNotEmpty()) "   ·   ♪  $song" else "", 4000)
            KeyEvent.KEYCODE_BACK -> { Show.control("stop"); finish() }
            else -> return super.onKeyDown(k, e)
        }
        return true
    }

    // Leaving the slideshow (Home, another app) ends it, music too.
    override fun onStop() { super.onStop(); if (!isChangingConfigurations) { Show.stop(); finish() } }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
        Show.screen = null
        net.shutdownNow()
        ahead = null
    }
}
