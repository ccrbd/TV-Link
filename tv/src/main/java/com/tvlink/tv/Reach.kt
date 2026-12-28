package com.tvlink.tv

import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Plays links to sites the home router cannot find. Many routers hide a public name that leads to a private address,
 * and that is how some internet providers run their own film servers. Only when the router has no answer, a public DNS
 * is asked (over https, by its number). The player cannot be told an address for a name, so it then gets the video
 * from this TV itself (http://127.0.0.1/w/…), which fetches it from the site. The site's certificate is still checked.
 */
object Reach {
    private const val KEEP_MS = 30 * 60_000L // then the router is asked again: it may have been set right
    private const val CONNECT_MS = 8000
    private const val READ_MS = 25_000
    private class Found(val ip: String, val at: Long)
    private val found = ConcurrentHashMap<String, Found>()
    private val links = ArrayList<String>()

    /** The address the player should use for a link, when its site is already known to need this. */
    fun known(url: String): String? = host(url)?.let { if (fresh(it) != null) address(url) else null }

    /** Looks for the link's site. An address for the player when only the public DNS knows it, else null. Takes time. */
    fun find(url: String): String? {
        return if (hidden(url)) address(url) else null
    }

    /** True when the router does not know the link's site but the public DNS does. Takes time. */
    fun hidden(url: String): Boolean {
        val h = host(url) ?: return false
        if (fresh(h) != null) return true
        val ip = look(h) ?: return false
        Log.add("the router does not know $h, the public DNS does: getting it through this TV")
        found[h] = Found(ip, now())
        return true
    }

    /** Opens a web address, also one the router does not know. The caller closes the body. */
    fun open(url: String, range: String? = null): Reply {
        if (hidden(url)) return get(url, range)
        var u = url
        repeat(6) {
            val c = URL(u).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = CONNECT_MS; c.readTimeout = READ_MS; c.instanceFollowRedirects = false
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 9) TV Link")
                range?.let { c.setRequestProperty("Range", it) }
                val code = c.responseCode
                if (code in 301..308 && code != 304) { u = URL(URL(u), c.getHeaderField("Location") ?: throw IOException("moved, but not said where")).toString(); c.disconnect(); return@repeat }
                val h = HashMap<String, String>(); c.headerFields.forEach { (k, v) -> if (k != null) h[k.lowercase()] = v.last() }
                val body = (if (code >= 400) c.errorStream else c.inputStream) ?: "".byteInputStream()
                return Reply(code, h, object : InputStream() {
                    override fun read() = body.read()
                    override fun read(b: ByteArray, off: Int, len: Int) = body.read(b, off, len)
                    override fun close() { c.disconnect() }
                })
            } catch (e: Exception) { c.disconnect(); throw e }
        }
        throw IOException("too many redirects")
    }

    /** One line of what a site says about a file, without getting the file. */
    fun header(url: String, name: String): String? = open(url, "bytes=0-1").let { r -> r.body.close(); r.headers[name] }

    private fun now() = System.nanoTime() / 1_000_000
    private fun fresh(h: String) = found[h]?.takeIf { now() - it.at < KEEP_MS }?.ip
    private fun byRouter(h: String) = runCatching { InetAddress.getAllByName(h).isNotEmpty() }.getOrDefault(false)

    /** The site's name in a web link; null for other links and for numbers, which need no DNS. */
    fun host(url: String): String? {
        val u = runCatching { URL(url) }.getOrNull() ?: return null
        val h = u.host.orEmpty().lowercase()
        return h.takeIf { '.' in it && ':' !in it && it.any { c -> c in 'a'..'z' } }
    }

    private fun address(url: String): String {
        val n = synchronized(links) { links.indexOf(url).takeIf { it >= 0 } ?: run { links.add(url); links.size - 1 } }
        // The ending helps the player see what kind of video it is.
        val end = URL(url).path.substringAfterLast('/').substringAfterLast('.', "").takeIf { it.matches(Regex("[A-Za-z0-9]{1,5}")) }
        return "http://127.0.0.1:$PORT/w/${Relay.key}/$n/x" + (end?.let { ".$it" } ?: "")
    }

    private val asking = java.util.concurrent.Executors.newCachedThreadPool()

    /**
     * The address of a name the router does not know; null when it does, or when nobody does. Both are asked at once,
     * because some routers take many seconds to say no. The router's own answer counts when it comes in time.
     */
    private fun look(h: String): String? {
        val router = asking.submit(java.util.concurrent.Callable { byRouter(h) })
        val public = asking.submit(java.util.concurrent.Callable { ask(h) })
        val soon = runCatching { router.get(1500, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrNull()
        if (soon == true) return null
        val ip = runCatching { public.get(9, java.util.concurrent.TimeUnit.SECONDS) }.getOrNull()
        return if (soon == null && router.isDone && runCatching { router.get() }.getOrNull() == true) null else ip
    }

    private val tried = HashMap<String, Pair<Long, Boolean>>()
    /** Whether the server of [url] takes a connection now. Takes up to two seconds; the answer holds for a minute. */
    fun up(url: String): Boolean {
        val u = runCatching { URL(url) }.getOrNull() ?: return false
        val port = if (u.port > 0) u.port else u.defaultPort; val k = "${u.host}:$port"
        synchronized(tried) { tried[k]?.takeIf { now() - it.first < 60_000 }?.let { return it.second } }
        val ips = runCatching { if (hidden(url)) listOf(java.net.InetAddress.getByName(fresh(host(url)!!)!!)) else java.net.InetAddress.getAllByName(u.host).toList() }.getOrDefault(emptyList())
        val r = ips.take(4).map { ip -> asking.submit(java.util.concurrent.Callable { runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress(ip, port), 2000) }; true }.getOrDefault(false) }) }
            .any { runCatching { it.get(3, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(false) }
        synchronized(tried) { if (tried.size > 50) tried.clear(); tried[k] = now() to r }
        return r
    }

    private fun ask(h: String): String? {
        for (server in listOf("https://1.1.1.1/dns-query", "https://8.8.8.8/resolve")) runCatching {
            val c = URL("$server?name=$h&type=A").openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 4000; c.readTimeout = 4000; c.setRequestProperty("Accept", "application/dns-json")
                answer(c.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8))
            } finally { c.disconnect() }
        }.getOrNull()?.let { return it }
        return null
    }

    /** The first usable address in a DNS answer; never this TV itself. */
    fun answer(json: String): String? {
        val a = JSONObject(json).optJSONArray("Answer") ?: return null
        return (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optInt("type") == 1 && it.optString("data").matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}")) && !it.optString("data").startsWith("127.") && !it.optString("data").startsWith("0.") }?.optString("data")
    }

    /** What the player asked for: the link itself, or a file named in it (the pieces of a stream). */
    fun wanted(base: String, rest: String, query: String?): String =
        if (rest.matches(Regex("x(\\.[A-Za-z0-9]{1,5})?")) && query.isNullOrEmpty()) base
        else URL(URL(base), rest.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") } + (query?.takeIf { it.isNotEmpty() }?.let { "?$it" } ?: "")).toString()

    class Reply(val code: Int, val headers: Map<String, String>, val body: InputStream)

    /** Asks a site for a file, following redirects. The caller closes the body. */
    private fun get(url: String, range: String?): Reply {
        var u = url
        repeat(6) {
            val r = once(URL(u), range)
            if (r.code !in 301..308 || r.code == 304) return r
            r.body.close()
            u = URL(URL(u), r.headers["location"] ?: throw IOException("moved, but not said where")).toString()
        }
        throw IOException("too many redirects")
    }

    private fun once(u: URL, range: String?): Reply {
        val https = u.protocol.equals("https", true)
        if (!https && !u.protocol.equals("http", true)) throw IOException("not a web address")
        val port = if (u.port > 0) u.port else u.defaultPort
        val h = u.host
        val at = host(u.toString())?.let { n -> fresh(n) ?: look(n)?.also { found[n] = Found(it, now()) } } ?: h
        var s = Socket()
        try {
            s.connect(InetSocketAddress(at, port), CONNECT_MS); s.soTimeout = READ_MS
            if (https) {
                val t = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(s, h, port, true) as SSLSocket
                s = t
                t.startHandshake()
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(h, t.session)) throw IOException("the certificate is not for $h")
            }
            val file = u.file.ifEmpty { "/" }.replace(" ", "%20")
            require(file.none { it < ' ' } && (range == null || range.matches(Regex("bytes=[0-9]*-[0-9]*")))) { "bad address" }
            s.getOutputStream().apply {
                write(("GET $file HTTP/1.1\r\nHost: $h${if (u.port > 0) ":${u.port}" else ""}\r\nUser-Agent: VLC/3.0.20 LibVLC/3.0.20\r\nAccept: */*\r\nConnection: close\r\n" +
                    (range?.let { "Range: $it\r\n" } ?: "") + "\r\n").toByteArray()); flush()
            }
            val i = BufferedInputStream(s.getInputStream(), 64 * 1024)
            val (code, headers) = head(i)
            val sock = s
            val plain = if (headers["transfer-encoding"]?.contains("chunked", true) == true) Chunks(i) else i
            return Reply(code, headers, object : InputStream() {
                override fun read() = plain.read()
                override fun read(b: ByteArray, off: Int, len: Int) = plain.read(b, off, len)
                override fun close() { runCatching { sock.close() } }
            })
        } catch (e: Exception) { runCatching { s.close() }; if (e is IOException) host(u.toString())?.let(found::remove); throw e }
    }

    /** The status and headers of an answer; names in small letters. */
    fun head(i: InputStream): Pair<Int, Map<String, String>> {
        val code = line(i).split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("not a web answer")
        val h = HashMap<String, String>()
        while (h.size < 100) { val l = line(i); if (l.isEmpty()) break; h[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':', "").trim() }
        return code to h
    }

    private fun line(i: InputStream): String {
        val b = StringBuilder()
        while (true) { val c = i.read(); if (c < 0) throw IOException("ended early"); if (c == 10) return b.toString().trimEnd('\r'); if (b.length > 16_000) throw IOException("too long"); b.append(c.toChar()) }
    }

    /** A body sent in pieces, each with its length before it. */
    class Chunks(private val i: InputStream) : InputStream() {
        private var left = 0L; private var first = true; private var done = false
        private fun more(): Boolean {
            if (done) return false
            if (left > 0) return true
            if (!first) line(i)
            first = false
            left = line(i).substringBefore(';').trim().toLongOrNull(16) ?: throw IOException("bad piece")
            if (left == 0L) done = true
            return !done
        }
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!more()) return -1
            val n = i.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw IOException("ended early")
            left -= n; return n
        }
    }

    /** Answers this TV's own player: /w/<key>/<number>/<file>. */
    fun serve(s: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        fun no(st: NanoHTTPD.Response.Status) = NanoHTTPD.newFixedLengthResponse(st, "text/plain", "")
        val p = s.uri.removePrefix("/w/").split('/', limit = 3)
        if (p.size != 3 || !java.security.MessageDigest.isEqual(p[0].toByteArray(), Relay.key.toByteArray())) return no(NanoHTTPD.Response.Status.FORBIDDEN)
        val base = synchronized(links) { p[1].toIntOrNull()?.let(links::getOrNull) } ?: return no(NanoHTTPD.Response.Status.NOT_FOUND)
        val r = try { get(wanted(base, p[2], s.queryParameterString), s.headers["range"]) } catch (e: Exception) {
            Log.add("could not get ${host(base)}: ${e.message ?: e}"); return no(NanoHTTPD.Response.Status.SERVICE_UNAVAILABLE)
        }
        val st = object : NanoHTTPD.Response.IStatus {
            override fun getRequestStatus() = r.code
            override fun getDescription() = "${r.code} -"
        }
        val type = r.headers["content-type"] ?: "application/octet-stream"
        val size = r.headers["content-length"]?.toLongOrNull()?.takeIf { r.headers["transfer-encoding"] == null }
        val a = if (size != null) NanoHTTPD.newFixedLengthResponse(st, type, r.body, size) else NanoHTTPD.newChunkedResponse(st, type, r.body)
        a.setGzipEncoding(false)
        for (n in listOf("Accept-Ranges", "Content-Range", "ETag", "Last-Modified")) r.headers[n.lowercase()]?.let { a.addHeader(n, it) }
        return a
    }
}
