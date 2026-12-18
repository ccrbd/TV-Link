package com.tvlink.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class SubMatchTest {
    private val yify = "Mission.Impossible.Ghost.Protocol.2011.720p.BrRip.x264.YIFY.mp4"

    @Test fun sameName() = assertEquals(listOf("Film.srt", "Film.en.srt"), SubFolders.matching("Film.mp4", listOf("Film.mp4", "Other.mp4", "Film.srt", "Film.en.srt", "Other.srt")))

    @Test fun onlyVideoInFolder() = assertEquals(listOf("English.srt"), SubFolders.matching(yify, listOf(yify, "English.srt", "README.txt")))

    @Test fun startsLikeIt() = assertEquals(listOf("Mission Impossible Ghost Protocol 2011 English.srt"),
        SubFolders.matching(yify, listOf(yify, "Other.Film.mkv", "Mission Impossible Ghost Protocol 2011 English.srt", "Other.Film.srt")))

    @Test fun nothingForOthers() = assertEquals(emptyList<String>(), SubFolders.matching("Holiday.mp4", listOf("Holiday.mp4", "Party.mp4", "Party.srt")))
}

class SubMatchTest2 {
    @Test fun titleWords() = assertEquals(listOf("Space Trip 2011 English.srt"),
        SubFolders.matching("Space.Trip.2011.720p.BrRip.x264.mp4", listOf("Space.Trip.2011.720p.BrRip.x264.mp4", "Other.Movie.2019.mp4", "Space Trip 2011 English.srt")))
    @Test fun episodesKeptApart() = assertEquals(listOf("Show.S01E02.srt"),
        SubFolders.matching("Show.S01E02.720p.mkv", listOf("Show.S01E01.720p.mkv", "Show.S01E02.720p.mkv", "Show.S01E01.srt", "Show.S01E02.srt")))
    @Test fun shortTitle() = assertEquals(listOf("Space Trip.srt"),
        SubFolders.matching("Space.Trip.2011.720p.mp4", listOf("Space.Trip.2011.720p.mp4", "Other.mp4", "Space Trip.srt")))
}
