package com.tvlink.phone

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.muxer.Muxer
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.google.common.collect.ImmutableList
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/**
 * Smaller copies of videos for the TV when it can only reach this phone through the phone's own connection, such as
 * mobile data over a VPN, where a full video cannot keep up.
 *
 * The TV sees one file of a fixed, estimated size and reads it piece by piece. The copy is made as it is read: each
 * spot the TV jumps to starts a new copy from the matching time (spot / size × length), and the times inside it are
 * the real ones, so the TV shows the right time. A video that is small already goes as it is.
 */
object Shrink {
    enum class Size(val label: String, val short: Int, val video: Int) {
        S360("360p, least data", 360, 350_000), S480("480p", 480, 550_000), S720("720p", 720, 1_200_000), FULL("As it is", 0, 0);
        companion object { fun of(name: String?) = entries.firstOrNull { it.name == name } ?: S480 }
    }
    private const val AUDIO = 96_000
    /** How far a copy may run ahead of what the TV has read; it then waits. */
    private const val AHEAD = 24L shl 20
    /** A read this far past the last one of a copy continues it (the TV asks for a few pieces ahead). */
    private const val NEAR = 1L shl 20

    fun size(c: Context) = Size.of(c.getSharedPreferences("ui", 0).getString("away", null))
    fun setSize(c: Context, s: Size) { c.getSharedPreferences("ui", 0).edit().putString("away", s.name).apply() }

    private class Plan(val uri: Uri, val durUs: Long, val total: Long, val size: Size, @Volatile var asIs: Boolean)
    private class Copy(val id: String, val base: Long, val startUs: Long, val file: File) {
        @Volatile var made = 0L; @Volatile var done = false; @Volatile var error: String? = null; @Volatile var stopped = false
        @Volatile var readTo = 0L; var transformer: Transformer? = null; var used = System.currentTimeMillis()
        val lock = Object()
    }

    private val plans = HashMap<String, Plan>()
    private val copies = ArrayList<Copy>()
    private val thread by lazy { HandlerThread("shrink").apply { start() } }
    private val handler by lazy { Handler(thread.looper) }
    private lateinit var dir: File
    /** Copies started, so each has a file of its own. */
    private var made = 0

    /** Whether this video goes as it is (then the caller sends the file itself). */
    fun asIs(c: Context, id: String): Boolean = plan(c, id)?.asIs ?: true

    /** Bytes [o, o + n) of the smaller copy, with the size the TV should see; null if it cannot be made. Blocks. */
    fun read(c: Context, id: String, o: Long, n: Int): Pair<Long, ByteArray>? {
        val p = plan(c, id) ?: return null
        if (o >= p.total) return p.total to ByteArray(0)
        val copy = synchronized(copies) {
            // Only reading straight on continues a copy. A jump starts a new one at the exact time, since bytes
            // inside a copy do not match times exactly.
            copies.firstOrNull { it.id == id && it.error == null && !it.stopped && o >= it.base && o >= it.base + it.readTo - (2L shl 20) && o <= it.base + it.readTo + NEAR }
                ?: start(c, id, p, o)
        }
        copy.used = System.currentTimeMillis()
        val at = o - copy.base
        copy.readTo = maxOf(copy.readTo, at + n)
        val t0 = System.currentTimeMillis()
        synchronized(copy.lock) {
            copy.lock.notifyAll()
            val until = System.currentTimeMillis() + 20_000
            while (copy.made < at + n && !copy.done && copy.error == null && !copy.stopped) {
                val left = until - System.currentTimeMillis()
                if (left <= 0) return null
                copy.lock.wait(left)
            }
        }
        Log.d("Shrink", "read $o+$n from copy at ${copy.startUs / 1000} ms: made ${copy.made}, waited ${System.currentTimeMillis() - t0} ms, stopped ${copy.stopped} done ${copy.done}")
        copy.error?.let {
            Log.w("Shrink", "copy failed: $it")
            // Could not even start (a sound or picture format this phone cannot decode, such as AC3): the video goes
            // as it is from now on. The TV's player opens it again, and then gets the file itself.
            if (copy.made == 0L) { p.asIs = true; synchronized(copies) { copies.filter { it.id == id }.forEach { end(it) } } }
            return null
        }
        if (copy.stopped) return null
        val have = minOf(n.toLong(), copy.made - at).toInt()
        // Past the end of a finished copy: the video ends here, and the TV learns its real size.
        if (have <= 0) return (copy.base + copy.made) to ByteArray(0)
        val b = ByteArray(have)
        RandomAccessFile(copy.file, "r").use { it.seek(at); it.readFully(b) }
        return p.total to b
    }

    /** Stops every copy, for when the TV goes away. */
    fun stopAll() = synchronized(copies) { copies.toList().forEach { end(it) } }

