package com.tvlink.tv

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

class LogicTest {
    private fun item(n: String) = Item(n, "k$n", "Title $n", 1000, "http://x/$n", "", "", "me")
    private fun order() = Queue.json().getJSONArray("items").let { a -> (0 until a.length()).joinToString("") { a.getJSONObject(it).getString("id") } }
    private val cur get() = Queue.current()?.id

    @Before fun clean() { Queue.init(null); Positions.init(null) }

    @Test fun addingKeepsTheRestOfTheQueue() {
        Queue.add(listOf(item("a"), item("b")), "now"); assertEquals("a", cur)
        Queue.add(listOf(item("c")), "end"); Queue.add(listOf(item("d")), "next"); assertEquals("adbc", order()); assertEquals("a", cur)
        Queue.add(listOf(item("e")), "now"); assertEquals("aedbc", order()); assertEquals("e", cur)
    }
    @Test fun anotherChoiceOnTheTvDropsTheEpisodesThatCameAlong() {
        Queue.add(listOf(item("a"), item("b"), item("c")).onEach { it.along = it.id != "a" }, "now"); Queue.add(listOf(item("x")), "end"); Queue.step(1)
        Queue.dropAlong(); assertEquals("abx", order()); assertEquals("b", cur)
    }
    @Test fun stepsStopAtBothEnds() {
        Queue.add(listOf(item("a"), item("b")), "now")
        assertFalse(Queue.step(-1)); assertTrue(Queue.step(1)); assertFalse(Queue.step(1)); assertEquals("b", cur)
    }
    @Test fun movingKeepsTheCurrentVideo() {
        Queue.add(listOf(item("a"), item("b"), item("c"), item("d")), "now"); Queue.jump("b")
        assertTrue(Queue.move("d", "a")); assertEquals("dabc", order()); assertEquals("b", cur)
        assertTrue(Queue.move("d", "")); assertEquals("abcd", order())
        assertTrue(Queue.move("a", "d")); assertEquals("bcad", order())
        assertFalse(Queue.move("a", "a")); assertFalse(Queue.move("x", "a")); assertFalse(Queue.move("a", "x")); assertEquals("bcad", order())
    }
    @Test fun removingTheCurrentGoesToTheNext() {
        Queue.add(listOf(item("a"), item("b"), item("c"), item("d")), "now"); Queue.jump("b")
        assertFalse(Queue.remove(setOf("a"))); assertEquals("b", cur)
        assertTrue(Queue.remove(setOf("b", "c"))); assertEquals("d", cur); assertEquals("d", order())
        assertTrue(Queue.remove(setOf("d"))); assertNull(cur)
        assertFalse(Queue.remove(setOf("zz")))
    }
    @Test fun playedVideosAreTrimmedAndSizeIsLimited() {
        Queue.add((1..100).map { item("i$it") }, "now"); Queue.jump("i90"); assertEquals("i90", cur)
        assertEquals(41, Queue.json().getJSONArray("items").length())
        assertEquals(959, Queue.add((1..1500).map { item("n$it") }, "end")); assertEquals(0, Queue.add(listOf(item("z")), "end"))
    }
    @Test fun queueAndPositionsSurviveARestart() {
        val d = createTempDir(); val q = File(d, "q.json"); val p = File(d, "p.json")
        Queue.init(q); Positions.init(p); Queue.add(listOf(item("a"), item("b")), "now"); Queue.jump("b"); Positions.put("kb", 90_000, 600_000)
        Thread.sleep(500); Queue.init(q); Positions.init(p)
        assertEquals("ab", order()); assertEquals("b", cur); assertEquals(87_000, Positions.resume("kb"))
        q.writeText("{broken"); Queue.init(q); assertEquals("", order()); d.deleteRecursively()
    }
    @Test fun resumeSkipsTheStartAndTheEnd() {
        Positions.put("a", 10_000, 600_000); assertEquals(0, Positions.resume("a"))
        Positions.put("a", 595_000, 600_000); assertEquals(0, Positions.resume("a"))
        Positions.put("a", 300_000, 0); assertEquals(297_000, Positions.resume("a")); assertEquals(0, Positions.resume("none"))
        repeat(3100) { Positions.put("x$it", 50_000, 100_000) }; assertEquals(3000, Positions.json().length()); assertEquals(0, Positions.resume("a"))
    }
    @Test fun aLostPhoneIsWaitedFor() {
        val r = Recovery(true); var t = 1000L
        repeat(50) { assertTrue(r.next(Probe.UNREACHABLE, 5000, t) is Recovery.Step.Wait); t += 5000 }
        assertTrue(r.next(Probe.OK, 5000, t) is Recovery.Step.Again)
        assertTrue(r.next(Probe.UNREACHABLE, 5000, t + 31 * 60_000) is Recovery.Step.GiveUp)
    }
    @Test fun aBrokenVideoIsNotRetriedForever() {
        val r = Recovery(false)
        assertFalse((r.next(Probe.OK, 0, 1) as Recovery.Step.Again).software); assertTrue((r.next(Probe.OK, 0, 2) as Recovery.Step.Again).software)
        assertTrue(r.next(Probe.OK, 0, 3) is Recovery.Step.GiveUp)
        val s = Recovery(false); repeat(2) { s.next(Probe.OK, 600_000, 1) }; assertSame(Recovery.Step.Ended, s.next(Probe.OK, 600_000, 3))
    }
    @Test fun progressStartsTheCountAgain() {
        val r = Recovery(true); for (i in 1..20L) assertTrue(r.next(Probe.OK, i * 10_000, i) is Recovery.Step.Again)
    }
    @Test fun probeReadsTheAnswer() {
        val slow = java.net.ServerSocket(0); val at = "http://127.0.0.1:${slow.localPort}/a.mkv"
        assertFalse(Probe.off(at)); slow.close(); assertTrue(Probe.off(at)) // takes connections but says nothing: slow, not off
        assertEquals(Probe.GONE, Probe.of(404, null)); assertEquals(Probe.REFUSED, Probe.of(403, null)); assertEquals(Probe.UNREACHABLE, Probe.of(503, null))
        assertEquals(Probe.WEBPAGE, Probe.of(200, "text/html; charset=utf-8")); assertEquals(Probe.OK, Probe.of(206, "video/mp4")); assertEquals(Probe.OK, Probe.of(200, null))
    }
    @Test fun subtitleText() {
        assertTrue(Subtitles.looksLikeText("1\n00:00:01,000 --> 00:00:02,000\nHello\n".toByteArray()))
        assertTrue(Subtitles.looksLikeText("\uFEFF1\n00:00:01,000 --> 00:00:02,000\nআমি\n".toByteArray()))
        assertFalse(Subtitles.looksLikeText("<!DOCTYPE html><html>".toByteArray()))
        assertFalse(Subtitles.looksLikeText(byteArrayOf(80, 75, 3, 4, 0, 0, 0, 0, 1, 2)))
        assertFalse(Subtitles.looksLikeText(ByteArray(100)))
    }
    @Test fun subtitleFormats() {
        val srt = "1\r\n00:00:01,000 --> 00:00:02,500\r\n<i>Hello</i>\r\nthere\r\n\r\n2\r\n00:00:03,000 --> 00:00:04,000\r\n{\\an8}আমি\r\n"
        val a = SubText.parse(srt.toByteArray(), "srt")
        assertEquals(2, a.size); assertEquals(1000L, a[0].start); assertEquals(2500L, a[0].end); assertEquals("<i>Hello</i>\nthere", a[0].text); assertEquals("আমি", a[1].text)
        assertEquals("<i>Hello</i>\nthere", SubText.at(a, 1500)); assertEquals("", SubText.at(a, 2700)); assertEquals("", SubText.at(a, 999))

        val vtt = "WEBVTT\n\nNOTE hi\n\nintro\n00:01.200 --> 00:02.000 line:90%\n<v Bob>Hi <c.yellow>you</c>\n\n01:00:00.000 --> 01:00:01.000\nLate"
        val b = SubText.parse(vtt.toByteArray(), "vtt")
        assertEquals(2, b.size); assertEquals(1200L, b[0].start); assertEquals("Hi you", b[0].text); assertEquals(3_600_000L, b[1].start)

        val ass = "[Script Info]\nTitle: x\n\n[V4+ Styles]\nFormat: Name, Fontname\nStyle: Default,Arial\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n" +
            "Dialogue: 0,0:00:05.10,0:00:07.00,Default,,0,0,0,,{\\i1}Odd, comma{\\i0}\\Nnext\n"
        val c = SubText.parse(ass.toByteArray(), "ass")
        assertEquals(1, c.size); assertEquals(5100L, c[0].start); assertEquals("<i>Odd, comma</i>\nnext", c[0].text)

        val dvd = "{1}{1}25.000\n{25}{50}One|Two\n{75}{100}{y:i}Three"
        val d = SubText.parse(dvd.toByteArray(), "sub")
        assertEquals(2, d.size); assertEquals(1000L, d[0].start); assertEquals(2000L, d[0].end); assertEquals("One\nTwo", d[0].text); assertEquals("Three", d[1].text)

        // Old Western files, and UTF-16 files
        val latin = "1\n00:00:01,000 --> 00:00:02,000\nCafé\n".toByteArray(Charsets.ISO_8859_1)
        assertEquals("Café", SubText.parse(latin, "srt")[0].text)
        val wide = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "1\n00:00:01,000 --> 00:00:02,000\nWide\n".toByteArray(Charsets.UTF_16LE)
        assertEquals("Wide", SubText.parse(wide, "srt")[0].text)

        // Two lines at the same time are both shown
        val two = SubText.parse("1\n00:00:01,000 --> 00:00:05,000\nA\n\n2\n00:00:02,000 --> 00:00:03,000\nB\n", "srt")
        assertEquals("A\nB", SubText.at(two, 2500))
    }

