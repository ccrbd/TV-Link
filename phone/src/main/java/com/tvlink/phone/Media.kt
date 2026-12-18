package com.tvlink.phone

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

data class Photo(val id: Long, val album: String, val albumId: String, val taken: Long) {
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
    val path get() = "/p/$id"
}
data class Album(val id: String, val name: String, val photos: List<Photo>)
data class Song(val id: Long, val title: String, val artist: String, val album: String, val ms: Long, val albumId: Long = 0) {
    val path get() = "/a/$id"
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
}

/** The photos and songs on this phone, for slideshows on the TV. */
object Media {
    val albums = MutableStateFlow<List<Album>?>(null)
    val songs = MutableStateFlow<List<Song>?>(null)
    private val thumbs = object : LruCache<Long, Bitmap>(32 * 1024) { override fun sizeOf(k: Long, v: Bitmap) = v.byteCount / 1024 }
    private val slots = Semaphore(4)

    fun photoPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_AUDIO)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    fun audioPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_AUDIO) else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    private fun has(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    fun photosAllowed(c: Context) = when {
        Build.VERSION.SDK_INT >= 34 -> has(c, Manifest.permission.READ_MEDIA_IMAGES) || has(c, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 -> has(c, Manifest.permission.READ_MEDIA_IMAGES)
        else -> has(c, Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    /**
     * All photos, not only the ones picked by hand. Android 14 also grants "the photos and videos you picked" when
     * only videos were allowed, which shows no photos at all.
     */
    fun photosFull(c: Context) = if (Build.VERSION.SDK_INT >= 33) has(c, Manifest.permission.READ_MEDIA_IMAGES) else has(c, Manifest.permission.READ_EXTERNAL_STORAGE)
    fun songsAllowed(c: Context) = if (Build.VERSION.SDK_INT >= 33) has(c, Manifest.permission.READ_MEDIA_AUDIO) else has(c, Manifest.permission.READ_EXTERNAL_STORAGE)

    suspend fun load(c: Context) = withContext(Dispatchers.IO) {
        if (photosAllowed(c)) runCatching { albums.value = readAlbums(c) }
        if (songsAllowed(c)) runCatching { songs.value = readSongs(c) }
    }

    private fun readAlbums(c: Context): List<Album> {
        val cols = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.BUCKET_DISPLAY_NAME, MediaStore.Images.Media.BUCKET_ID,
            MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.SIZE)
        val all = ArrayList<Photo>()
        c.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cols, null, null, null)?.use { q ->
            while (q.moveToNext()) {
                if (q.getLong(5) <= 0) continue
                val taken = q.getLong(3).takeIf { it > 0 } ?: (q.getLong(4) * 1000)
                all.add(Photo(q.getLong(0), q.getString(1) ?: "Photos", q.getString(2) ?: "", taken))
            }
        }
        // Oldest first inside an album, as the photos were taken; albums with the newest photos first.
        return all.groupBy { it.albumId }.map { (id, l) -> Album(id, l.first().album, l.sortedBy { it.taken }) }.sortedByDescending { a -> a.photos.last().taken }
    }

    private fun readSongs(c: Context): List<Song> {
        val cols = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.ALBUM_ID)
        val out = ArrayList<Song>()
        // Songs only: not ringtones, alarms or call recordings, and nothing shorter than 30 seconds.
        c.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols, "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, null)?.use { q ->
            while (q.moveToNext()) {
                val ms = q.getLong(4); if (ms in 1 until 30_000) continue
                fun s(i: Int) = q.getString(i)?.takeIf { it != "<unknown>" }.orEmpty()
                out.add(Song(q.getLong(0), s(1).ifEmpty { "Song" }, s(2), s(3), ms, q.getLong(5)))
            }
        }
        return out.sortedBy { it.title.lowercase() }
    }

    fun cachedThumb(id: Long): Bitmap? = thumbs.get(id)
    private val songArt = object : LruCache<Long, Bitmap>(8 * 1024) { override fun sizeOf(k: Long, v: Bitmap) = v.byteCount / 1024 }
    private val noArt = HashSet<Long>()

    /** A song's cover picture, from its album or from inside the file; null when it has none. */
    private fun art(c: Context, id: Long, px: Int): Bitmap? = runCatching {
        val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
        if (Build.VERSION.SDK_INT >= 29) runCatching { c.contentResolver.loadThumbnail(uri, Size(px, px), null) }.getOrNull()?.let { return@runCatching it }
        val r = android.media.MediaMetadataRetriever()
        try {
            r.setDataSource(c, uri)
            r.embeddedPicture?.let { b ->
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(b, 0, b.size, o)
                var n = 1; while (o.outWidth / (n * 2) >= px && o.outHeight / (n * 2) >= px) n *= 2
                BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = n })
            }
        } finally { runCatching { r.release() } }
    }.getOrNull()

    /** The cover for the TV, as a JPEG no bigger than 600 pixels. */
    fun cover(c: Context, id: Long): ByteArray? {
        val bm = art(c, id, 600) ?: return null
        val k = minOf(1.0, 600.0 / maxOf(bm.width, bm.height))
        val s = if (k < 1) Bitmap.createScaledBitmap(bm, (bm.width * k).toInt(), (bm.height * k).toInt(), true) else bm
        return ByteArrayOutputStream().also { s.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
    }

    suspend fun bigArt(c: Context, id: Long): Bitmap? = withContext(Dispatchers.IO) { art(c, id, 800) }
    fun cachedSongThumb(id: Long): Bitmap? = songArt.get(id)
    suspend fun songThumb(c: Context, id: Long): Bitmap? = songArt.get(id) ?: if (id in noArt) null else withContext(Dispatchers.IO) {
        slots.withPermit { art(c, id, 160).also { if (it != null) songArt.put(id, it) else synchronized(noArt) { noArt.add(id) } } }
    }
    suspend fun thumb(c: Context, p: Photo): Bitmap? = thumbs.get(p.id) ?: withContext(Dispatchers.IO) {
        slots.withPermit {
            runCatching {
                if (Build.VERSION.SDK_INT >= 29) c.contentResolver.loadThumbnail(p.uri, Size(256, 256), null)
                else @Suppress("DEPRECATION") MediaStore.Images.Thumbnails.getThumbnail(c.contentResolver, p.id, MediaStore.Images.Thumbnails.MINI_KIND, null)
            }.getOrNull()?.also { thumbs.put(p.id, it) }
        }
    }

    /**
     * A photo made ready for the TV: turned the way it was taken and no bigger than 1920x1080, as a JPEG.
     * The TV has little memory; a 12-megapixel photo would not fit in it twice.
     */
    fun forTv(c: Context, uri: Uri, w: Int = 1920, h: Int = 1080, quality: Int = 88): ByteArray? = runCatching {
        val bm = if (Build.VERSION.SDK_INT >= 28) {
            // Turns the photo as its camera noted, by itself.
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { d, info, _ ->
                val s = info.size; val k = minOf(1.0, minOf(w.toDouble() / s.width, h.toDouble() / s.height))
                d.setTargetSize(maxOf(1, (s.width * k).toInt()), maxOf(1, (s.height * k).toInt()))
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val turn = c.contentResolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } ?: 1
            val deg = when (turn) { 6 -> 90; 3 -> 180; 8 -> 270; else -> 0 }
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
            val (sw, sh) = if (deg % 180 == 0) o.outWidth to o.outHeight else o.outHeight to o.outWidth
            var n = 1; while (sw / (n * 2) >= w || sh / (n * 2) >= h) n *= 2
            var b = c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = n }) } ?: return null
            if (deg != 0) b = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(deg.toFloat()) }, true)
            val k = minOf(1.0, minOf(w.toDouble() / b.width, h.toDouble() / b.height))
            if (k < 1) Bitmap.createScaledBitmap(b, (b.width * k).toInt(), (b.height * k).toInt(), true) else b
        }
        ByteArrayOutputStream().also { bm.compress(Bitmap.CompressFormat.JPEG, quality, it); bm.recycle() }.toByteArray()
    }.getOrNull()
}