    private fun plan(c: Context, id: String): Plan? = synchronized(plans) {
        val s = size(c)
        plans[id]?.takeIf { it.size == s }?.let { return it }
        val uri = FileServer.uriOf("/v/$id") ?: return null
        val p = runCatching {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(c, uri)
                val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
                val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rate = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: Long.MAX_VALUE
                val want = s.video + AUDIO
                val asIs = s == Size.FULL || ms < 1000 || (minOf(w, h) in 1..s.short && rate <= want * 13L / 10)
                // Room for the encoder going over its target, and the stream's own headers.
                val total = (ms * want / 8000 * 5 / 4 + (256 shl 10)) / 188 * 188
                Plan(uri, ms * 1000, total, s, asIs)
            } finally { r.release() }
        }.onFailure { Log.w("Shrink", "cannot read $id: $it") }.getOrNull() ?: Plan(uri, 0, 0, s, true)
        plans[id] = p
        p
    }

    private fun start(c: Context, id: String, p: Plan, at: Long): Copy {
        if (!::dir.isInitialized) { dir = File(c.cacheDir, "shrink").apply { deleteRecursively(); mkdirs() } }
        // Keep the newest copies of this video (a jump back reuses one), stop the rest.
        copies.filter { it.id != id }.forEach { end(it) }
        copies.sortedByDescending { it.used }.drop(2).forEach { end(it) }
        val startUs = (p.durUs.toDouble() * at / p.total).toLong().coerceIn(0, maxOf(0, p.durUs - 500_000))
        val copy = Copy(id, at, startUs, File(dir, "$id-$at-${++made}.ts"))
        copies.add(copy)
        Log.i("Shrink", "copy of $id at ${p.size.label} from ${startUs / 1000} ms (byte $at)")
        handler.post { begin(c, p, copy) }
        return copy
    }

    private fun begin(c: Context, p: Plan, copy: Copy) {
        if (copy.stopped) return
        val muxers = object : Muxer.Factory {
            override fun create(path: String): Muxer = TsMuxer(FileOutputStream(path), copy.startUs) { made ->
                synchronized(copy.lock) {
                    copy.made = made; copy.lock.notifyAll()
                    // Far enough ahead of the TV: wait for it, so a long film is not copied whole to the phone.
                    while (made - copy.readTo > AHEAD && !copy.stopped) copy.lock.wait(1000)
                }
                if (copy.stopped) throw androidx.media3.muxer.MuxerException("stopped", java.io.InterruptedIOException("stopped"))
            }
            override fun getSupportedSampleMimeTypes(type: Int): ImmutableList<String> = when (type) {
                androidx.media3.common.C.TRACK_TYPE_VIDEO -> ImmutableList.of(MimeTypes.VIDEO_H264)
                androidx.media3.common.C.TRACK_TYPE_AUDIO -> ImmutableList.of(MimeTypes.AUDIO_AAC)
                else -> ImmutableList.of()
            }
        }
        val encoders = DefaultEncoderFactory.Builder(c)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(p.size.video)
                // Constant rate: in the usual mode Android raises a low rate to its own "quality floor", over 1.2 Mbit/s at 480p.
                .setBitrateMode(android.media.MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR).setiFrameIntervalSeconds(2f).setMaxBFrames(0).build())
            .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(AUDIO).build())
            .build()
        // Two channels always (a film's 5.1 would need more data); this also makes the sound go through the encoder.
        val mix = ChannelMixingAudioProcessor().apply { for (n in 1..8) runCatching { putChannelMixingMatrix(ChannelMixingMatrix.createForConstantGain(n, 2)) } }
        val item = EditedMediaItem.Builder(
            MediaItem.Builder().setUri(p.uri).setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionUs(copy.startUs).build()).build()
        ).setEffects(Effects(listOf(mix), listOf(Presentation.createForShortSide(p.size.short), FrameDropEffect.createDefaultFrameDropEffect(30f)))).build()
        val t = Transformer.Builder(c).setLooper(thread.looper).setMuxerFactory(muxers).setEncoderFactory(encoders)
            .setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC).setPortraitEncodingEnabled(true)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, r: ExportResult) {
                    synchronized(copy.lock) { copy.done = true; copy.lock.notifyAll() }
                    Log.i("Shrink", "copy done: ${copy.made / 1024} KB from ${copy.startUs / 1000} ms")
                }
                override fun onError(composition: Composition, r: ExportResult, e: ExportException) {
                    synchronized(copy.lock) { if (!copy.stopped) copy.error = "${e.errorCodeName}: ${e.cause ?: e.message}"; copy.lock.notifyAll() }
                }
            }).build()
        copy.transformer = t
        runCatching { t.start(item, copy.file.path) }.onFailure { synchronized(copy.lock) { copy.error = it.toString(); copy.lock.notifyAll() } }
    }

    private fun end(copy: Copy) {
        copies.remove(copy)
        synchronized(copy.lock) { copy.stopped = true; copy.lock.notifyAll() }
        handler.post { runCatching { copy.transformer?.cancel() }; copy.file.delete() }
    }
}