    // ---- links the router cannot find ----
    @Test fun dnsAnswersAndHosts() {
        assertEquals("10.1.2.3", Reach.answer("""{"Answer":[{"type":5,"data":"x.y."},{"type":1,"data":"10.1.2.3"}]}"""))
        assertNull(Reach.answer("""{"Status":3}""")); assertNull(Reach.answer("""{"Answer":[{"type":1,"data":"127.0.0.1"}]}"""))
        assertEquals("films.example", Reach.host("https://Films.example/a/b.mkv")); assertNull(Reach.host("http://10.0.0.5/a.mkv")); assertNull(Reach.host("rtsp:nothing"))
    }
    @Test fun piecesOfAStreamAreFoundNextToIt() {
        val b = "https://films.example/live/a.m3u8?x=1"
        assertEquals(b, Reach.wanted(b, "x.m3u8", null)); assertEquals("https://films.example/live/seg%201.ts?t=2", Reach.wanted(b, "seg 1.ts", "t=2"))
    }
    @Test fun answersAreRead() {
        val i = "HTTP/1.1 206 Partial\r\nContent-Length: 5\r\nX: a:b\r\n\r\nhello".byteInputStream()
        val (code, h) = Reach.head(i); assertEquals(206, code); assertEquals("5", h["content-length"]); assertEquals("a:b", h["x"]); assertEquals("hello", i.readBytes().toString(Charsets.UTF_8))
        assertEquals("hello world", Reach.Chunks("5\r\nhello\r\n6;x=1\r\n world\r\n0\r\n\r\n".byteInputStream()).readBytes().toString(Charsets.UTF_8))
        assertThrows(java.io.IOException::class.java) { Reach.Chunks("5\r\nhel".byteInputStream()).readBytes() }
    }
    // ---- dflix ----
    @Test fun pageDataIsRead() {
        val html = "<script>self.__next_f.push([1,\"a:{\\\"initial\\\":[{\\\"id\\\":7,\\\"title\\\":\\\"A \\\\\\\"B\\\\\\\" \\u0026 C\\\"}],\"])</script><p>x</p><script>self.__next_f.push([1,\"\\\"hasMoreInitial\\\":true}\\n\"])</script>"
        val t = Dflix.data(html)
        val a = Dflix.after(t, "\"initial\":") as org.json.JSONArray
        assertEquals("A \"B\" & C", a.getJSONObject(0).getString("title")); assertEquals(true, Dflix.after(t, "\"hasMoreInitial\":")); assertNull(Dflix.after(t, "\"none\":"))
    }
    @Test fun oneAddressForOnePage() {
        fun u(s: String) = Dflix.Address.of(s).url()
        assertEquals("https://dflix.live/movies?order=desc&sort=added", u("https://dflix.live/")); assertEquals(u("https://dflix.live"), u("https://dflix.live/movies/"))
        assertEquals("https://dflix.live/title/12", u("https://dflix.live/watch/12?e=99")); assertEquals("https://dflix.live/title/12?s=2", u("https://dflix.live/title/12?s=2/"))
        assertEquals("https://dflix.live/tv?genre=War%20%26%20Politics&order=desc&sort=rating", u("https://dflix.live/tv?sort=rating&order=desc&genre=War%20%26%20Politics"))
        assertTrue(Dflix.owns("https://dflix.live/tv")); assertFalse(Dflix.owns("https://dflix.live/api/stream/5.mkv")); assertFalse(Dflix.owns("https://other.example/tv")); assertTrue(Dflix.isFile("https://dflix.live/api/stream/5.mkv"))
        assertEquals("Mission X (2011)", Dflix.tidy("Mission X (2011) [imdb-tt1] [WEBDL-1080p] [AAC 5.1] [x264] -Radarr.mkv"))
    }
    @Test fun circlePagesHaveOneAddress() {
        fun a(p: String) = Circle.address("http://hd.circleftp.net/$p")
        assertEquals("movies.html", a("")); assertEquals("movies.html", a("all-movies.html/")); assertEquals("home/movies/2.html", a("home/movies/2.html")); assertEquals("genre/sci-fi/24.html", a("genre/sci-fi/24.html"))
        assertEquals("watch/batman-1989.html", a("watch/batman-1989.html?key=abc")); assertEquals("search?q=love+story&per_page=24", a("search?q=love%20story&per_page=24")); assertEquals("search?q=", a("search?q="))
        assertThrows(IllegalArgumentException::class.java) { a("user/login") }
        assertTrue(Circle.owns("http://hd.circleftp.net/")); assertFalse(Circle.owns("http://hd.circleftp.net/uploads/video_thumb/1.jpg")); assertFalse(Circle.owns("http://files.example/FILE/a.mkv"))
    }
    @Test fun circleCardsAndFilesAreRead() {
        val card = { t: String, u: String, id: Int -> "<div class=\"movie-img\"> <img src=\"http://hd.circleftp.net/uploads/default_image/blank.jpg\" data-src=\"http://hd.circleftp.net/uploads/video_thumb/$id.jpg\" alt=\"$t\"> <a href=\"http://hd.circleftp.net/watch/$u.html\" class=\"ico-play\"></a></div>" }
        val l = Circle.cards(card("Batman &amp; Robin (1997)", "batman-robin-1997", 7555) + card("No Year", "no-year", 3) + card("No Year", "no-year", 3))
        assertEquals(2, l.size); assertEquals("Batman & Robin (1997)", l[0].getString("name")); assertEquals("http://hd.circleftp.net/watch/batman-robin-1997.html", l[0].getString("url"))
        assertEquals("Batman & Robin", l[0].getJSONObject("meta").getString("title")); assertEquals("1997", l[0].getJSONObject("meta").getString("year")); assertEquals("", l[1].getJSONObject("meta").getString("year"))
        val html = "{ src: 'http://f.example/A%20%26%20B%20%5BHin%2BEng%5D.mkv', type: 'x' } <div id=\"download\"><a href=\"http://f.example/A & B [Hin+Eng].mkv\">x</a><a href=\"http://f.example/A &amp; B 2.mp4\">y</a><a href=\"http://f.example/notes.txt\">z</a></div>"
        assertEquals(listOf("http://f.example/A%20%26%20B%20%5BHin%2BEng%5D.mkv", "http://f.example/A%20%26%20B%202.mp4"), Circle.files(html))
        assertEquals("1080p · Dual Audio · Hin+Eng", Circle.note("X (2026) 1080p WEB-DL [Dual Audio] [Hin+Eng] H265.mkv")); assertEquals("a b’s é", Circle.text("<p>a\n <b>b&rsquo;s</b> &#233;</p>"))
        assertNull(Circle.picture("/pic/wrong/12.jpg"))
    }
    // ---- names ----
    @Test fun episodesAreNamedAndSorted() {
        assertEquals("S01E01 · Old Wounds", Lib.episodeName("The Orville (2017) - S01E01 - Old Wounds.mp4")); assertEquals("S01E1071", Lib.episodeKey("One Piece - S01E1071 - X.mkv")); assertEquals("S02E05", Lib.episodeKey("a.show.s2e5.720p.mkv")); assertEquals("", Lib.episodeKey("Film 2011.mkv"))
        assertEquals(listOf("Episode 2", "episode 10", "Episode 010b"), listOf("Episode 010b", "episode 10", "Episode 2").sortedWith(Lib::natural))
    }
    @Test fun titlesAreGuessedForTheSubtitleSearch() {
        assertEquals(Guess("Ahsoka", 1, 1, null), SubSearch.guess("Ahsoka (2023) · S01E01 · Part One: Master")); assertEquals(Guess("Frozen", null, null, 2013), SubSearch.guess("Frozen (2013)")); assertEquals(Guess("The Film", null, null, 2011), SubSearch.guess("The.Film.2011.720p.BrRip.mkv"))
        assertEquals("%016x".format(200_000L), SubSearch.movieHash(200_000, ByteArray(65_536), ByteArray(65_536))); assertNull(SubSearch.movieHash(1000, ByteArray(1), ByteArray(1)))
    }

