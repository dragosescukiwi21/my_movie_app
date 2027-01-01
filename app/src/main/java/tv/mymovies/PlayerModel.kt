package tv.mymovies

import android.view.KeyEvent.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class Option(val label: String, val selected: Boolean, val choose: () -> Unit)
enum class Page(val title: String) { MAIN("Settings"), QUALITY("Quality"), AUDIO("Audio"), SUBTITLES("Subtitles"), SPEED("Speed"), STYLE("Subtitle settings"), SUBTITLE_DELAY("Subtitle delay"), SOURCE("Source") }

/** What the menus need from the real player. */
interface Controls {
    fun togglePlay()
    fun seekTo(seconds: Double)
    fun options(page: Page): List<Option>
    fun subtitlesOn(): Boolean
    fun toggleSubtitles()
    fun toggleShowStats()
    /** Tries the film again after a problem, from the same place. */
    fun retry()
}

/** Player screen state and what each remote button does. */
class PlayerModel(val movie: Movie, private val controls: Controls) {
    enum class Focus { TIMELINE, BUTTONS }

    var position by mutableDoubleStateOf(0.0)
    var duration by mutableDoubleStateOf(0.0)
    var buffered by mutableDoubleStateOf(0.0)
    var playing by mutableStateOf(false)
    var buffering by mutableStateOf(true)
    /** False until the first frame, so the backdrop covers the wait. */
    var started by mutableStateOf(false)
    var problem by mutableStateOf<Source.Problem?>(null)

    var bar by mutableStateOf(false)
        private set
    var focus by mutableStateOf(Focus.TIMELINE)
        private set
    var button by mutableIntStateOf(0)
        private set
    var page by mutableStateOf<Page?>(null)
        private set
    var item by mutableIntStateOf(0)
        private set
    /** Bumped on each press; the screen hides the bar a while after the last one. */
    var touched by mutableIntStateOf(0)
        private set
    /** Bumped when tracks change, so open menus redraw. */
    var tracks by mutableIntStateOf(0)
    /** The page's own skip size (playback setting); 10 by default. */
    var skipSeconds by mutableIntStateOf(10)
    /** Live stats overlay state, mirrored from the saved setting. */
    var showStats by mutableStateOf(false)
    var stats by mutableStateOf("")

    val buttons get() = listOf("Play", "Back $skipSeconds seconds", "Forward $skipSeconds seconds", "Subtitles", "Settings")
    val tiles = listOf(Page.QUALITY, Page.AUDIO, Page.SUBTITLES, Page.SPEED)
    val mainRows get() = listOf("Enable subtitles", "Subtitle settings", "Subtitle delay", "Source", "Show live stats")

    fun options(p: Page) = controls.options(p)
    fun current(p: Page) = options(p).firstOrNull { it.selected }?.label ?: "None"
    fun subtitlesOn() = controls.subtitlesOn()

    /** After the page picks a different option (for example automatic source failover), follow it. */
    fun focusCurrent() {
        val p = page ?: return
        if (p == Page.MAIN) return
        val i = options(p).indexOfFirst { it.selected }
        if (i >= 0) item = i
    }

    fun hideBar() { if (page == null) { bar = false; focus = Focus.TIMELINE } }

    /** False lets the screen close. */
    fun key(code: Int, repeat: Int = 0): Boolean {
        if (problem != null) {
            if (code !in RETRY) return false
            if (repeat == 0) controls.retry()
            return true
        }
        touched++
        when (code) {
            KEYCODE_MEDIA_PLAY_PAUSE -> { if (repeat == 0) toggle(); return true }
            KEYCODE_MEDIA_PLAY -> { if (!playing) toggle(); return true }
            KEYCODE_MEDIA_PAUSE -> { if (playing) toggle(); return true }
            KEYCODE_MEDIA_REWIND -> { skip(-PlayerLogic.skipStep(repeat, skipSeconds)); return true }
            KEYCODE_MEDIA_FAST_FORWARD -> { skip(PlayerLogic.skipStep(repeat, skipSeconds)); return true }
            KEYCODE_CAPTIONS -> { open(Page.SUBTITLES); return true }
            KEYCODE_MENU, KEYCODE_SETTINGS -> { open(Page.MAIN); return true }
        }
        return page?.let { menuKey(it, code, repeat) } ?: barKey(code, repeat)
    }

