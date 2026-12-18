package com.tvlink.phone

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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

    private val EXT = setOf("mp4", "mkv", "webm", "avi", "mov", "m4v", "3gp", "ts", "flv", "wmv", "mpg", "mpeg")
    @Volatile private var looked = 0L

    /**
     * Some apps save videos without telling Android, so other apps (like this one) do not see them, while players
     * such as MX Player find them by looking in the folders. This looks in the folders for videos of the last 60 days
     * that Android does not know yet, and asks Android to add them. Returns how many new videos appeared, and the
     * folders of videos Android still keeps hidden (a folder with a .nomedia file, as Telegram makes).
     * [always] false: at most once every two minutes.
     */
    class Found(val added: Int, val hidden: List<String>)
    suspend fun rescan(c: Context, always: Boolean): Found = withContext(Dispatchers.IO) {
        val app = c.applicationContext
        val now = System.currentTimeMillis()
        if (!allowed(app) || (!always && now - looked < 120_000)) return@withContext Found(0, emptyList())
        looked = now
        val before = videos.value ?: read(app)
        val root = Environment.getExternalStorageDirectory()
        val known = before.mapTo(HashSet()) { v -> if (v.data.isNotEmpty()) v.data else root.path + "/" + v.rel + v.file }
        val since = now - 60L * 24 * 3600_000
        val found = ArrayList<String>(); var seen = 0
        fun walk(d: File, depth: Int) {
            if (depth > 6 || seen > 40_000 || found.size >= 300) return
            for (f in d.listFiles() ?: return) {
                seen++
                if (f.name.startsWith(".")) continue
                if (f.isDirectory) {
                    if (depth == 0 && f.name == "Android") walk(File(f, "media"), 2) // apps' own folders: only the media ones are shared
                    else walk(f, depth + 1)
                } else if (f.extension.lowercase() in EXT && f.path !in known) {
                    val t = f.lastModified()
                    if (t > since && t < now - 10_000 && f.length() > 0) found.add(f.path) // not one still being written
                }
            }
        }
        runCatching { walk(root, 0) }
        // Android 11 and later show apps only the files it already knows, so also ask it to look through the usual
        // download folders itself (it skips files it has seen).
        if (Build.VERSION.SDK_INT >= 30) found.addAll(listOf(Environment.DIRECTORY_DOWNLOADS, Environment.DIRECTORY_MOVIES, "Telegram", "Android/media")
            .map { File(root, it) }.filter { it.isDirectory }.map { it.path })
        if (found.isNotEmpty()) {
            val done = CountDownLatch(found.size)
            MediaScannerConnection.scanFile(app, found.toTypedArray(), null) { _, _ -> done.countDown() }
            done.await(20, TimeUnit.SECONDS)
        }
        val after = runCatching { read(app) }.getOrNull() ?: return@withContext Found(0, emptyList())
        videos.value = after
        val nowKnown = after.mapTo(HashSet()) { v -> if (v.data.isNotEmpty()) v.data else root.path + "/" + v.rel + v.file }
        Found((after.size - before.size).coerceAtLeast(0), found.filter { it !in nowKnown && !File(it).isDirectory }.mapNotNull { File(it).parentFile?.name }.distinct())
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