    @Test fun theKeyboardRowIsWhereAndroidDrawsIt() {
        // Measured on a 1920x1080 screen of 540 dp: two rows, 244 to 292 and 292 to 340.
        val t = PickerRows.tries(540.0, 2, 1)
        assertEquals(316.0 / 540, t[0], 0.001)
        assertEquals(268.0 / 540, PickerRows.tries(540.0, 2, 0)[0], 0.001)
        assertTrue(t.all { it in 0.1..0.95 })
    }

    @Test fun sharedVideosOfYouTubeAndFacebookAreKnown() {
        for (u in listOf("https://youtu.be/aqz-KE-bpKQ?si=abc", "https://www.youtube.com/watch?app=desktop&v=aqz-KE-bpKQ&list=PL1", "https://m.youtube.com/shorts/aqz-KE-bpKQ", "https://youtube.com/live/aqz-KE-bpKQ?feature=share", "https://music.youtube.com/watch?v=aqz-KE-bpKQ"))
            assertEquals(u, "yt:aqz-KE-bpKQ", Clip.of(u)?.key)
        for (u in listOf("https://www.youtube.com/@jamunatvbd/live", "https://m.youtube.com", "https://www.youtube.com/playlist?list=PL1", "https://notyoutube.com/watch?v=aqz-KE-bpKQ", "https://www.facebook.com/somepage", "http://x/film.mkv", "nothing"))
            assertNull(u, Clip.of(u))
        assertEquals(83_000L, Clip.of("https://youtu.be/aqz-KE-bpKQ?t=1m23s")!!.at); assertEquals(90_000L, Clip.time("90")); assertEquals(0L, Clip.time("x"))
        assertEquals("fb:10153231379946729", Clip.of("https://www.facebook.com/facebook/videos/10153231379946729/")?.key)
        assertEquals("fb:10153231379946729", Clip.of("https://m.facebook.com/watch/?v=10153231379946729&ref=sharing")?.key)
        assertEquals("fb:1234567890", Clip.of("https://www.facebook.com/reel/1234567890")?.key)
        assertEquals("fb:s/AbC123", Clip.of("https://www.facebook.com/share/v/AbC123/?mibextid=x")?.key)
        assertEquals("fb:w/AbC123", Clip.of("https://fb.watch/AbC123/")?.key)
    }
    @Test fun aFacebookShareLinkLeadsToItsVideo() {
        val r = Clip.of("https://www.facebook.com/share/r/AbC/")!!
        assertEquals("https://www.facebook.com/reel/1234567890/", Clip.real(r) { "/reel/1234567890/?rdid=1" })
        assertEquals("https://www.facebook.com/reel/1234567890/", Clip.real(r) { "https://www.facebook.com/login/?next=https%3A%2F%2Fwww.facebook.com%2Freel%2F1234567890%2F" })
        assertEquals(r.url, Clip.real(r) { null }); assertEquals(r.url, Clip.real(r) { r.url })
    }

