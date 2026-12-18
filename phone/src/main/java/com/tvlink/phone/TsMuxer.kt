package com.tvlink.phone

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Muxer
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * Writes H.264 video and AAC audio as an MPEG transport stream, the format a player can start anywhere and play
 * while it is still being written. Times are moved by [startUs], so a copy made from the middle of a video shows
 * the right time on the TV.
 */
class TsMuxer(private val file: OutputStream, private val startUs: Long, private val wrote: (Long) -> Unit) : Muxer {
    /** One sample's packets, written to the file at once so a reader never sees half of one. */
    private val out = java.io.ByteArrayOutputStream(64 * 1024)
    private companion object {
        const val PMT = 0x1000; const val VIDEO = 0x100; const val AUDIO = 0x101
        /** One second ahead of zero, so nothing ever goes below zero. */
        const val OFFSET_90K = 90_000L
        val AUD = byteArrayOf(0, 0, 0, 1, 9, 0xF0.toByte())
        val CRC = IntArray(256).also { t -> for (i in 0 until 256) { var c = i shl 24; repeat(8) { c = if (c and Int.MIN_VALUE != 0) (c shl 1) xor 0x04C11DB7 else c shl 1 }; t[i] = c } }
        fun crc(b: ByteArray, from: Int, to: Int): Int { var c = -1; for (i in from until to) c = (c shl 8) xor CRC[((c ushr 24) xor (b[i].toInt() and 255)) and 255]; return c }
    }

    private val formats = ArrayList<Format>()
    private var videoTrack = -1; private var audioTrack = -1
    private var csd = ByteArray(0)
    private var adts = intArrayOf(1, 4, 2) // profile (LC), frequency index, channels
    private val counters = HashMap<Int, Int>()
    private var tablesOut = false
    private val packet = ByteArray(188)

    override fun addTrack(f: Format): Int {
        formats.add(f); val i = formats.size - 1
        if (MimeTypes.isVideo(f.sampleMimeType)) {
            videoTrack = i
            csd = f.initializationData.fold(ByteArray(0)) { a, b -> a + (if (b.size > 3 && b[0] == 0.toByte() && b[1] == 0.toByte() && (b[2] == 1.toByte() || b[3] == 1.toByte())) b else byteArrayOf(0, 0, 0, 1) + b) }
        } else if (MimeTypes.isAudio(f.sampleMimeType)) {
            audioTrack = i
            val asc = f.initializationData.firstOrNull()
            adts = if (asc != null && asc.size >= 2) {
                val type = (asc[0].toInt() and 255) ushr 3
                intArrayOf(if (type in 1..4) type - 1 else 1, ((asc[0].toInt() and 7) shl 1) or ((asc[1].toInt() and 255) ushr 7), ((asc[1].toInt() and 255) ushr 3) and 15)
            } else intArrayOf(1, FREQS.indexOf(f.sampleRate).takeIf { it >= 0 } ?: 4, f.channelCount.coerceIn(1, 7))
        }
        return i
    }

    override fun writeSampleData(track: Int, data: ByteBuffer, info: BufferInfo) {
        val b = ByteArray(info.size); data.duplicate().get(b)
        val pts = (startUs + info.presentationTimeUs) * 9 / 100 + OFFSET_90K
        if (!tablesOut) tables()
        if (track == videoTrack) {
            val key = info.flags and C.BUFFER_FLAG_KEY_FRAME != 0
            if (key) tables()
            pes(VIDEO, 0xE0, if (key) AUD + csd + b else AUD + b, pts, pcr = maxOf(0, pts - 27_000), key = key)
        } else if (track == audioTrack) {
            val len = b.size + 7
            val h = byteArrayOf(0xFF.toByte(), 0xF1.toByte(), ((adts[0] shl 6) or (adts[1] shl 2) or ((adts[2] shr 2) and 1)).toByte(),
                (((adts[2] and 3) shl 6) or ((len shr 11) and 3)).toByte(), (len shr 3).toByte(), (((len and 7) shl 5) or 0x1F).toByte(), 0xFC.toByte())
            pes(AUDIO, 0xC0, h + b, pts, null, false)
        }
        out.writeTo(file); out.reset(); file.flush()
        wrote(count)
    }

