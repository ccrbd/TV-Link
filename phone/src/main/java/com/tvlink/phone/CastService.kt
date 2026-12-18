package com.tvlink.phone

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.view.Display
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What the screen sharing is doing, for the app's screens. */
data class CastState(val on: Boolean = false, val starting: Boolean = false, val sound: Boolean = false, val msg: String = "")

/**
 * Shows this phone's screen, and the sound of apps that allow it, on the TV. The screen is made into H.264 video here
 * and sent over its own connection; the TV shows each picture as soon as it comes. Over slow Wi-Fi pictures are
 * skipped, never queued up, so it stays live.
 *
 * Each binary message: 1 byte kind (1 video setup, 2 picture, 3 sound), 1 byte flags (1 = whole picture), 8 bytes time (µs), data.
 */
class CastService : Service() {
    companion object {
        val state = MutableStateFlow(CastState())
        fun start(c: Context, code: Int, data: Intent, sound: Boolean) {
            state.value = CastState(starting = true)
            c.startForegroundService(Intent(c, CastService::class.java).putExtra("code", code).putExtra("data", data).putExtra("sound", sound))
        }
        fun stop(c: Context) { c.startService(Intent(c, CastService::class.java).setAction("stop")) }
        private const val LONG_SIDE = 1280
        private const val UPRIGHT_TALL = 1088
        private const val MAX_QUEUED = 1_500_000L // bytes waiting to go out; more means the Wi-Fi is too slow just now
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var encoder: MediaCodec? = null
    private var ws: WebSocket? = null
    private var recorder: AudioRecord? = null
    private var audioThread: Thread? = null
    private val work = HandlerThread("cast").apply { start() }
    private val h = Handler(work.looper)
    @Volatile private var running = false
    @Volatile private var skipping = false
    private var size = 0 to 0
    private lateinit var cpu: PowerManager.WakeLock
    private lateinit var radio: WifiManager.WifiLock

    override fun onBind(i: Intent?) = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i?.action == "stop") { finish("") ; return START_NOT_STICKY }
        val data = (if (Build.VERSION.SDK_INT >= 33) i?.getParcelableExtra("data", Intent::class.java) else @Suppress("DEPRECATION") i?.getParcelableExtra("data")) ?: run { stopSelf(); return START_NOT_STICKY }
        val sound = i!!.getBooleanExtra("sound", false) && Build.VERSION.SDK_INT >= 29 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        // The notification has to be up, as a screen-sharing service, before the permission is used.
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("cast", "Screen sharing", NotificationManager.IMPORTANCE_LOW))
        val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or (if (sound) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0) else 0
        if (Build.VERSION.SDK_INT >= 29) startForeground(2, note(), type) else startForeground(2, note())
        cpu = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tvlink:cast").apply { setReferenceCounted(false); acquire(6 * 3600_000L) }
        @Suppress("DEPRECATION")
        radio = applicationContext.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "tvlink:cast").apply { setReferenceCounted(false); acquire() }
        val p = runCatching { getSystemService(MediaProjectionManager::class.java).getMediaProjection(i.getIntExtra("code", Activity.RESULT_CANCELED), data) }.getOrNull()
            ?: run { finish("The phone did not allow screen sharing"); return START_NOT_STICKY }
        projection = p
        p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { finish("") } }, h)
        running = true
        connect(sound)
        return START_NOT_STICKY
    }

    private fun note(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, CastService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "cast").setSmallIcon(R.drawable.note).setContentTitle("Showing this phone on ${Tv.noteName()}")
            .setContentIntent(open).setOngoing(true).addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "Stop", stop).build()).build()
    }

    private fun connect(sound: Boolean) {
        ws = Tv.castSocket(object : WebSocketListener() {
            override fun onOpen(w: WebSocket, r: Response) { h.post { if (running) begin(sound) } }
            override fun onMessage(w: WebSocket, text: String) {
                val m = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (m.optString("t")) {
                    "key" -> h.post { askKey() }
                    "res" -> m.optString("msg").takeIf { it.isNotEmpty() }?.let { h.post { finish(it) } }
                }
            }
            override fun onClosing(w: WebSocket, code: Int, reason: String) { android.util.Log.w("TVLink", "screen connection closing $code $reason"); w.close(1000, null); h.post { finish(if (code == 1000) "" else "The TV ended screen sharing") } }
            override fun onFailure(w: WebSocket, t: Throwable, r: Response?) { android.util.Log.w("TVLink", "screen connection failed", t); h.post { finish("The connection to the TV broke") } }
        }) ?: run { finish("Not connected to the TV"); return }
    }

    /** The phone's screen size, turned the way it is held now, made to fit the TV. */
    private fun fit(): Pair<Int, Int> {
        val d = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val m = android.util.DisplayMetrics(); @Suppress("DEPRECATION") d.getRealMetrics(m)
        // Wide: up to 1280 across. Upright: up to 1088 tall, which is all a 1080-line TV can show, and as tall as
        // many TV decoders accept.
        val upright = m.heightPixels > m.widthPixels
        val k = minOf(1.0, (if (upright) UPRIGHT_TALL else LONG_SIDE).toDouble() / maxOf(m.widthPixels, m.heightPixels))
        fun even16(v: Double) = maxOf(16, (v / 16).toInt() * 16)
        return even16(m.widthPixels * k) to even16(m.heightPixels * k)
    }

    private fun begin(sound: Boolean) {
        size = fit()
        val (w, hgt) = size
        sendJson(JSONObject().put("t", "cast").put("w", w).put("h", hgt).put("sound", sound))
        startEncoder()
        display = projection!!.createVirtualDisplay("TV Link", w, hgt, resources.displayMetrics.densityDpi * w / maxOf(1, realWidth()),
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, input, null, h)
        if (sound) startSound()
        state.value = CastState(on = true, sound = sound && recorder != null)
        // Turning the phone changes the shape: start the video again at the new shape.
        getSystemService(DisplayManager::class.java).registerDisplayListener(turned, h)
    }

    private fun realWidth(): Int { val m = android.util.DisplayMetrics(); @Suppress("DEPRECATION") getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(m); return m.widthPixels }

    private val turned = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) {
            if (id != Display.DEFAULT_DISPLAY || !running) return
            val now = fit(); if (now == size) return
            size = now
            val old = encoder; val oldInput = startEncoder()
            display?.resize(now.first, now.second, resources.displayMetrics.densityDpi * now.first / maxOf(1, realWidth()))
            display?.surface = input
            old?.let { runCatching { it.stop() }; runCatching { it.release() } }
            oldInput?.release()
        }
    }

    private var input: Surface? = null

    /** A new encoder for [size]; returns the old encoder's picture surface, to be let go once nothing draws on it. */
    private fun startEncoder(): Surface? {
        val (w, hgt) = size
        val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, hgt).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 5_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            // A still screen still sends a picture now and then, so the TV never waits on an old one.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 250_000)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            if (Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LATENCY, 1)
        }
        val e = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        e.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(c: MediaCodec, i: Int) {}
            override fun onOutputBufferAvailable(c: MediaCodec, i: Int, info: MediaCodec.BufferInfo) {
                if (c !== encoder) { runCatching { c.releaseOutputBuffer(i, false) }; return }
                val b = runCatching { c.getOutputBuffer(i) }.getOrNull()
                if (b != null && info.size > 0) {
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    val whole = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                    b.position(info.offset); b.limit(info.offset + info.size)
                    if (config) { sendJson(JSONObject().put("t", "castfmt").put("w", w).put("h", hgt)); push(1, 0, info.presentationTimeUs, b) }
                    else push(2, if (whole) 1 else 0, info.presentationTimeUs, b)
                }
                runCatching { c.releaseOutputBuffer(i, false) }
            }
            override fun onError(c: MediaCodec, e: MediaCodec.CodecException) { if (c === encoder) h.post { finish("The phone could not make the video: ${e.diagnosticInfo}") } }
            override fun onOutputFormatChanged(c: MediaCodec, f: MediaFormat) {}
        }, h)
        e.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder = e
        val old = input
        input = e.createInputSurface()
        e.start()
        return old
    }

    private fun askKey() { runCatching { encoder?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) } }

    private fun sendJson(o: JSONObject) { ws?.send(o.toString()) }

    /** Sends one piece, or skips pictures while the Wi-Fi cannot keep up. */
    private fun push(kind: Int, flags: Int, us: Long, data: ByteBuffer) {
        val w = ws ?: return
        if (kind == 2) {
            val q = w.queueSize()
            if (q > MAX_QUEUED) { if (!skipping) { skipping = true } ; return }
            if (skipping) { if (flags and 1 == 0) { if (q < MAX_QUEUED / 4) askKey(); return }; skipping = false }
        } else if (kind == 3 && w.queueSize() > MAX_QUEUED) return
        val out = ByteBuffer.allocate(10 + data.remaining()).order(ByteOrder.BIG_ENDIAN)
        out.put(kind.toByte()).put(flags.toByte()).putLong(us).put(data)
        out.flip()
        w.send(out.toByteString())
    }

    private fun startSound() {
        if (Build.VERSION.SDK_INT < 29) return
        val p = projection ?: return
        val cfg = AudioPlaybackCaptureConfiguration.Builder(p)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
        val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48_000).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        val min = AudioRecord.getMinBufferSize(48_000, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val r = runCatching {
            @Suppress("MissingPermission")
            AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(maxOf(min, 3840 * 8)).setAudioPlaybackCaptureConfig(cfg).build()
        }.getOrNull() ?: return
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return }
        recorder = r
        r.startRecording()
        audioThread = Thread {
            val chunk = ByteBuffer.allocateDirect(3840) // 20 ms
            while (running && recorder === r) {
                chunk.clear()
                val n = r.read(chunk, 3840)
                if (n <= 0) { if (n < 0) break else continue }
                chunk.limit(n); chunk.position(0)
                push(3, 0, System.nanoTime() / 1000, chunk)
            }
        }.apply { name = "cast sound"; start() }
    }

    private fun finish(msg: String) {
        android.util.Log.i("TVLink", "screen sharing stops: $msg")
        val was = running || state.value.starting
        running = false
        runCatching { getSystemService(DisplayManager::class.java).unregisterDisplayListener(turned) }
        recorder?.let { runCatching { it.stop() }; runCatching { it.release() } }; recorder = null
        display?.release(); display = null
        encoder?.let { runCatching { it.stop() }; runCatching { it.release() } }; encoder = null
        input?.release(); input = null
        projection?.let { runCatching { it.stop() } }; projection = null
        ws?.close(1000, "stopped"); ws = null
        if (::cpu.isInitialized) runCatching { cpu.release() }
        if (::radio.isInitialized) runCatching { radio.release() }
        if (was || msg.isNotEmpty()) state.value = CastState(msg = msg)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { if (running) finish(""); work.quitSafely(); super.onDestroy() }
}
