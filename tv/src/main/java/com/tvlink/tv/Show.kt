package com.tvlink.tv

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import org.json.JSONObject

/**
 * Photos and songs from a phone: a slideshow with songs behind it, or, with no photos, music on its own.
 * The phone sends photos already turned upright and no bigger than the screen.
 * The screen itself is [ShowActivity]; this keeps the lists, the place and the music, in the main process.
 */
object Show {
    class Song(val path: String, val title: String, val artist: String = "") {
        /** The song's cover picture, from the phone. */
        val cover get() = "/c/" + path.substringAfterLast('/')
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    private var dev = ""
    var photos: List<String> = emptyList(); private set
    private var songs: List<Song> = emptyList()
    var index = 0; private set
    var secs = 6; private set
    var paused = false; private set
    @Volatile var on = false; private set
    /** Music on its own: no photos, and the songs are what is shown. */
    val musicOnly get() = photos.isEmpty()
    private var song = -1
    private var music: MediaPlayer? = null
    private var ready = false // the song in [music] has loaded and can say where it is
    private var musicFails = 0
    private var songPaused = false
    private var gaveUp = false
    @Volatile var snapshot: JSONObject = JSONObject().put("on", false); private set
    @Volatile var onChange: () -> Unit = {}
    /** The screen, while it is open: told when the photo, the song or the pause changes, and every second while a song plays. */
    var screen: (() -> Unit)? = null

    fun init(c: Context) { app = c.applicationContext }

    fun url(path: String): String? = Devices.fileUrl(dev, path)

    fun start(c: Context, device: String, list: List<String>, tunes: List<Song>, seconds: Int, shuffle: Boolean, first: Int, firstSong: Int = 0) = main.post {
        app = c.applicationContext
        if (Playback.active) Playback.command(app, "stop", 0)
        if (Cast.on) Cast.stop()
        stopMusic()
        dev = device
        photos = if (shuffle) list.shuffled() else list
        index = if (shuffle || photos.isEmpty()) 0 else first.coerceIn(0, photos.size - 1)
        songs = if (shuffle) tunes.shuffled() else tunes
        secs = seconds.coerceIn(2, 120); paused = false; musicFails = 0; songPaused = false; gaveUp = false
        song = if (shuffle || songs.isEmpty()) -1 else firstSong.coerceIn(0, songs.size - 1) - 1
        on = true
        Log.add(if (musicOnly) "music: ${songs.size} songs" else "slideshow: ${photos.size} photos, ${songs.size} songs, ${secs}s each")
        app.startActivity(Intent(app, ShowActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        nextSong(1)
        changed()
    }

    /** From the phone, or from the remote on the TV. */
    fun control(a: String, v: Long = 0): String {
        if (!on) return "Nothing is showing"
        main.post {
            when (a) {
                "next" -> if (musicOnly) { paused = false; nextSong(1) } else step(1)
                "prev" -> if (musicOnly) { paused = false; if (position() > 5000) seek(0) else nextSong(-1) } else step(-1)
                "toggle" -> pause(!paused)
                "pause" -> pause(true)
                "play" -> pause(false)
                "song" -> nextSong(if (v < 0) -1 else 1)
                "pick" -> if (v.toInt() in songs.indices) { paused = false; song = v.toInt() - 1; nextSong(1) }
                "seek" -> seek(v)
                "skip" -> seek(position() + v)
                "music" -> { songPaused = !songPaused; music?.let { m -> runCatching { if (songPaused) m.pause() else if (!paused && ready) m.start() } } }
                "secs" -> secs = v.toInt().coerceIn(2, 120)
                "stop" -> stop()
            }
            changed()
        }
        return ""
    }

    /** Moves to another photo. The screen asks for this when a photo has been shown long enough. */
    fun step(d: Int) {
        if (photos.isEmpty()) return
        index = (index + d + photos.size) % photos.size
        changed()
    }

    private fun pause(p: Boolean) {
        paused = p
        music?.let { m -> runCatching { if (p) m.pause() else if (!songPaused && ready) m.start() } }
        if (!p && music == null && songs.isNotEmpty()) { musicFails = 0; gaveUp = false; nextSong(0) }
    }

    private fun position(): Long = music?.takeIf { ready }?.let { runCatching { it.currentPosition.toLong() }.getOrNull() } ?: 0
    private fun length(): Long = music?.takeIf { ready }?.let { runCatching { it.duration.toLong() }.getOrNull() }?.takeIf { it > 0 } ?: 0

    private fun seek(ms: Long) {
        val m = music?.takeIf { ready } ?: return
        val len = length()
        runCatching { m.seekTo(ms.coerceIn(0, if (len > 0) len - 500 else Long.MAX_VALUE).toInt()) }
    }

    fun stop() = main.post {
        if (!on) return@post
        on = false; stopMusic(); photos = emptyList(); songs = emptyList()
        Log.add("slideshow ended")
        changed()
    }

    /** The phone is back: music that gave up while it was away starts again. */
    fun sourceBack(id: String) = main.post { if (on && id == dev && music == null && songs.isNotEmpty()) { musicFails = 0; gaveUp = false; nextSong(0) } }

    // ---- music ----

    private fun stopMusic() { music?.let { runCatching { it.release() } }; music = null; ready = false; main.removeCallbacks(tick) }

    private val tick = object : Runnable {
        override fun run() { if (on && music != null) { changed(); main.postDelayed(this, 1000) } }
    }

    private fun nextSong(d: Int) {
        stopMusic()
        if (songs.isEmpty() || !on) return
        song = if (song < 0) 0 else (song + d + songs.size) % songs.size
        val s = songs[song]
        val u = url(s.path) ?: return retry()
        val m = MediaPlayer()
        music = m
        runCatching {
            m.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            m.setDataSource(u)
            m.setOnPreparedListener {
                if (music === it) {
                    ready = true; musicFails = 0; gaveUp = false
                    if (!paused && !songPaused) it.start()
                    main.removeCallbacks(tick); main.post(tick)
                }
            }
            m.setOnCompletionListener { if (music === it) nextSong(1) }
            m.setOnErrorListener { p, what, extra -> if (music === p) { Log.add("song ${s.title.take(60)} did not play ($what/$extra)"); retry() }; true }
            m.prepareAsync()
        }.onFailure { Log.add("song ${s.title.take(60)} did not play: $it"); retry() }
        changed()
    }

    /** Goes on to the next song after a moment; gives up when none plays, so a phone that left does not make it spin. */
    private fun retry() {
        stopMusic()
        if (++musicFails > minOf(songs.size, 5)) { gaveUp = true; Log.add("music stopped: the songs cannot be reached"); changed(); return }
        main.postDelayed({ if (on && music == null) nextSong(1) }, 2000)
    }

    private fun changed() {
        snapshot = if (!on) JSONObject().put("on", false) else {
            val s = songs.getOrNull(song)
            JSONObject().put("on", true).put("mode", if (musicOnly) "music" else "photos")
                .put("index", index).put("count", photos.size).put("paused", paused).put("secs", secs)
                .put("song", s?.title ?: "").put("artist", s?.artist ?: "").put("songPath", s?.path ?: "").put("songIndex", song).put("songs", songs.size)
                .put("next", songs.getOrNull((song + 1) % maxOf(1, songs.size))?.takeIf { songs.size > 1 }?.title ?: "")
                .put("musicOn", music != null && !songPaused).put("loading", music != null && !ready).put("lost", gaveUp)
                .put("pos", position()).put("dur", length())
        }
        screen?.invoke()
        onChange()
    }

    /** The song now playing, for the screen. */
    fun current(): Song? = songs.getOrNull(song)
}
