package com.tvlink.phone

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

data class Video(val id: Long, val title: String, val folder: String, val ms: Long, val size: Long, val added: Long, val height: Int,
                 val file: String = "", val rel: String = "", val vol: String = "", val data: String = "") {
    val path get() = "/v/$id"
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
}

enum class Sort(val label: String, val by: Comparator<Video>) {
    NEWEST("Newest first", compareByDescending { it.added }),
    OLDEST("Oldest first", compareBy { it.added }),
    NAME("Name", compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }),
    LONGEST("Longest first", compareByDescending { it.ms }),
    LARGEST("Largest first", compareByDescending { it.size }),
}

/** Every typed word has to be in the name or the folder, in any order. */
fun matches(query: String, vararg texts: String): Boolean {
    val all = texts.joinToString(" ").lowercase()
    return query.lowercase().split(' ', '.', '_', '-').all { it.isEmpty() || it in all }
}

/** The videos on this phone. */
object Library {
    /** Null until they have been read. */
    val videos = MutableStateFlow<List<Video>?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var watching = false
    private val thumbs = object : LruCache<Long, Bitmap>(24 * 1024) { override fun sizeOf(k: Long, v: Bitmap) = v.byteCount / 1024 }
    private val slots = Semaphore(4)

    fun permissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    private fun has(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    fun allowed(c: Context) = permissions().any { has(c, it) }
    /** Android 14 lets a person share only some videos. */
    fun onlySome(c: Context) = Build.VERSION.SDK_INT >= 34 && allowed(c) && !has(c, Manifest.permission.READ_MEDIA_VIDEO)

    fun load(c: Context) {
        val app = c.applicationContext
        if (!allowed(app)) return
        if (!watching) {
            watching = true
            app.contentResolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(self: Boolean) = load(app)
            })
        }
        job?.cancel()
        job = scope.launch { if (videos.value != null) delay(500); runCatching { videos.value = read(app) } }
    }

    private fun read(c: Context): List<Video> {
        val cols = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.BUCKET_DISPLAY_NAME, MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE, MediaStore.Video.Media.DATE_ADDED, MediaStore.Video.Media.WIDTH, MediaStore.Video.Media.HEIGHT,
            if (Build.VERSION.SDK_INT >= 29) MediaStore.Video.Media.RELATIVE_PATH else MediaStore.Video.Media.DATA,
            if (Build.VERSION.SDK_INT >= 29) MediaStore.Video.Media.VOLUME_NAME else MediaStore.Video.Media.DATA)
        val out = ArrayList<Video>()
        c.contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cols, null, null, null)?.use { q ->
            while (q.moveToNext()) {
                val size = q.getLong(4)
                if (size <= 0) continue
                val name = q.getString(1) ?: "Video"; val new = Build.VERSION.SDK_INT >= 29
                out.add(Video(q.getLong(0), name.substringBeforeLast('.'), q.getString(2) ?: "Phone storage", q.getLong(3), size, q.getLong(5), minOf(q.getInt(6), q.getInt(7)),
                    name, if (new) q.getString(8).orEmpty() else "", if (new) q.getString(9).orEmpty() else "", if (new) "" else q.getString(8).orEmpty()))
            }
        }
        return out
    }

    fun cachedThumb(id: Long): Bitmap? = thumbs.get(id)
    suspend fun thumb(c: Context, v: Video): Bitmap? = thumbs.get(v.id) ?: withContext(Dispatchers.IO) {
        slots.withPermit {
            runCatching {
                if (Build.VERSION.SDK_INT >= 29) c.contentResolver.loadThumbnail(v.uri, Size(320, 180), null)
                else @Suppress("DEPRECATION") MediaStore.Video.Thumbnails.getThumbnail(c.contentResolver, v.id, MediaStore.Video.Thumbnails.MINI_KIND, null)
            }.getOrNull()?.also { thumbs.put(v.id, it) }
        }
    }
}
