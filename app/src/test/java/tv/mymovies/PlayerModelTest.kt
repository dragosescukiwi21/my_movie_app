package tv.mymovies

import android.view.KeyEvent.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetSocketAddress
import com.sun.net.httpserver.HttpServer

class FakeControls : Controls {
    val log = mutableListOf<String>()
    var subs = 0
    var stats = false
    override fun togglePlay() { log += "toggle" }
    override fun seekTo(seconds: Double) { log += "seek ${seconds.toInt()}" }
    override fun subtitlesOn() = subs > 0
    override fun toggleSubtitles() { subs = if (subs > 0) 0 else 1 }
    override fun toggleShowStats() { stats = !stats; log += "stats" }
    override fun retry() { log += "retry" }
    override fun options(page: Page) = when (page) {
        Page.SUBTITLES -> listOf("Off", "English", "Spanish", "French").mapIndexed { i, n -> Option(n, subs == i) { subs = i } }
        Page.QUALITY -> listOf(Option("Auto", true) {}, Option("4K", false) {}, Option("1080p", false) {})
        Page.AUDIO -> listOf(Option("English 5.1", true) {})
        else -> listOf(Option("Normal", true) { log += "$page" }, Option("1.5x", false) {})
    }
}

@RunWith(RobolectricTestRunner::class)
class PlayerModelTest {
    private val c = FakeControls()
    private val m = PlayerModel(FILMS[0], c).apply { duration = 6000.0; position = 100.0; playing = true }
    private fun press(vararg k: Int) = k.forEach { m.key(it) }

    @Test fun seeksAndToggles() {
        press(KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_CENTER, KEYCODE_MEDIA_PLAY)
        assertEquals(listOf("seek 110", "seek 100", "toggle"), c.log)
    }

    @Test fun reachesEveryMenuAndBacksOut() {
        press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN); repeat(4) { press(KEYCODE_DPAD_RIGHT) }
        press(KEYCODE_DPAD_CENTER); assertEquals(Page.MAIN, m.page)
        press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_CENTER); assertEquals(Page.SUBTITLES, m.page)
        press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_CENTER); assertEquals("Spanish", m.current(Page.SUBTITLES))
        press(KEYCODE_BACK); assertEquals(Page.MAIN, m.page); assertEquals(2, m.item)
        press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_CENTER); assertFalse(c.subtitlesOn())
        press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_CENTER); assertEquals(Page.STYLE, m.page)
        press(KEYCODE_BACK, KEYCODE_BACK); assertNull(m.page)
        assertTrue(m.key(KEYCODE_BACK)); assertFalse(m.bar); assertFalse(m.key(KEYCODE_BACK))
    }

    @Test fun opensSourceAndUsesThePagesSkipSize() {
        m.skipSeconds = 30
        assertEquals("Forward 30 seconds", m.buttons[2])
        press(KEYCODE_DPAD_RIGHT)
        assertEquals(listOf("seek 130"), c.log)
        press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN); repeat(4) { press(KEYCODE_DPAD_RIGHT) }
        press(KEYCODE_DPAD_CENTER); assertEquals(Page.MAIN, m.page)
        repeat(4) { press(KEYCODE_DPAD_DOWN) }
        press(KEYCODE_DPAD_CENTER); assertEquals(Page.SUBTITLE_DELAY, m.page)
        press(KEYCODE_BACK, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_CENTER); assertEquals(Page.SOURCE, m.page)
        press(KEYCODE_BACK, KEYCODE_BACK); assertNull(m.page)
    }

    @Test fun focusMovesToTheSelectedOption() {
        press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN); repeat(4) { press(KEYCODE_DPAD_RIGHT) }
        press(KEYCODE_DPAD_CENTER, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_CENTER)
        assertEquals(Page.SUBTITLES, m.page)
        press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_CENTER)
        assertEquals(2, m.item)
        c.subs = 0
        m.focusCurrent()
        assertEquals(0, m.item)
    }

    @Test fun togglesLiveStatsFromSettings() {
        press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN); repeat(4) { press(KEYCODE_DPAD_RIGHT) }
        press(KEYCODE_DPAD_CENTER); assertEquals(Page.MAIN, m.page)
        repeat(7) { press(KEYCODE_DPAD_DOWN) }
        press(KEYCODE_DPAD_CENTER)
        assertTrue(c.stats)
        press(KEYCODE_BACK); assertNull(m.page)
    }

    @Test fun retriesAfterAProblem() {
        m.problem = Source.Problem("Playback stopped")
        assertTrue(m.key(KEYCODE_DPAD_CENTER))
        assertTrue(m.key(KEYCODE_DPAD_CENTER, 1))
        assertFalse(m.key(KEYCODE_DPAD_RIGHT)); assertFalse(m.key(KEYCODE_BACK))
        assertEquals(listOf("retry"), c.log)
    }

    @Test fun recognisesWhatTheServerSends() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val types = mapOf("1" to "video/x-matroska", "2" to "application/vnd.apple.mpegurl", "3" to "text/html; charset=utf-8")
        server.createContext("/movies/") { x ->
            val type = types[x.requestURI.path.substringAfterLast('/')]
            assertEquals(Source.ACCEPT, x.requestHeaders.getFirst("Accept"))
            if (type != null) x.responseHeaders.add("Content-Type", type)
            x.sendResponseHeaders(if (type == null) 404 else 200, 1); x.responseBody.use { it.write(0) }
        }
        server.start()
        try {
            val at = "http://127.0.0.1:${server.address.port}/movies/"
            assertEquals(Source.Video(at + "1", Source.Kind.FILE), Source.find(at + "1"))
            assertEquals(Source.Video(at + "2", Source.Kind.HLS), Source.find(at + "2"))
            assertEquals(Source.Web(at + "3"), Source.find(at + "3"))
            assertEquals("This film isn't on your server", (Source.find(at + "4") as Source.Problem).title)
        } finally { server.stop(0) }
        assertEquals("Can't reach your server", (Source.find("http://127.0.0.1:1/movies/1") as Source.Problem).title)
    }
}
