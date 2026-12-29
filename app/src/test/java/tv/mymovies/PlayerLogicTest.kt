package tv.mymovies

import org.junit.Assert.assertEquals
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

    @Test fun skipGrowsWhileHeld() {
        assertEquals(listOf(10, 30, 60), listOf(0, 10, 40).map(PlayerLogic::skipStep))
    }

    @Test fun formatsTimes() {
        assertEquals("1:11:02", PlayerLogic.clock(4262.0))
        assertEquals("0:09", PlayerLogic.clock(9.7))
    }
}
