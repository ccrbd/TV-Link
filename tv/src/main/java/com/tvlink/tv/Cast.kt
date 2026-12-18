package com.tvlink.tv

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * A phone's screen shown live on the TV. The phone sends H.264 pictures and plain sound over its own connection;
 * [CastActivity] shows the pictures, the sound is played here. Each piece: 1 byte kind (1 video setup, 2 picture,
 * 3 sound), 1 byte flags (1 = whole picture), 8 bytes time (µs), data.
 */
object Cast {
    private val main = Handler(Looper.getMainLooper())
    @Volatile var on = false; private set
    @Volatile var from = ""; private set
    @Volatile var width = 0; private set
    @Volatile var height = 0; private set
    /** The video setup the decoder needs before any picture; kept for a screen that opens after it came. */
    @Volatile var setup: ByteArray? = null; private set
    /** Pictures waiting for the screen. Kept short: a late picture is worth less than a skipped one. */
    val pictures = LinkedBlockingQueue<ByteArray>(90)
    private val sound = LinkedBlockingQueue<ByteArray>(100)
    private var close: (() -> Unit)? = null
    private var owner: Any? = null
    private var askKey: (() -> Unit)? = null
    private var player: Thread? = null
    @Volatile var snapshot: JSONObject = JSONObject().put("on", false); private set
    @Volatile var onChange: () -> Unit = {}
    /** The screen, while it is open: told when the shape changes or sharing ends. */
    @Volatile var screen: (() -> Unit)? = null
    @Volatile var lastPicture = 0L; private set
    /** Counts for the log: pieces that came, pictures shown, skipped. */
    @Volatile var got = 0; @Volatile var shown = 0; @Volatile var skipped = 0; @Volatile var sounds = 0

    fun start(c: Context, who: Any, name: String, w: Int, h: Int, withSound: Boolean, closer: () -> Unit, key: () -> Unit) {
        main.post {
            if (on) close?.invoke() // another phone took over
            if (Playback.active) Playback.command(c, "stop", 0)
            if (Show.on) Show.stop()
            from = name; width = w; height = h; setup = null; pictures.clear(); sound.clear()
            close = closer; askKey = key; owner = who; on = true; got = 0; shown = 0; skipped = 0; sounds = 0; lastPicture = System.currentTimeMillis()
            Log.add("screen sharing from $name, ${w}x$h" + if (withSound) " with sound" else "")
            if (withSound) startSound()
            c.startActivity(Intent(c, CastActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            changed()
        }
    }

    fun format(w: Int, h: Int) { width = w; height = h; screen?.invoke() }

    /** One piece from the phone. */
    fun data(b: ByteArray) {
        if (!on || b.size < 10) return
        if (b[0].toInt() == 3) sounds++ else got++
        when (b[0].toInt()) {
            1 -> { setup = b; pictures.clear(); pictures.offer(b); screen?.invoke() }
            2 -> {
                lastPicture = System.currentTimeMillis()
                if (!pictures.offer(b)) { pictures.clear(); setup?.let { pictures.offer(it) }; key() } // fell behind: start again from a whole picture
            }
            3 -> if (!sound.offer(b)) { sound.clear(); sound.offer(b) }
        }
    }

    /** Asks the phone for a whole picture, for a screen that starts or fell behind. */
    fun key() { askKey?.invoke() }

    /** The phone's connection ended. */
    fun ended(who: Any) = main.post { if (on && owner === who) stop(fromPhone = true) }

    /** Ends sharing, from the TV (Back, a video starting) or because the phone stopped. */
    fun stop(fromPhone: Boolean = false) = run { main.post {
        if (!on) return@post
        on = false
        if (!fromPhone) close?.invoke()
        close = null; askKey = null; owner = null; setup = null; pictures.clear(); sound.clear()
        player?.interrupt(); player = null
        Log.add("screen sharing ended")
        screen?.invoke()
        changed()
    } }

    private fun startSound() {
        player?.interrupt()
        player = Thread {
            val min = AudioTrack.getMinBufferSize(48_000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val t = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(48_000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(min, 3840 * 4)).setTransferMode(AudioTrack.MODE_STREAM).build()
            try {
                t.play()
                while (!Thread.currentThread().isInterrupted && on) {
                    val b = sound.poll(500, TimeUnit.MILLISECONDS) ?: continue
                    // More than 0.3 s waiting means the sound would lag behind the picture: drop the oldest.
                    while (sound.size > 15) sound.poll()
                    t.write(b, 10, b.size - 10)
                }
            } catch (e: InterruptedException) {
            } catch (e: Exception) { Log.add("screen sharing sound stopped: $e") }
            finally { runCatching { t.stop() }; t.release() }
        }.apply { name = "cast sound"; start() }
    }

    private fun changed() {
        snapshot = JSONObject().put("on", on).put("from", from)
        onChange()
    }
}