    /** A remote can send the same play/pause press twice; ignore the second one. */
    private var lastToggle = 0L
    private fun toggle() {
        val now = System.nanoTime() / 1_000_000
        if (now - lastToggle < 300) return
        lastToggle = now
        controls.togglePlay(); bar = true
    }

    private fun skip(by: Int) {
        if (duration <= 0) return
        position = (position + by).coerceIn(0.0, duration - 1)
        controls.seekTo(position)
        bar = true
    }

    private fun open(p: Page) {
        bar = true
        page = p
        item = if (p == Page.MAIN) 0 else options(p).indexOfFirst { it.selected }.coerceAtLeast(0)
    }

    private fun barKey(code: Int, repeat: Int): Boolean {
        val onButtons = bar && focus == Focus.BUTTONS
        when (code) {
            KEYCODE_DPAD_LEFT -> if (onButtons) button = (button - 1).coerceAtLeast(0) else skip(-PlayerLogic.skipStep(repeat, skipSeconds))
            KEYCODE_DPAD_RIGHT -> if (onButtons) button = (button + 1).coerceAtMost(buttons.lastIndex) else skip(PlayerLogic.skipStep(repeat, skipSeconds))
            KEYCODE_DPAD_DOWN -> if (bar && focus == Focus.TIMELINE) { focus = Focus.BUTTONS; button = 0 } else bar = true
            KEYCODE_DPAD_UP -> if (onButtons) focus = Focus.TIMELINE else bar = true
            KEYCODE_DPAD_CENTER, KEYCODE_ENTER -> if (repeat == 0) if (!onButtons) toggle() else when (button) {
                0 -> toggle()
                1 -> skip(-skipSeconds)
                2 -> skip(skipSeconds)
                3 -> open(Page.SUBTITLES)
                4 -> open(Page.MAIN)
            }
            KEYCODE_BACK -> if (bar) hideBar() else return false
            else -> return false
        }
        return true
    }

    private fun menuKey(p: Page, code: Int, repeat: Int): Boolean {
        val grid = if (p == Page.MAIN) tiles.size else 0
        val last = if (p == Page.MAIN) tiles.size + mainRows.size - 1 else options(p).lastIndex
        when (code) {
            KEYCODE_DPAD_LEFT -> if (item < grid && item % 2 == 1) item--
            KEYCODE_DPAD_RIGHT -> if (item < grid && item % 2 == 0) item++
            KEYCODE_DPAD_UP -> item = (if (item == grid && grid > 0) grid - 2 else if (item < grid) item - 2 else item - 1).let { if (it < 0) item else it }
            KEYCODE_DPAD_DOWN -> item = (if (item < grid - 2) item + 2 else if (item < grid) grid else item + 1).coerceAtMost(last.coerceAtLeast(0))
            KEYCODE_DPAD_CENTER, KEYCODE_ENTER -> if (repeat == 0) when {
                p != Page.MAIN -> options(p).getOrNull(item)?.choose?.invoke()
                item < grid -> open(tiles[item])
                item == grid -> controls.toggleSubtitles()
                item == grid + 1 -> open(Page.STYLE)
                item == grid + 2 -> open(Page.SUBTITLE_DELAY)
                item == grid + 3 -> open(Page.SOURCE)
                item == grid + 4 -> controls.toggleShowStats()
            }
            KEYCODE_BACK -> if (repeat == 0) {
                if (p == Page.MAIN) page = null
                else {
                    page = Page.MAIN
                    item = when (p) { Page.STYLE -> tiles.size + 1; Page.SUBTITLE_DELAY -> tiles.size + 2; Page.SOURCE -> tiles.size + 3; else -> tiles.indexOf(p) }
                }
            }
            else -> return false
        }
        return true
    }

    private companion object {
        val RETRY = setOf(KEYCODE_DPAD_CENTER, KEYCODE_ENTER, KEYCODE_NUMPAD_ENTER, KEYCODE_MEDIA_PLAY, KEYCODE_MEDIA_PLAY_PAUSE)
    }
}
