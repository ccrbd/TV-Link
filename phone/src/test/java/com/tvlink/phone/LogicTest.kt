package com.tvlink.phone

import org.junit.Assert.*
import org.junit.Test

class LogicTest {
    @Test fun ranges() {
        assertEquals(0L..99L, byteRange(null, 100))
        assertEquals(10L..99L, byteRange("bytes=10-", 100))
        assertEquals(10L..19L, byteRange("bytes=10-19", 100))
        assertEquals(10L..99L, byteRange("bytes=10-500", 100))
        assertEquals(90L..99L, byteRange("bytes=-10", 100))
        assertEquals(0L..99L, byteRange("bytes=-500", 100))
        assertNull(byteRange("bytes=100-", 100))
        assertNull(byteRange("bytes=20-10", 100))
        val big = 5_000_000_000L
        assertEquals(4_999_999_999L..4_999_999_999L, byteRange("bytes=4999999999-", big))
    }
    @Test fun search() {
        assertTrue(matches("", "Anything"))
        assertTrue(matches("eid dhaka", "Dhaka.Trip_Eid 2026", "Camera"))
        assertTrue(matches("camera eid", "Eid", "Camera"))
        assertTrue(matches("ঈদ", "ঈদ ২০২৬"))
        assertFalse(matches("eid cox", "Eid", "Camera"))
    }
    @Test fun watched() {
        assertTrue(Place(3_590_000, 3_600_000, 0).done)
        assertFalse(Place(600_000, 3_600_000, 0).done)
        assertEquals(0f, Place(5, 0, 0).part)
    }
    @Test fun names() {
        assertEquals(Guess("The Matrix", year = 1999), guess("The.Matrix.1999.1080p.BluRay.x264-YIFY.mkv"))
        assertEquals(Guess("Breaking Bad", 2, 5), guess("Breaking.Bad.S02E05.720p.WEB-DL.mp4"))
        assertEquals(Guess("Friends", 3, 12), guess("Friends - 3x12 - The One"))
        assertEquals(Guess("Inception", year = 2010), guess("Inception (2010) [720p]"))
        assertEquals(Guess("Aynabaji"), guess("Aynabaji 720p"))
        assertEquals(Guess("2012", year = null), guess("2012"))
        assertEquals("Our holiday video", guess("Our holiday video").query)
    }
    @Test fun fingerprint() {
        val size = 200_000
        val data = ByteArray(size) { ((it * 31 + 7) and 0xFF).toByte() }
        assertEquals("5f9fe02060a3cd40", movieHash(size.toLong(), data.copyOfRange(0, 65_536), data.copyOfRange(size - 65_536, size)))
        assertNull(movieHash(100_000, ByteArray(65_536), ByteArray(65_536)))
    }

    @Test fun aStickKnowsItsWay() {
        assertEquals("", stickWay(5f, 5f, 100f)); assertEquals("RIGHT", stickWay(80f, 20f, 100f)); assertEquals("UP", stickWay(-20f, -80f, 100f))
        assertEquals("LEFT", stickWay(-60f, 62f, 100f, "LEFT")); assertEquals("DOWN", stickWay(-40f, 80f, 100f, "LEFT")) // slightly slanted holds, a clear turn turns
        assertEquals("RIGHT", stickWay(32f, 0f, 100f, "RIGHT")); assertEquals("", stickWay(32f, 0f, 100f)); assertEquals("", stickWay(20f, 0f, 100f, "RIGHT"))
    }

    @Test fun linksToOneVideoOfASite() {
        for (u in listOf("https://youtu.be/aqz-KE-bpKQ?si=abc", "https://www.youtube.com/watch?app=desktop&v=aqz-KE-bpKQ", "https://youtube.com/shorts/aqz-KE-bpKQ?feature=share", "https://m.youtube.com/watch?v=aqz-KE-bpKQ&t=5")) assertEquals(u, "YouTube", Clip.site(u))
        for (u in listOf("https://www.facebook.com/share/v/AbC123/", "https://www.facebook.com/share/r/AbC/?mibextid=x", "https://fb.watch/AbC/", "https://www.facebook.com/facebook/videos/10153231379946729/", "https://m.facebook.com/watch/?v=10153231379946729", "https://www.facebook.com/reel/123456")) assertEquals(u, "Facebook", Clip.site(u))
        for (u in listOf("https://www.youtube.com/@x/live", "https://www.youtube.com/playlist?list=PL1", "https://www.facebook.com/page", "https://notyoutube.com/watch?v=aqz-KE-bpKQ", "http://x/a.mkv")) assertNull(u, Clip.site(u))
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
