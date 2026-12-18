package com.tvlink.phone

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import fi.iki.elonen.NanoHTTPD
import java.io.FileInputStream
import java.io.FilterInputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** The part of a file a player asked for. Null when it lies outside the file. */
fun byteRange(header: String?, size: Long): LongRange? {
    val m = header?.let { Regex("bytes=(\\d*)-(\\d*)").find(it) } ?: return 0 until size
    val (a, b) = m.destructured
    val r = when {
        a.isEmpty() && b.isEmpty() -> return 0 until size
        a.isEmpty() -> (size - (b.toLongOrNull() ?: return null)).coerceAtLeast(0) until size
        else -> (a.toLongOrNull() ?: return null)..minOf(b.toLongOrNull() ?: Long.MAX_VALUE, size - 1)
    }
    return r.takeIf { it.first < size && !it.isEmpty() }
}

/** Gives the TV the videos, photos and songs it plays from this phone, and nothing to anyone without the key. */
class FileServer(private val c: Context, port: Int, private val key: String) : NanoHTTPD(port) {
    companion object {
        /** Videos, photos and songs opened from another app's share menu. They can be played while this app runs. */
        private val shared = ConcurrentHashMap<String, Uri>()
        /** The address the TV asks for: [kind] 'v' for a video, 'p' for a photo, 'a' for a song. */
        fun share(uri: Uri, kind: Char = 'v'): String {
            if (uri.authority == MediaStore.AUTHORITY) runCatching { return "/$kind/${ContentUris.parseId(uri)}" }
            val id = "s" + MessageDigest.getInstance("SHA-256").digest(uri.toString().toByteArray()).take(8).joinToString("") { "%02x".format(it) }
            shared[id] = uri
            return "/$kind/$id"
        }
        /** Subtitle files the TV may fetch. The kind stays in the address, which the video engine needs. */
        private val subs = ConcurrentHashMap<String, Uri>()
        fun shareSub(uri: Uri, kind: String): String {
            val id = "t" + MessageDigest.getInstance("SHA-256").digest(uri.toString().toByteArray()).take(8).joinToString("") { "%02x".format(it) }
            subs[id] = uri
            return "/s/$id.${kind.lowercase().filter { it.isLetterOrDigit() }.take(4)}"
        }
        /** The file behind one of this phone's video addresses. */
        fun uriOf(path: String): Uri? {
            val id = path.removePrefix("/v/")
            return shared[id] ?: id.toLongOrNull()?.let { ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, it) }
        }
        fun fullName(c: Context, uri: Uri): String = runCatching {
            c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment.orEmpty()
        fun nameOf(c: Context, uri: Uri): String = runCatching {
            c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()?.substringBeforeLast('.') ?: "Shared video"
    }

    private class Part(private val fd: ParcelFileDescriptor, from: Long) : FilterInputStream(FileInputStream(fd.fileDescriptor).also { it.channel.position(from) }) {
        override fun close() { super.close(); fd.close() }
    }

    /** The last small photos made, as the TV asks for each one in pieces. */
    private val smallPhotos = object : LinkedHashMap<String, ByteArray>(8, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, ByteArray>?) = size > 4
    }

    override fun serve(s: IHTTPSession): Response {
        val given = s.parameters["k"]?.firstOrNull().orEmpty()
        if (!MessageDigest.isEqual(given.toByteArray(), key.toByteArray())) return plain(Response.Status.FORBIDDEN)
        if (s.uri.startsWith("/p/")) {
            // A slideshow photo, made ready for the TV's screen.
            val id = s.uri.removePrefix("/p/")
            val photo = shared[id] ?: id.toLongOrNull()?.let { ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it) } ?: return plain(Response.Status.NOT_FOUND)
            // Through the phone's own connection (away from home, mobile data) photos go smaller: a few times fewer bytes.
            val small = s.parameters["s"]?.firstOrNull() == "1"
            val b = (if (small) synchronized(smallPhotos) { smallPhotos[id] } else null)
                ?: Media.forTv(c, photo, if (small) 1280 else 1920, if (small) 720 else 1080, if (small) 72 else 88)
                    ?.also { if (small) synchronized(smallPhotos) { smallPhotos[id] = it } }
                ?: return plain(Response.Status.NOT_FOUND)
            return newFixedLengthResponse(Response.Status.OK, "image/jpeg", java.io.ByteArrayInputStream(b), b.size.toLong())
        }
        if (s.uri.startsWith("/c/")) {
            // A song's cover picture, for the TV's music screen.
            val b = s.uri.removePrefix("/c/").toLongOrNull()?.let { Media.cover(c, it) } ?: return plain(Response.Status.NOT_FOUND)
            return newFixedLengthResponse(Response.Status.OK, "image/jpeg", java.io.ByteArrayInputStream(b), b.size.toLong())
        }
        val uri = if (s.uri.startsWith("/s/")) subs[s.uri.removePrefix("/s/").substringBefore('.')] ?: return plain(Response.Status.NOT_FOUND)
        else if (s.uri.startsWith("/a/")) s.uri.removePrefix("/a/").let { id -> shared[id] ?: id.toLongOrNull()?.let { ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, it) } } ?: return plain(Response.Status.NOT_FOUND)
        else {
            val id = s.uri.removePrefix("/v/")
            shared[id] ?: id.toLongOrNull()?.let { ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, it) } ?: return plain(Response.Status.NOT_FOUND)
        }
        val fd = try { c.contentResolver.openFileDescriptor(uri, "r") } catch (e: Exception) { null } ?: return plain(Response.Status.NOT_FOUND)
        val size = fd.statSize
        if (size <= 0) { fd.close(); return plain(Response.Status.NOT_FOUND) }
        val asked = s.headers["range"]
        val r = byteRange(asked, size)
        if (r == null) { fd.close(); return plain(Response.Status.RANGE_NOT_SATISFIABLE).apply { addHeader("Content-Range", "bytes */$size") } }
        val n = r.last - r.first + 1
        val type = c.contentResolver.getType(uri) ?: "video/*"
        return newFixedLengthResponse(if (asked != null) Response.Status.PARTIAL_CONTENT else Response.Status.OK, type, Part(fd, r.first), n).apply {
            addHeader("Accept-Ranges", "bytes")
            if (asked != null) addHeader("Content-Range", "bytes ${r.first}-${r.last}/$size")
        }
    }

    private fun plain(st: Response.Status) = newFixedLengthResponse(st, "text/plain", "")
}
