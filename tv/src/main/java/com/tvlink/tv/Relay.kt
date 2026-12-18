package com.tvlink.tv

import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Plays files that stay on a computer: a web browser cannot serve files, so the player asks this TV for them
 * (http://127.0.0.1/b/…), and the TV asks the browser for each piece over the browser's open connection.
 * Nothing is copied onto the TV, so any size works, and jumping around works.
 *
 * The browser answers a piece with one binary message: 4 bytes request number, 1 byte (0 = here it is,
 * anything else = this page does not have the file), then the bytes.
 *
 * Phones the TV cannot reach directly (for example a phone on a VPN that lets it reach home but not the other way)
 * send their files the same way, at /r/<phone>/<path>. A phone's answer also has the file's size (8 bytes) before
 * the bytes, as its files are not named by size.
 */
object Relay {
    /** The player's password for these addresses; only this TV itself may use them. */
    val key: String = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    private const val PIECE = 512 * 1024
    private const val AHEAD = 4 // pieces asked for before they are needed: keeps far-away computers fast
    // A phone away from home may send slowly (a VPN over mobile data): smaller pieces, fewer asked ahead,
    // so a jump in the video is not stuck behind pieces nobody needs any more.
    private const val PHONE_PIECE = 256 * 1024
    private const val PHONE_AHEAD = 3
    private val pages = ConcurrentHashMap<String, (String) -> Unit>()
    private val waiting = ConcurrentHashMap<Int, CompletableFuture<Piece?>>()
    private val sized = ConcurrentHashMap.newKeySet<Int>()
    private val ids = ConcurrentHashMap<CompletableFuture<Piece?>, Int>()

    /** Tells a sender to skip pieces asked for but no longer wanted (the player jumped or stopped). */
    private fun cancel(dev: String, asked: Collection<CompletableFuture<Piece?>>) {
        val r = asked.mapNotNull { ids[it] }
        if (r.isNotEmpty()) pages[dev]?.invoke(JSONObject().put("t", "cancel").put("r", org.json.JSONArray(r)).toString())
    }

    /** Some bytes of a file, and the file's whole size when the sender told it (-1 if not). */
    class Piece(val bytes: ByteArray, val total: Long)
    /** A phone's file path, as its file server names it: /v/123, /p/45, /s/t0a1b.srt and so on. */
    val PHONE_PATH = Regex("/[a-z]/[A-Za-z0-9._-]{1,100}")
    private val seq = AtomicInteger(1)
    val FILE = Regex("[0-9a-f]{16,64}-[0-9]{1,15}")

    fun attach(dev: String, push: (String) -> Unit) { pages[dev] = push }
    fun detach(dev: String, push: (String) -> Unit) { pages.remove(dev, push) }
    fun online(dev: String) = pages.containsKey(dev)

    /** The address the player uses for a file kept by a browser. */
    fun address(dev: String, path: String) = "http://127.0.0.1:$PORT/b/$dev/${path.removePrefix("/b/")}?k=$key"
    /** The address for a file on a phone that this TV cannot reach directly. */
    fun phoneAddress(dev: String, path: String) = "http://127.0.0.1:$PORT/r/$dev$path?k=$key"

    private fun ask(dev: String, file: String, at: Long, n: Int, phone: Boolean): CompletableFuture<Piece?> {
        val f = CompletableFuture<Piece?>()
        val push = pages[dev] ?: return f.also { it.complete(null) }
        val r = seq.getAndIncrement()
        ids[f] = r
        waiting[r] = f
        if (phone) sized.add(r)
        f.whenComplete { _, _ -> waiting.remove(r); sized.remove(r); ids.remove(f) }
        push(JSONObject().put("t", "read").put("r", r).put("f", file).put("o", at).put("n", n).apply { if (phone) put("x", 1) }.toString())
        return f
    }

    /** A piece from a browser. */
    fun got(b: ByteArray) {
        if (b.size < 5) return
        val r = ((b[0].toInt() and 255) shl 24) or ((b[1].toInt() and 255) shl 16) or ((b[2].toInt() and 255) shl 8) or (b[3].toInt() and 255)
        val f = waiting[r] ?: return
        if (b[4].toInt() != 0) { f.complete(null); return }
        if (r in sized) {
            if (b.size < 13) { f.complete(null); return }
            var total = 0L; for (i in 5 until 13) total = (total shl 8) or (b[i].toLong() and 255)
            f.complete(Piece(b.copyOfRange(13, b.size), total))
        } else f.complete(Piece(b.copyOfRange(5, b.size), -1))
    }

    /** Bytes [from] to [to] (both included) of a file, read ahead piece by piece. */
    fun stream(dev: String, file: String, from: Long, to: Long, first: ByteArray, phone: Boolean = false): InputStream = object : InputStream() {
        private var next = from + first.size // the first byte not yet asked for
        private val asked = ArrayDeque<CompletableFuture<Piece?>>()
        private var cur: ByteArray? = first
        private var pos = 0
        private var closed = false

        private fun fill() {
            while (asked.size < (if (phone) PHONE_AHEAD else AHEAD) && next <= to) {
                val n = minOf((if (phone) PHONE_PIECE else PIECE).toLong(), to - next + 1).toInt()
                asked.add(ask(dev, file, next, n, phone)); next += n
            }
        }

        private fun ready(): Boolean {
            while (cur == null || pos >= cur!!.size) {
                if (closed) throw IOException("closed")
                fill()
                val f = asked.poll() ?: return false
                val b = (try { f.get(25, TimeUnit.SECONDS) } catch (e: Exception) { null })?.bytes
                    ?: throw IOException("the computer with this file did not answer")
                if (b.isEmpty()) throw IOException("the computer sent nothing")
                cur = b; pos = 0
            }
            return true
        }

        override fun read(): Int = if (ready()) cur!![pos++].toInt() and 255 else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!ready()) return -1
            val n = minOf(len, cur!!.size - pos)
            System.arraycopy(cur!!, pos, b, off, n); pos += n
            return n
        }
        override fun available() = cur?.let { it.size - pos } ?: 0
        override fun close() { closed = true; if (phone) cancel(dev, asked); asked.forEach { it.complete(null) }; asked.clear(); cur = null }
    }

    /** The first piece, asked for before answering the player, so a page without the file gets a clear "not found". */
    fun first(dev: String, file: String, at: Long, len: Long, phone: Boolean = false): Piece? =
        try { ask(dev, file, at, minOf((if (phone) PHONE_PIECE else PIECE).toLong(), len).toInt(), phone).get(25, TimeUnit.SECONDS) } catch (e: Exception) { null }

    /** The file's size, which is part of its name: "<id>-<size>". */
    fun size(file: String) = file.substringAfterLast('-').toLongOrNull() ?: 0
}
