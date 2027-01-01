package tv.mymovies

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerLogicTest {
    @Test fun buildsMovieUrlFromAnyServerForm() {
        for (s in listOf("myurl", "https://myurl/", "https://myurl/movies", "https://myurl/movies/{tmdbId}"))
            assertEquals("https://myurl/movies/786892", PlayerLogic.movieUrl(s, "786892"))
        assertEquals("https://myurl/movie/1", PlayerLogic.movieUrl("https://myurl/movie", "1"))
        assertEquals("http://192.168.1.5:8080/movies/1", PlayerLogic.movieUrl("192.168.1.5:8080", "1"))
    }

    @Test fun pageStaysOnTheServersDomain() {
        val home = "https://films.example.com/movies/1"
        for (u in listOf("https://films.example.com/a.js?x=|", "https://cdn.films.example.com/v.mp4", "blob:https://films.example.com/1", "data:text/plain,x"))
            assertEquals(u, true, PlayerLogic.sameSite(u, home))
        for (u in listOf("https://example.com/", "https://evilfilms.example.com/", "https://films.example.com.evil.net/", "https://films.example.com@evil.net/", "http://"))
            assertEquals(u, false, PlayerLogic.sameSite(u, home))
    }

    @Test fun namesTracks() {
        assertEquals(listOf("4K", "1080p", "720p"), listOf(3840 to 1600, 1920 to 800, 1280 to 536).map { PlayerLogic.quality(it.first, it.second) })
        assertEquals("Spanish", PlayerLogic.track(null, "es", "Track 1"))
        assertEquals("Track 1", PlayerLogic.track("", "und", "Track 1"))
    }

    @Test fun snapsFrameRates() {
        assertEquals(23.976f, PlayerLogic.standardRate(23.976f))
        assertEquals(23.976f, PlayerLogic.standardRate(23.8f))
        assertEquals(24f, PlayerLogic.standardRate(24.2f))
        assertEquals(23.976f, PlayerLogic.standardRate(22.8f))
        assertEquals(29.97f, PlayerLogic.standardRate(29.97f))
        assertEquals(30f, PlayerLogic.standardRate(30f))
        assertEquals(59.94f, PlayerLogic.standardRate(59.94f))
        assertEquals(60f, PlayerLogic.standardRate(60.1f))
        assertEquals(0f, PlayerLogic.standardRate(0f))
    }

    @Test fun namesAudioDelayBothWays() {
        assertEquals("Off", PlayerLogic.audioDelayLabel(0))
        assertEquals("120 ms earlier", PlayerLogic.audioDelayLabel(120))
        assertEquals("40 ms later", PlayerLogic.audioDelayLabel(-40))
    }

    @Test fun namesSubtitleDelayBothWays() {
        assertEquals("Off", PlayerLogic.subtitleDelayLabel(0))
        assertEquals("0.25 s later", PlayerLogic.subtitleDelayLabel(250))
        assertEquals("10 s earlier", PlayerLogic.subtitleDelayLabel(-10_000))
    }

    @Test fun blocksTrackersButNotFilms() {
        for (h in listOf("doubleclick.net", "www.google-analytics.com", "STATS.G.DOUBLECLICK.NET")) assertTrue(h, PlayerLogic.isTracker(h))
        for (h in listOf(null, "", "localhost", "notdoubleclick.net", "google.com", "cdn.example.com", "image.tmdb.org")) assertFalse("$h", PlayerLogic.isTracker(h))
    }

    @Test fun skipGrowsWhileHeld() {
        assertEquals(listOf(10, 30, 60), listOf(0, 10, 40).map(PlayerLogic::skipStep))
        assertEquals(listOf(5, 30, 60), listOf(0, 10, 40).map { PlayerLogic.skipStep(it, 5) })
        assertEquals(listOf(30, 30, 60), listOf(0, 10, 40).map { PlayerLogic.skipStep(it, 30) })
    }

    @Test fun retriesDropsButNotBadFiles() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, null), (0..3).map { PlayerLogic.retryDelayMs(2001, it) })
        assertEquals(listOf(500L, null), (0..1).map { PlayerLogic.retryDelayMs(4003, it) })
        for (code in listOf(2004, 2005, 2007, 3003, 4005)) assertEquals(null, PlayerLogic.retryDelayMs(code, 0))
    }

    @Test fun backBufferLeavesRoomForHighBitrates() {
        for (mb in listOf(192L, 256L, 384L, 512L, 1024L)) {
            val m = PlayerLogic.memory(mb shl 20)
            val behind = 80_000_000L / 8 * m.behindMs / 1000 // an 80 Mbps film
            assertEquals("$mb MB heap", true, behind < m.bytes && m.bytes < (mb shl 20))
        }
    }

    @Test fun formatsTimes() {
        assertEquals("1:11:02", PlayerLogic.clock(4262.0))
        assertEquals("0:09", PlayerLogic.clock(9.7))
    }

    @Test fun addsAndReplacesPageParams() {
        val params = linkedMapOf("autoplay" to "true", "title" to "false", "startAt" to "60")
        assertEquals("https://vidora.ac/movie/1?autoplay=true&title=false&startAt=60",
            PlayerLogic.withParams("https://vidora.ac/movie/1", params))
        assertEquals("https://vidora.ac/movie/1?keep=1&startAt=120#x",
            PlayerLogic.withParams("https://vidora.ac/movie/1?keep=1&startAt=60#x", mapOf("startAt" to "120")))
        assertEquals("https://vidora.ac/movie/1?sub_file=https%3A%2F%2Fexample.com%2Fa.vtt",
            PlayerLogic.withParams("https://vidora.ac/movie/1", mapOf("sub_file" to "https://example.com/a.vtt")))
    }

    @Test fun mergesPageProgressByTimeAndFinishes() {
        assertEquals(PlayerLogic.ProgressChange.SAVE, PlayerLogic.progressChange(false, 0, 100.0, 1000.0, 50))
        assertEquals(PlayerLogic.ProgressChange.IGNORE, PlayerLogic.progressChange(true, 100, 100.0, 1000.0, 50))
        assertEquals(PlayerLogic.ProgressChange.SAVE, PlayerLogic.progressChange(true, 100, 200.0, 1000.0, 150))
        assertEquals(PlayerLogic.ProgressChange.CLEAR, PlayerLogic.progressChange(true, 100, 970.0, 1000.0, 150))
        assertEquals(PlayerLogic.ProgressChange.IGNORE, PlayerLogic.progressChange(false, 0, 10.0, 1000.0, 150))
        assertEquals(PlayerLogic.ProgressChange.IGNORE, PlayerLogic.progressChange(false, 0, 100.0, 0.0, 150))
    }
}
