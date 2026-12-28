package tv.mymovies

import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

sealed interface Screen {
    data object Home : Screen
    data object MyList : Screen
    data object Search : Screen
    data class Detail(val movie: Movie) : Screen
}

/** A screen plus where the remote is on it. Going back restores the exact spot. */
class Spot(val screen: Screen) {
    var line by mutableIntStateOf(1)
    var col by mutableIntStateOf(0)
    private val cols = HashMap<Int, Int>()

    fun colOn(l: Int) = if (l == line) col else cols[l] ?: 0
    fun moveTo(l: Int, c: Int) { cols[line] = col; line = l; col = c }

    var details by mutableStateOf<Details?>(null)
    var onServer by mutableStateOf(true)
}

class Action(val label: String, val run: () -> Unit)
class Key(val label: String, val wide: Boolean = false, val press: () -> Unit)

/**
 * All navigation. Every screen is a stack of lines (line 0 is the top menu) and
 * the remote moves a line/column position over them.
 */
class AppModel(
    private val scope: CoroutineScope,
    private val catalog: Catalog,
    val store: Store,
    private val openSettings: () -> Unit,
    private val play: (Movie, Double) -> Unit,
) {
    val tabs = listOf("Home", "My List", "Search", "Settings")
    private val spots = mutableStateListOf(Spot(Screen.Home))
    val spot get() = spots.last()

    private var catalogRows by mutableStateOf<List<Shelf>>(emptyList())
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var query by mutableStateOf("")
        private set
    var results by mutableStateOf<List<Movie>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set
    private var searchJob: Job? = null

    /** The film shown large behind the rows. */
    var hero by mutableStateOf<Movie?>(null)
        private set

    fun load() {
        if (loading || !store.ready) return
        loading = true
        error = null
        scope.launch {
            try {
                catalogRows = catalog.home()
                if (query.isEmpty()) results = catalogRows.first().movies
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Something went wrong while loading films."
            }
            loading = false
            settle()
        }
    }

    val rows: List<Shelf>
        get() = when (spot.screen) {
            Screen.Home -> buildList {
                if (catalogRows.isNotEmpty() && store.progress.isNotEmpty()) add(Shelf("Continue watching", store.progress.map { it.movie }, wide = true))
                addAll(catalogRows)
            }
            Screen.MyList -> if (store.myList.isEmpty()) emptyList() else store.myList.chunked(7).mapIndexed { i, m -> Shelf(if (i == 0) "My List" else "", m) }
            else -> emptyList()
        }

    val keys: List<List<Key>> = listOf(
        ('a'..'z').map { c -> Key("$c") { type(query + c) } },
        ('0'..'9').map { c -> Key("$c") { type(query + c) } } + listOf(
            Key("Space", true) { type("$query ") },
            Key("Delete", true) { type(query.dropLast(1)) },
            Key("Clear", true) { type("") },
        ),
    )

    fun actions(): List<Action> {
        val m = (spot.screen as? Screen.Detail)?.movie ?: return emptyList()
        val at = store.progressOf(m.id)
        return buildList {
            if (spot.onServer) {
                if (at != null) {
                    add(Action("Resume") { play(m, at.position) })
                    add(Action("Start over") { play(m, 0.0) })
                } else add(Action("Play") { play(m, 0.0) })
            }
            add(Action(if (store.myList.any { it.id == m.id }) "Remove from My List" else "Add to My List") { store.toggleMyList(m) })
        }
    }

    private fun lines(): List<Int> = listOf(tabs.size) + when (spot.screen) {
        is Screen.Detail -> listOf(actions().size, spot.details?.similar?.size ?: 0)
        Screen.Search -> keys.map { it.size } + results.size
        else -> rows.map { it.movies.size }
    }

    fun key(code: Int, repeat: Int = 0): Boolean {
        val at = spot
        val size = lines()
        when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> if (at.col > 0) at.col--
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (at.col < (size.getOrNull(at.line) ?: 0) - 1) at.col++
            KeyEvent.KEYCODE_DPAD_UP -> if (at.line > 0) go(at, at.line - 1, size)
            KeyEvent.KEYCODE_DPAD_DOWN -> go(at, at.line + 1, size)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (repeat == 0) press(at)
            KeyEvent.KEYCODE_BACK -> if (repeat == 0) return back()
            else -> return false
        }
        settle()
        return true
    }

    private fun go(at: Spot, line: Int, size: List<Int>) {
        val count = size.getOrNull(line) ?: 0
        if (count == 0) return
        // The two keyboard lines sit under each other, so the menu and rows remember their place but keys follow the column.
        val col = if (at.screen == Screen.Search && line in 1..2 && at.line in 1..2) at.col * count / size[at.line] else at.colOn(line)
        // The menu always opens on the tab you are in.
        at.moveTo(line, if (line == 0) tabOf(at.screen) else col.coerceAtMost(count - 1))
    }

    private fun tabOf(s: Screen) = when (s) { Screen.MyList -> 1; Screen.Search -> 2; else -> 0 }

    /** False lets Android close the app. */
    private fun back(): Boolean {
        val at = spot
        if (spots.size > 1) spots.removeAt(spots.lastIndex)
        else if (at.line > 1) at.moveTo(1, 0)
        else return false
        settle()
        return true
    }

    private fun press(at: Spot) {
        if (at.line == 0) return tab(at.col)
        when (at.screen) {
            is Screen.Detail -> if (at.line == 1) actions().getOrNull(at.col)?.run?.invoke() else at.details?.similar?.getOrNull(at.col)?.let(::open)
            Screen.Search -> if (at.line <= keys.size) keys[at.line - 1][at.col].press() else results.getOrNull(at.col)?.let(::open)
            else -> {
                val m = rows.getOrNull(at.line - 1)?.movies?.getOrNull(at.col)
                if (m != null) open(m) else if (!store.ready) openSettings() else if (error != null) load()
            }
        }
    }

    private fun tab(i: Int) {
        if (i == 3) return openSettings()
        val screen = listOf(Screen.Home, Screen.MyList, Screen.Search)[i]
        while (spots.size > 1) spots.removeAt(spots.lastIndex)
        if (screen == Screen.Home) spots[0].moveTo(1, 0) else spots.add(Spot(screen))
    }

    private fun open(m: Movie) {
        val s = Spot(Screen.Detail(m))
        spots.add(s)
        scope.launch { runCatching { catalog.details(m.id) }.onSuccess { s.details = it } }
        scope.launch { s.onServer = catalog.onServer(m.id); settle() }
    }

    private fun type(text: String) {
        query = text.trimStart()
        searchJob?.cancel()
        if (query.isBlank()) {
            searching = false
            results = catalogRows.firstOrNull()?.movies.orEmpty()
            return
        }
        searching = true
        searchJob = scope.launch {
            delay(350)
            try {
                results = catalog.search(query.trim())
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                results = emptyList()
                error = e.message
            }
            searching = false
            settle()
        }
    }

    /** Keeps the position valid after lists change, and the hero in step with the focused card. */
    fun settle() {
        val at = spot
        val size = lines()
        if (at.line >= size.size || at.line > 0 && size[at.line] == 0) {
            val l = (at.line.coerceAtMost(size.lastIndex) downTo 1).firstOrNull { size[it] > 0 } ?: 1
            at.moveTo(l, at.colOn(l))
        }
        if (at.screen == Screen.MyList && size.size == 1) at.moveTo(0, 1)
        at.col = at.col.coerceIn(0, ((size.getOrNull(at.line) ?: 1) - 1).coerceAtLeast(0))
        if (at.screen == Screen.Home || at.screen == Screen.MyList) {
            hero = rows.getOrNull(at.line - 1)?.movies?.getOrNull(at.col) ?: hero.takeIf { at.line == 0 } ?: rows.firstOrNull()?.movies?.firstOrNull()
        }
    }

    /** Called when the player or Settings closes. */
    fun resumed() {
        store.reload()
        if (catalogRows.isEmpty()) load()
        settle()
    }
}
