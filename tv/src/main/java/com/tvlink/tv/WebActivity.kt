package com.tvlink.tv

import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast

/**
 * A web page on the TV, opened from the phone. Runs in a process of its own (":web") that ends when the page is
 * closed, so the web engine's memory comes back. Videos a page links to play in TV Link's own player.
 */
class WebActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private var full: View? = null
    private var fullDone: WebChromeClient.CustomViewCallback? = null
    /** Showing a live TV channel's web page: its video fills the screen, up and down change channel. */
    private var channel = false
    @Volatile private var agent = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (intent.getBooleanExtra("close", false)) { finish(); return } // nothing to close: no web engine started for that
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        web = WebView(this)
        root.addView(web, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)
        web.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true; databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true; useWideViewPort = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // Sites treat "wv" (an app's web view) as a lesser browser; this is a browser.
            userAgentString = userAgentString.replace("; wv", "")
            agent = userAgentString
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(Bridge(), "TVLink")
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(v: WebView, url: String?) { v.evaluateJavascript(CATCH, null); if (channel) v.evaluateJavascript(FILL, null) }
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? =
                if (passFix(r)) runCatching { pass(r) }.onFailure { tell("browser: stream pass not fixed: $it") }.getOrNull() else null
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                val u = r.url
                if (isVideo(u)) { play(u); return true }
                return u.scheme?.lowercase() !in setOf("http", "https") // app links (intent:, market:) go nowhere on this TV
            }
        }
        web.setDownloadListener { url, _, _, mime, _ ->
            val u = Uri.parse(url)
            if (mime.orEmpty().startsWith("video/") || isVideo(u)) play(u) else Toast.makeText(this, "The TV cannot keep files from the web", Toast.LENGTH_SHORT).show()
        }
        web.webChromeClient = object : WebChromeClient() {
            // A video's full screen button: the video fills the TV.
            override fun onShowCustomView(v: View, done: CustomViewCallback) {
                full?.let { root.removeView(it) }
                full = v; fullDone = done
                root.addView(v, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)); web.visibility = View.GONE
            }
            override fun onHideCustomView() {
                full?.let { root.removeView(it) }; full = null; fullDone = null; web.visibility = View.VISIBLE
            }
        }
        val engine = WebView.getCurrentWebViewPackage()
        tell("browser opened with web engine ${engine?.packageName} ${engine?.versionName}")
        open(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); open(i) }

    private fun open(i: Intent) {
        if (i.getBooleanExtra("close", false)) { finish(); return }
        channel = i.getBooleanExtra("channel", false)
        i.getStringExtra("name")?.let { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
        i.getStringExtra("url")?.let { web.loadUrl(it) }
        if (channel) {
            // Pages build their player late: keep filling the screen with the video for a while.
            for (t in listOf(2500L, 5000L, 9000L, 15000L)) web.postDelayed({ if (channel) web.evaluateJavascript(FILL, null) }, t)
        }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (channel && e.action == KeyEvent.ACTION_DOWN) {
            val d = when (e.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> 1
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> -1
                else -> 0
            }
            if (d != 0) { if (e.repeatCount == 0) sendBroadcast(Intent(this, WebReceiver::class.java).putExtra("zap", d)); return true }
        }
        return super.dispatchKeyEvent(e)
    }

    /**
     * BTV's site hands out its stream pass as cookies marked "SameSite=None", which this TV's web engine (Chrome 66)
     * refuses, so its player never starts. For that one request the TV fetches the pass itself and keeps the cookies
     * without that mark: the same pass the site gives every visitor, kept the way newer browsers keep it.
     */
    private fun passFix(r: WebResourceRequest) = r.method == "GET" && r.url.host.orEmpty().endsWith("btvlive.gov.bd") && r.url.path.orEmpty().endsWith("/api/cfToken")

    private fun pass(r: WebResourceRequest): WebResourceResponse {
        val url = r.url.toString(); val jar = CookieManager.getInstance()
        val con = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 15_000
            r.requestHeaders.forEach { (k, v) -> if (!k.equals("Cookie", true)) setRequestProperty(k, v) }
            setRequestProperty("User-Agent", agent)
            jar.getCookie(url)?.let { setRequestProperty("Cookie", it) }
        }
        try {
            val code = con.responseCode
            val none = Regex(";\\s*SameSite=None", RegexOption.IGNORE_CASE)
            con.headerFields.filterKeys { it != null && it.equals("Set-Cookie", true) }.values.flatten().forEach { jar.setCookie(url, it.replace(none, "")) }
            jar.flush()
            val body = (if (code < 400) con.inputStream else con.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            val type = con.contentType.orEmpty()
            val headers = con.headerFields.filterKeys { it != null && !it.equals("Set-Cookie", true) && !it.equals("Content-Length", true) && !it.equals("Content-Encoding", true) && !it.equals("Transfer-Encoding", true) }
                .mapValues { it.value.joinToString(", ") }
            return WebResourceResponse(type.substringBefore(';').trim().ifEmpty { "application/json" }, Regex("charset=([\\w-]+)").find(type)?.groupValues?.get(1) ?: "utf-8",
                code, con.responseMessage?.ifEmpty { null } ?: "OK", headers, java.io.ByteArrayInputStream(body))
        } finally { con.disconnect() }
    }

    /** A link straight to a video file: TV Link's player plays it, better than a web page can. */
    private fun isVideo(u: Uri) = u.scheme?.lowercase() in setOf("http", "https") &&
        u.path.orEmpty().substringAfterLast('.', "").lowercase() in setOf("mp4", "mkv", "webm", "avi", "mov", "m4v", "ts", "m3u8", "flv", "3gp", "mpd", "wmv", "mpg", "mpeg")

    private fun play(u: Uri) = play(listOf(u.toString()))

    /** Videos go to TV Link's player: the first plays now, the rest (the next episodes in a list) follow it. */
    private fun play(urls: List<String>) {
        val ok = urls.map { Uri.parse(it) }.filter { isVideo(it) }.distinct().take(100)
        if (ok.isEmpty()) return
        sendBroadcast(Intent(this, WebReceiver::class.java).putStringArrayListExtra("play", ArrayList(ok.map { it.toString() })))
    }

    /** What the page script calls. */
    private inner class Bridge {
        @android.webkit.JavascriptInterface fun play(json: String) {
            val a = runCatching { org.json.JSONArray(json) }.getOrNull() ?: return
            val list = (0 until minOf(a.length(), 200)).map { a.optString(it) }
            runOnUiThread { play(list) }
        }
    }

    private fun tell(s: String) { sendBroadcast(Intent(this, WebReceiver::class.java).putExtra("log", s)) }

    @Deprecated("Back on the remote")
    override fun onBackPressed() {
        when {
            channel -> finish() // Back leaves the channel, not just the page
            full != null -> fullDone?.onCustomViewHidden() ?: run { full?.let { root.removeView(it) }; full = null; web.visibility = View.VISIBLE }
            web.canGoBack() -> web.goBack()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    override fun onPause() { super.onPause(); web.onPause() }
    override fun onResume() { super.onResume(); web.onResume() }

    override fun onDestroy() {
        if (!::web.isInitialized) { super.onDestroy(); return }
        if (channel) sendBroadcast(Intent(this, WebReceiver::class.java).putExtra("closed", true))
        runCatching { root.removeAllViews(); web.destroy() }
        super.onDestroy()
        // The whole web engine goes, so its memory is free for the player again.
        if (isFinishing) android.os.Process.killProcess(android.os.Process.myPid())
    }

    companion object {
        /**
         * Put on every page: a tap on a link to a video file, or a page's own video player starting a video file,
         * plays it in TV Link's player instead, with the video links after it on the page. Videos that are not files
         * (YouTube, Facebook: "blob:" streams) stay on the page.
         */
        private const val CATCH = """(function(){
if (window.__tvlink) return; window.__tvlink = 1;
var V = /\.(mp4|mkv|webm|avi|mov|m4v|ts|m3u8|flv|3gp|mpd|wmv|mpg|mpeg)$/i;
function vid(h){ try { var u = new URL(h, location.href); return /^https?:$/.test(u.protocol) && V.test(u.pathname) ? u.href : null } catch(e) { return null } }
function from(first){ var all = [], seen = {}; document.querySelectorAll('a[href]').forEach(function(a){ var h = vid(a.getAttribute('href')); if (h && !seen[h]) { seen[h] = 1; all.push(h) } });
  var i = all.indexOf(first); return i < 0 ? [first] : all.slice(i) }
document.addEventListener('click', function(e){ var a = e.target.closest && e.target.closest('a[href]'); if (!a) return; var h = vid(a.getAttribute('href')); if (!h) return;
  e.preventDefault(); e.stopImmediatePropagation(); TVLink.play(JSON.stringify(from(h))) }, true);
document.addEventListener('play', function(e){ var v = e.target, h = v && vid(v.currentSrc || v.src || ''); if (!h) return; v.pause(); TVLink.play(JSON.stringify(from(h))) }, true);
})();"""

        /**
         * For channel pages: the biggest video on the page fills the screen, with sound, above everything else.
         * Done by styling (not the full screen button), which pages cannot refuse.
         */
        private const val FILL = """(function(){
function fill(){
var vs = document.querySelectorAll('video'), v = null, a = -1;
for (var i = 0; i < vs.length; i++) { var r = vs[i].getBoundingClientRect(), s = r.width * r.height + (vs[i].readyState > 0 ? 1e7 : 0); if (s > a) { a = s; v = vs[i] } }
if (!v) return;
if (!document.getElementById('__tvfill')) { var st = document.createElement('style'); st.id = '__tvfill';
  st.textContent = 'html,body{overflow:hidden!important;background:#000!important} body *{visibility:hidden!important} video[data-tvfill]{visibility:visible!important}';
  (document.head || document.documentElement).appendChild(st) }
var old = document.querySelectorAll('video[data-tvfill]'); for (var j = 0; j < old.length; j++) if (old[j] !== v) old[j].removeAttribute('data-tvfill');
v.setAttribute('data-tvfill', '1');
function set(e, k, val) { e.style.setProperty(k, val, 'important') }
for (var e = v.parentElement; e && e !== document.documentElement; e = e.parentElement) { set(e, 'transform', 'none'); set(e, 'filter', 'none'); set(e, 'contain', 'none'); set(e, 'z-index', 'auto'); set(e, 'opacity', '1') }
var css = {position: 'fixed', top: '0', left: '0', right: '0', bottom: '0', width: '100vw', height: '100vh', 'max-width': 'none', 'max-height': 'none', margin: '0', 'z-index': '2147483647', background: '#000', 'object-fit': 'contain'};
for (var k in css) set(v, k, css[k]);
if (v.muted) v.muted = false; if (v.volume < 1) v.volume = 1;
if (v.paused) { var p = v.play(); if (p && p.catch) p.catch(function(){}) }
}
fill(); if (!window.__tvfillTimer) window.__tvfillTimer = setInterval(fill, 3000);
})();"""

        fun channel(c: Context, url: String, name: String) =
            c.startActivity(Intent(c, WebActivity::class.java).putExtra("url", url).putExtra("channel", true).putExtra("name", name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        fun open(c: Context, url: String) =
            c.startActivity(Intent(c, WebActivity::class.java).putExtra("url", url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        fun close(c: Context) =
            c.startActivity(Intent(c, WebActivity::class.java).putExtra("close", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }
}

/** In the main process: plays video links from the browser, and keeps its log lines. */
class WebReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        i.getStringExtra("log")?.let { Log.add(it.take(300)) }
        if (i.getBooleanExtra("closed", false)) Live.webOn = false
        i.getIntExtra("zap", 0).takeIf { it != 0 }?.let { Playback.zap(c, it); return }
        val urls = i.getStringArrayListExtra("play")?.filter { it.length < 8000 && Uri.parse(it).scheme?.lowercase() in setOf("http", "https") }?.take(100) ?: return
        if (urls.isEmpty()) return
        Log.add("browser: playing ${urls[0].take(120)}" + if (urls.size > 1) " and ${urls.size - 1} after it" else "")
        Queue.add(urls.map { u -> Item(Queue.newId(), u, Uri.parse(u).lastPathSegment?.substringBeforeLast('.')?.take(300) ?: "Video", 0, u, "", "", "TV browser") }, "now")
        Playback.load(c)
    }
}
