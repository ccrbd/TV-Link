package com.tvlink.tv

import android.app.Activity
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

/**
 * Shows a phone's screen as it comes, through a TextureView: this TV's fast video path ignores the size it is
 * given, which would stretch a phone held upright. See [Cast].
 */
class CastActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var tex: TextureView
    private lateinit var label: TextView
    private var surface: Surface? = null
    @Volatile private var running = false
    private var worker: Thread? = null
    private var shownW = 0
    private var shownH = 0

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        @Suppress("DEPRECATION")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_FULLSCREEN)
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        tex = TextureView(this)
        label = TextView(this).apply {
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); setPadding(dp(18), dp(10), dp(18), dp(10))
            background = GradientDrawable().apply { setColor(0xA0000000.toInt()); cornerRadius = dp(10).toFloat() }
        }
        root.addView(tex, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        root.addView(label, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(28) })
        setContentView(root)
        say("Showing ${Cast.from}'s screen   ·   Back to stop", 6000)
        tex.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { surface = Surface(st); begin() }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { end(); surface?.release(); surface = null; return true }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fit() }
        Cast.screen = { main.post { if (!Cast.on) finish() else fit() } }
        main.postDelayed(watch, 1000)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val hide = Runnable { label.visibility = View.GONE }
    private fun say(s: String, ms: Long) { label.text = s; label.visibility = View.VISIBLE; main.removeCallbacks(hide); if (ms > 0) main.postDelayed(hide, ms) }

    /** The picture as big as fits, in its own shape. */
    private fun fit() {
        val w = Cast.width; val h = Cast.height
        if (w <= 0 || h <= 0 || root.width == 0) return
        val k = minOf(root.width.toDouble() / w, root.height.toDouble() / h)
        val vw = (w * k).toInt(); val vh = (h * k).toInt()
        if (vw == shownW && vh == shownH) return
        shownW = vw; shownH = vh
        tex.layoutParams = FrameLayout.LayoutParams(vw, vh, Gravity.CENTER)
    }

    private var waitingSaid = false
    private val watch = object : Runnable {
        override fun run() {
            if (!Cast.on) { finish(); return }
            val quiet = System.currentTimeMillis() - Cast.lastPicture > 4000
            if (quiet && !waitingSaid) { waitingSaid = true; say("Waiting for ${Cast.from}…", 0) }
            else if (!quiet && waitingSaid) { waitingSaid = false; label.visibility = View.GONE }
            main.postDelayed(this, 1000)
        }
    }

    private fun begin() {
        val s = surface ?: return
        running = true
        worker = Thread({ decode(s) }, "cast picture").apply { start() }
        Cast.key()
    }

    private fun end() { running = false; worker?.interrupt(); worker?.join(1500); worker = null }

    private fun decode(s: Surface) {
        var codec: MediaCodec? = null
        var needWhole = true
        val info = MediaCodec.BufferInfo()
        fun open(setup: ByteArray) {
            codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
            val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, maxOf(Cast.width, 16), maxOf(Cast.height, 16))
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
            val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            c.configure(f, s, null, 0); c.start()
            codec = c; needWhole = true
            feed(c, setup, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
        }
        try {
            Cast.setup?.let { open(it) }
            while (running && !Thread.currentThread().isInterrupted) {
                val b = Cast.pictures.poll(100, TimeUnit.MILLISECONDS)
                if (b != null) {
                    when (b[0].toInt()) {
                        1 -> open(b) // first setup, or the phone was turned: start again at the new shape
                        2 -> {
                            val c = codec ?: continue
                            val whole = b[1].toInt() and 1 != 0
                            if (needWhole && !whole) { Cast.skipped++; continue }
                            if (feed(c, b, 0)) needWhole = false else { needWhole = true; Cast.skipped++; Cast.key() }
                        }
                    }
                }
                val c = codec ?: continue
                while (true) {
                    val i = c.dequeueOutputBuffer(info, 0)
                    if (i >= 0) { c.releaseOutputBuffer(i, true); Cast.shown++ } else if (i == MediaCodec.INFO_TRY_AGAIN_LATER) break
                }
            }
        } catch (e: InterruptedException) {
        } catch (e: Exception) {
            Log.add("screen sharing picture stopped: $e")
            main.post { if (Cast.on) say("The TV could not show this picture", 0) }
        } finally {
            codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
        }
    }

    /** Hands one piece to the decoder. False when it had no room, so the piece was skipped. */
    private fun feed(c: MediaCodec, b: ByteArray, flags: Int): Boolean {
        val i = c.dequeueInputBuffer(40_000)
        if (i < 0) return false
        val buf: ByteBuffer = c.getInputBuffer(i) ?: return false
        buf.clear()
        val n = b.size - 10
        if (n > buf.capacity()) { c.queueInputBuffer(i, 0, 0, 0, 0); return false }
        buf.put(b, 10, n)
        val us = ByteBuffer.wrap(b, 2, 8).long
        c.queueInputBuffer(i, 0, n, us, flags)
        return true
    }

    override fun onKeyDown(k: Int, e: KeyEvent): Boolean {
        if (k == KeyEvent.KEYCODE_BACK) { Cast.stop(); finish(); return true }
        return super.onKeyDown(k, e)
    }

    // Leaving this screen (Home, another app) ends the sharing.
    override fun onStop() { super.onStop(); if (!isChangingConfigurations) { Cast.stop(); finish() } }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
        end()
        Log.add("screen sharing showed ${Cast.shown} pictures, skipped ${Cast.skipped}, sound pieces ${Cast.sounds}")
        Cast.screen = null
    }
}
