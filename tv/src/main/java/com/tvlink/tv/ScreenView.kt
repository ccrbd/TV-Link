package com.tvlink.tv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.WindowManager
import java.io.ByteArrayOutputStream

/**
 * A small picture of what is on the TV, for a paired device. Capturing stops by itself
 * shortly after nobody is looking, because this TV has little memory.
 */
object ScreenView {
    private const val WIDTH = 854
    private const val IDLE_MS = 15_000L
    private val thread = HandlerThread("screen").apply { start() }
    private val handler = Handler(thread.looper)
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var held: Image? = null
    private var full: Bitmap? = null
    private var small: Bitmap? = null
    private var lastAsked = 0L
    private var screen = Point()

    val allowed @Synchronized get() = projection != null

    private val idle = object : Runnable {
        override fun run() {
            synchronized(ScreenView) {
                if (display == null) return
                if (SystemClock.elapsedRealtime() - lastAsked > IDLE_MS) pause() else handler.postDelayed(this, 5000)
            }
        }
    }

    @Synchronized fun allow(c: Context, result: Int, data: Intent) {
        stop()
        projection = c.getSystemService(MediaProjectionManager::class.java).getMediaProjection(result, data)
        projection?.registerCallback(object : MediaProjection.Callback() { override fun onStop() = stop() }, handler)
        Log.add("screen view allowed")
        ControlServer.stateChanged()
    }

    /** Asks on the TV. With "Don't show again" ticked before, Android approves without a question. */
    fun ask(c: Context): String {
        if (allowed) return ""
        c.startActivity(Intent(c, ScreenAskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "Allow the screen view on the TV"
    }

    /** JPEG of the latest frame, or null when there is none yet. */
    @Synchronized fun jpeg(c: Context): ByteArray? {
        val p = projection ?: return null
        lastAsked = SystemClock.elapsedRealtime()
        if (display != null && size(c) != screen) pause() // apps can change the display size
        if (display == null) begin(c, p)
        held?.let { shrink(it); it.close(); held = null }
        val b = small ?: return null
        return ByteArrayOutputStream(60_000).also { b.compress(Bitmap.CompressFormat.JPEG, 55, it) }.toByteArray()
    }

    private fun size(c: Context) = Point().also { @Suppress("DEPRECATION") c.getSystemService(WindowManager::class.java).defaultDisplay.getRealSize(it) }

    /**
     * Captures at the full display size and shrinks here. When asked for a smaller picture, this TV often
     * skips the shrinking and sends the top left corner at full size instead.
     */
    private fun begin(c: Context, p: MediaProjection) {
        val s = size(c); screen = s
        val r = ImageReader.newInstance(s.x, s.y, PixelFormat.RGBA_8888, 3)
        // Only hold the newest frame. Copying 8 MB for each one would be wasted work between requests.
        r.setOnImageAvailableListener({ rd ->
            synchronized(ScreenView) {
                if (rd !== reader) return@synchronized
                val img = runCatching { rd.acquireLatestImage() }.getOrNull() ?: return@synchronized
                held?.close(); held = img
            }
        }, handler)
        reader = r
        display = p.createVirtualDisplay("tvlink", s.x, s.y, 160, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler)
        handler.postDelayed(idle, 5000)
    }

    private fun shrink(img: Image) {
        val pl = img.planes[0]; val rowPx = pl.rowStride / pl.pixelStride // rows can be padded
        val f = full?.takeIf { it.width == rowPx && it.height == img.height } ?: Bitmap.createBitmap(rowPx, img.height, Bitmap.Config.ARGB_8888).also { full = it }
        f.copyPixelsFromBuffer(pl.buffer)
        val h = WIDTH * img.height / img.width
        val out = small?.takeIf { it.height == h } ?: Bitmap.createBitmap(WIDTH, h, Bitmap.Config.ARGB_8888).also { small = it }
        Canvas(out).drawBitmap(f, Rect(0, 0, img.width, img.height), Rect(0, 0, WIDTH, h), Paint(Paint.FILTER_BITMAP_FLAG))
    }

    @Synchronized private fun pause() {
        handler.removeCallbacks(idle)
        display?.release(); display = null
        held?.close(); held = null
        reader?.close(); reader = null
        full = null; small = null
    }

    @Synchronized fun stop() {
        pause()
        val p = projection ?: return
        projection = null
        runCatching { p.stop() }
        Log.add("screen view stopped")
        ControlServer.stateChanged()
    }
}

/** Invisible screen that only shows Android's own permission question. */
class ScreenAskActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (b == null) runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 1)
        }.onFailure { Log.add("this TV has no screen capture: $it"); finish() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        if (res == RESULT_OK && data != null) ScreenView.allow(applicationContext, res, data) else Log.add("screen view refused")
        finish()
    }
}