    @Test fun facebookNamesAreCleanedUp() {
        assertEquals("টাকার অবিশ্বাস্য যাত্রা", Clip.facebookTitle("2.1M views · 69K reactions | টাকার অবিশ্বাস্য যাত্রা\n #টাকা #Money #History | Science wave"))
        assertEquals("How to share with just friends.", Clip.facebookTitle("65K views · 1.3K reactions | How to share with just friends. | Facebook"))
        assertEquals("How to share with just friends.", Clip.facebookTitle("How to share with just friends. | Facebook | Facebook"))
        assertEquals("Science wave", Clip.facebookTitle("#a | Science wave | Facebook"))
        assertEquals("Science wave", Clip.facebookTitle("12 views | #a #b | Science wave"))
        assertEquals("Part 1 | Cats", Clip.facebookTitle("1 view | Part 1 | Cats | Zoo"))
        assertEquals("Just a name", Clip.facebookTitle("Just a name"))
        assertEquals("", Clip.facebookTitle("Log in or sign up to view")); assertEquals("", Clip.facebookTitle("Facebook"))
        assertEquals("সো & \"x\" 😀", Clip.og("title", "<meta property=\"og:title\" content=\"&#x9b8;&#x9cb; &amp; &quot;x&quot; &#128512;\" />"))
        assertNull(Clip.og("title", "<meta property=\"og:title\" content=\"half"))
    }
}
