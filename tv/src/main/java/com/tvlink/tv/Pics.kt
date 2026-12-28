package com.tvlink.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Posters for the TV's own screens. Little is kept in memory; the files stay in the cache folder for the next time. */
object Pics {
    private const val FILES = 500
    private val main = Handler(Looper.getMainLooper())
    private val memory = object : LruCache<String, Bitmap>(9_000_000) { override fun sizeOf(k: String, b: Bitmap) = b.byteCount }
    // The picture asked for last comes first: that is what is on the screen now.
    private val line = object : LinkedBlockingDeque<Runnable>() { override fun offer(r: Runnable) = offerFirst(r) }
    private val pool = ThreadPoolExecutor(3, 3, 20, TimeUnit.SECONDS, line).apply { allowCoreThreadTimeOut(true) }

    /** Shows the picture in [v] when it is there and [v] still wants it. */
    fun show(v: ImageView, url: String, width: Int) {
        if (v.tag == url && v.drawable != null) return
        v.tag = url
        val b = if (url.isEmpty()) null else memory.get(url)
        v.setImageBitmap(b)
        if (b != null || !(url.startsWith("http") || url.startsWith("/pic/"))) return
        val c = v.context.applicationContext
        pool.execute {
            if (v.tag != url) return@execute // scrolled past
            val p = memory.get(url) ?: runCatching { load(c, url, width) }.getOrNull() ?: return@execute
            memory.put(url, p)
            main.post { if (v.tag == url) v.setImageBitmap(p) }
        }
    }

    fun forget() = memory.evictAll()

    private const val LARGE = 800
    private const val SMALL = 400
    private val shrinking = Any() // one at a time: a large picture needs a lot of memory for a moment

    /** The picture as a file, downloaded when it is not there yet. [url] may be one of our own small ones (see [Circle.picture]). */
    fun file(c: Context, url: String): File? {
        val dir = File(c.cacheDir, "pics").apply { mkdirs() }
        val f = File(dir, MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) })
        if (!f.exists()) {
            val con = URL(if (url.startsWith("/pic/")) Circle.picture(url) ?: return null else url).openConnection() as HttpURLConnection
            try {
                con.connectTimeout = 8000; con.readTimeout = 12_000
                if (con.responseCode != 200) return null
                val tmp = File(dir, f.name + "." + Thread.currentThread().id)
                con.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                if (tmp.length() > 16_000_000 || !small(tmp) || !tmp.renameTo(f)) { tmp.delete(); return null }
            } finally { con.disconnect() }
            dir.listFiles()?.takeIf { it.size > FILES }?.sortedBy { it.lastModified() }?.take(FILES / 4)?.forEach { it.delete() }
        }
        return f
    }

    /** Makes a much too large picture small, in its own file. False when it is no picture. */
    private fun small(f: File): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0) return false
        if (o.outWidth <= LARGE) return f.length() < 3_000_000
        synchronized(shrinking) {
            var s = 1; while (o.outWidth / (s * 2) >= SMALL) s *= 2
            val b = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.RGB_565 }) ?: return false
            val t = Bitmap.createScaledBitmap(b, SMALL, maxOf(1, b.height * SMALL / b.width), true)
            f.outputStream().use { t.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            if (t !== b) t.recycle(); b.recycle()
        }
        return true
    }

    private fun load(c: Context, url: String, width: Int): Bitmap? {
        val f = file(c, url) ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0) { f.delete(); return null }
        var s = 1; while (o.outWidth / (s * 2) >= width) s *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.RGB_565 })
    }
}