    override fun addMetadataEntry(e: Metadata.Entry) {}
    override fun close() { out.writeTo(file); out.reset(); file.close() }

    private var count = 0L

    private fun tables() {
        tablesOut = true
        // Program association: program 1 is described at PMT.
        section(0, byteArrayOf(0x00, 0xB0.toByte(), 13, 0x00, 0x01, 0xC1.toByte(), 0x00, 0x00, 0x00, 0x01, (0xE0 or (PMT shr 8)).toByte(), PMT.toByte()))
        // Program map: the clock comes with the video.
        val streams = ArrayList<Byte>()
        if (videoTrack >= 0) streams += listOf(0x1B, 0xE0 or (VIDEO shr 8), VIDEO and 255, 0xF0, 0).map { it.toByte() }
        if (audioTrack >= 0) streams += listOf(0x0F, 0xE0 or (AUDIO shr 8), AUDIO and 255, 0xF0, 0).map { it.toByte() }
        val len = 9 + streams.size + 4
        val clock = if (videoTrack >= 0) VIDEO else AUDIO
        section(PMT, byteArrayOf(0x02, (0xB0 or (len shr 8)).toByte(), len.toByte(), 0x00, 0x01, 0xC1.toByte(), 0x00, 0x00,
            (0xE0 or (clock shr 8)).toByte(), clock.toByte(), 0xF0.toByte(), 0x00) + streams.toByteArray())
    }

    private fun section(pid: Int, body: ByteArray) {
        val c = crc(body, 0, body.size)
        val all = byteArrayOf(0) + body + byteArrayOf((c ushr 24).toByte(), (c ushr 16).toByte(), (c ushr 8).toByte(), c.toByte())
        packet.fill(0xFF.toByte())
        head(pid, true, 1)
        all.copyInto(packet, 4)
        out.write(packet); count += 188
    }

    private fun head(pid: Int, start: Boolean, control: Int) {
        val cc = counters.getOrDefault(pid, 0); counters[pid] = (cc + 1) and 15
        packet[0] = 0x47; packet[1] = ((if (start) 0x40 else 0) or (pid shr 8)).toByte(); packet[2] = pid.toByte()
        packet[3] = ((control shl 4) or cc).toByte()
    }

    private fun pes(pid: Int, stream: Int, payload: ByteArray, pts: Long, pcr: Long?, key: Boolean) {
        val headLen = 14
        val size = headLen + payload.size
        val pesLen = if (stream == 0xE0 || size - 6 > 0xFFFF) 0 else size - 6
        val h = byteArrayOf(0, 0, 1, stream.toByte(), (pesLen shr 8).toByte(), pesLen.toByte(), 0x80.toByte(), 0x80.toByte(), 5,
            (0x21 or ((pts shr 29).toInt() and 0x0E)).toByte(), (pts shr 22).toByte(), (((pts shr 14).toInt() and 0xFE) or 1).toByte(),
            (pts shr 7).toByte(), (((pts shl 1).toInt() and 0xFE) or 1).toByte())
        val all = h + payload
        var pos = 0; var first = true
        while (pos < all.size) {
            packet.fill(0xFF.toByte())
            // Adaptation field: the clock and "start here" mark on the first packet, padding on the last.
            val af = ArrayList<Byte>()
            if (first && (pcr != null || key)) {
                af += ((if (key) 0x40 else 0) or (if (pcr != null) 0x10 else 0)).toByte()
                if (pcr != null) af += listOf((pcr shr 25).toByte(), (pcr shr 17).toByte(), (pcr shr 9).toByte(), (pcr shr 1).toByte(), (((pcr and 1) shl 7).toInt() or 0x7E).toByte(), 0)
            }
            var afSize = if (af.isEmpty()) 0 else af.size + 1
            val left = all.size - pos
            if (left < 184 - afSize) afSize = 184 - left
            head(pid, first, if (afSize > 0) 3 else 1)
            if (afSize > 0) {
                packet[4] = (afSize - 1).toByte()
                if (afSize > 1) { if (af.isEmpty()) packet[5] = 0 else af.forEachIndexed { i, x -> packet[5 + i] = x } }
            }
            val n = 184 - afSize
            System.arraycopy(all, pos, packet, 4 + afSize, n); pos += n
            out.write(packet); count += 188
            first = false
        }
    }
}

private val FREQS = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
