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
    fun shift(l: Int) { if (l != line) { cols.clear(); line = l } }

    var details by mutableStateOf<Details?>(null)
    var onServer by mutableStateOf(true)
}

class Action(val label: String, val kind: Kind = Kind.TEXT, val run: () -> Unit) {
    enum class Kind { MAIN, TEXT, ADD, ADDED }
}

val CATEGORIES = listOf(
    Category("All", null), Category("Action", 28), Category("Adventure", 12), Category("Animation", 16), Category("Comedy", 35),
    Category("Crime", 80), Category("Drama", 18), Category("Family", 10751), Category("Fantasy", 14), Category("Horror", 27),
    Category("Romance", 10749), Category("Science fiction", 878), Category("Thriller", 53),
)

/**
 * All navigation. Every screen is a stack of lines (line 0 is the top menu, or Back on a film) and
 * the remote moves a line/column position over them. Home starts with the showcase on line 1.
 * Search has the bar on line 1, the categories on line 2 and the result grid on line 3; there the column counts through all items.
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
    var searchError by mutableStateOf<String?>(null)
        private set
    private var searchJob: Job? = null
    private val categoryFilms = HashMap<Int?, List<Movie>>()

    /** Index in [CATEGORIES]. */
    var category by mutableIntStateOf(0)
        private set
    /** True while the TV's keyboard is open for the search bar. */
    var typing by mutableStateOf(false)
        private set

    /** The most popular films, shown one at a time at the top of Home. */
    val top get() = catalogRows.firstOrNull()?.movies.orEmpty().take(5)
    var slide by mutableIntStateOf(0)
        private set
    val showcase get() = spot.screen == Screen.Home && spot.line <= 1 && top.isNotEmpty()
    /** The line of the first row of films. */
    val firstRow get() = if (spot.screen == Screen.Home && top.isNotEmpty()) 2 else 1
    private var because by mutableStateOf<Shelf?>(null)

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
                recommend()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Something went wrong while loading films."
            }
            loading = false
            settle()
        }
    }

    private fun homeRows() = buildList {
        if (catalogRows.isEmpty()) return@buildList
        if (store.progress.isNotEmpty()) add(Shelf("Continue watching", store.progress.map { it.movie }, wide = true))
        add(catalogRows.first())
        because?.let(::add)
        addAll(catalogRows.drop(1))
    }

    /** Rows can appear above the one the viewer left, so find that one again by name. */
    private fun keepRow(change: () -> Unit) {
        val name = homeRows().getOrNull(spots[0].line - 2)?.name
        change()
        val now = homeRows().indexOfFirst { it.name == name }
        if (now >= 0) spots[0].shift(now + 2)
    }

    val rows: List<Shelf>
        get() = when (spot.screen) {
            Screen.Home -> homeRows()
            Screen.MyList -> if (store.myList.isEmpty()) emptyList() else store.myList.chunked(7).mapIndexed { i, m -> Shelf(if (i == 0) "My List" else "", m) }
            else -> emptyList()
        }

    fun actions(): List<Action> {
        val m = (spot.screen as? Screen.Detail)?.movie ?: return emptyList()
        val at = store.progressOf(m.id)
        return buildList {
            if (spot.onServer) {
                if (at != null) {
                    add(Action("Resume", Action.Kind.MAIN) { play(m, at.position) })
                    add(Action("Start over") { play(m, 0.0) })
                } else add(Action("Play", Action.Kind.MAIN) { play(m, 0.0) })
            }
            val saved = store.myList.any { it.id == m.id }
            add(Action(if (saved) "Remove from My List" else "Add to My List", if (saved) Action.Kind.ADDED else Action.Kind.ADD) { store.toggleMyList(m) })
        }
    }

    /** Where Back leads from a film. */
    val backName get() = when (spots.getOrNull(spots.lastIndex - 1)?.screen) { Screen.Home -> "Home"; Screen.MyList -> "My List"; Screen.Search -> "Search"; else -> "Back" }

    private fun lines(): List<Int> = when (spot.screen) {
        is Screen.Detail -> listOf(1, actions().size, spot.details?.similar?.size ?: 0)
        Screen.Search -> listOf(tabs.size, 1, CATEGORIES.size, results.size)
        else -> listOf(tabs.size) + (if (firstRow == 2) listOf(top.size) else emptyList()) + rows.map { it.movies.size }
    }

    fun key(code: Int, repeat: Int = 0): Boolean {
        val at = spot
        val size = lines()
        if (typing) {
            // The keyboard takes most keys; what still arrives here means the viewer moved on.
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) return true
            if (code != KeyEvent.KEYCODE_BACK && code != KeyEvent.KEYCODE_DPAD_UP && code != KeyEvent.KEYCODE_DPAD_DOWN) {
                if (repeat == 0) typed()
                return true
            }
            typing = false
            if (code == KeyEvent.KEYCODE_BACK) return true
        }
        if (at.screen == Screen.Search && at.line >= 2 && searchKey(at, code)) { settle(); return true }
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
        // The menu always opens on the tab you are in, and the showcase on the film it shows.
        val col = when {
            line == 0 -> tabOf(at.screen)
            line == 1 && firstRow == 2 -> slide
            line == 2 && at.screen == Screen.Search -> category
            else -> at.colOn(line)
        }
        at.moveTo(line, col.coerceAtMost(count - 1))
    }

    /** Moves inside the category list and the result grid, which run downwards. */
    private fun searchKey(at: Spot, code: Int): Boolean {
        val last = results.lastIndex
        val row = at.col / GRID
        if (at.line == 2) when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> if (at.col > 0) pick(at, at.col - 1) else at.moveTo(1, 0)
            KeyEvent.KEYCODE_DPAD_DOWN -> if (at.col < CATEGORIES.lastIndex) pick(at, at.col + 1)
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (last >= 0) at.moveTo(3, 0)
            KeyEvent.KEYCODE_DPAD_LEFT -> Unit
            else -> return false
        } else when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> if (row > 0) at.col -= GRID else at.moveTo(1, 0)
            KeyEvent.KEYCODE_DPAD_DOWN -> if (row < last / GRID) at.col = (at.col + GRID).coerceAtMost(last)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (at.col % GRID < GRID - 1 && at.col < last) at.col++
            KeyEvent.KEYCODE_DPAD_LEFT -> if (at.col % GRID > 0) at.col-- else at.moveTo(2, category)
            else -> return false
        }
        return true
    }

    private fun pick(at: Spot, i: Int) {
        at.col = i
        category = i
        find(250)
    }

    /** Shows the next film of the showcase. */
    fun nextSlide() {
        if (!showcase) return
        slide = (slide + 1) % top.size
        if (spot.line == 1) spot.col = slide
        settle()
    }

    private fun tabOf(s: Screen) = when (s) { Screen.MyList -> 1; Screen.Search -> 2; else -> 0 }

    /** False lets Android close the app. */
    private fun back(): Boolean {
        val at = spot
        if (spots.size > 1) spots.removeAt(spots.lastIndex)
        else if (at.line > 1) at.moveTo(1, if (firstRow == 2) slide else 0)
        else return false
        settle()
        return true
    }

    private fun press(at: Spot) {
        if (at.line == 0) {
            if (at.screen is Screen.Detail) back() else tab(at.col)
            return
        }
        when (at.screen) {
            is Screen.Detail -> if (at.line == 1) actions().getOrNull(at.col)?.run?.invoke() else at.details?.similar?.getOrNull(at.col)?.let(::open)
            Screen.Search -> if (at.line == 1) typing = true else results.getOrNull(at.col)?.let(::open)
            else -> {
                val m = focused()
                if (m != null) open(m) else if (!store.ready) openSettings() else if (error != null) load()
            }
        }
    }

    private fun tab(i: Int) {
        if (i == 3) return openSettings()
        val screen = listOf(Screen.Home, Screen.MyList, Screen.Search)[i]
        while (spots.size > 1) spots.removeAt(spots.lastIndex)
        if (screen == Screen.Home) spots[0].moveTo(1, if (top.isNotEmpty()) slide else 0) else spots.add(Spot(screen))
        if (screen == Screen.Search) { query = ""; category = 0; find(0) }
    }

    private fun open(m: Movie) {
        val s = Spot(Screen.Detail(m))
        spots.add(s)
        scope.launch { runCatching { catalog.details(m.id) }.onSuccess { s.details = it } }
        scope.launch { s.onServer = catalog.onServer(m.id); settle() }
    }

    private fun focused(): Movie? = spot.let { at -> if (firstRow == 2 && at.line == 1) top.getOrNull(at.col) else rows.getOrNull(at.line - firstRow)?.movies?.getOrNull(at.col) }

    /** A row of films like the one watched last. */
    private suspend fun recommend() {
        val last = store.progress.firstOrNull()?.movie
        val name = last?.let { "Because you watched ${it.title}" }
        if (name == because?.name) return
        val films = last?.let { runCatching { catalog.details(it.id).similar }.getOrNull() }.orEmpty()
        keepRow { because = if (films.isEmpty()) null else Shelf(name!!, films, wide = true) }
    }

    /** Typing searches every category. */
    fun type(text: String) {
        query = text.trimStart()
        category = 0
        find(350)
    }

    /** The keyboard's Search button. */
    fun typed() {
        typing = false
        if (results.isNotEmpty() && !searching) spot.moveTo(3, 0)
    }

    /** Fills the results for the search bar and category, waiting first so fast typing and scrolling stay cheap. */
    private fun find(wait: Long) {
        searchJob?.cancel()
        val genre = CATEGORIES[category].id
        val text = query.trim()
        val known = if (text.isEmpty()) categoryFilms[genre] else null
        searching = known == null
        searchError = null
        if (known != null) { results = known; return }
        if (text.isEmpty()) results = emptyList()
        searchJob = scope.launch {
            delay(wait)
            try {
                results = if (text.isEmpty()) catalog.category(genre).also { categoryFilms[genre] = it } else catalog.search(text, genre)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                results = emptyList()
                searchError = e.message ?: "Something went wrong while searching."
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
            if (firstRow == 2 && at.line == 1) slide = at.col
            hero = focused() ?: hero.takeIf { at.line == 0 } ?: rows.firstOrNull()?.movies?.firstOrNull()
        }
    }

    /** Called when the player or Settings closes. */
    fun resumed() {
        keepRow { store.reload() }
        if (catalogRows.isEmpty()) load() else scope.launch { recommend(); settle() }
        settle()
    }

    companion object {
        /** Films next to each other in the search results. */
        const val GRID = 6
    }
}
