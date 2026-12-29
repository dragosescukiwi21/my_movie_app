package tv.mymovies

import android.view.KeyEvent.*
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class AppModelTest {
    private val played = mutableListOf<Pair<String, Double>>()
    private var settings = 0

    private fun TestScope.app(catalog: FakeCatalog = FakeCatalog(), setUp: Store.() -> Unit = {}): AppModel {
        val store = Store(RuntimeEnvironment.getApplication()).apply { server = "https://myurl"; tmdbKey = "k"; setUp() }
        return AppModel(this, catalog, store, { settings++ }) { m, at -> played += m.title to at }.also { it.load(); advanceUntilIdle() }
    }
    private fun AppModel.press(vararg codes: Int) = codes.forEach { key(it) }

    @Test fun focusMovesAndHeroFollows() = runTest {
        val a = app()
        assertTrue(a.showcase); assertEquals("Furiosa: A Mad Max Saga", a.hero!!.title)
        a.press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_RIGHT)
        assertFalse(a.showcase); assertEquals("Oppenheimer", a.hero!!.title)
        a.press(KEYCODE_DPAD_DOWN); assertEquals("Spirited Away", a.hero!!.title)
        a.press(KEYCODE_DPAD_UP); assertEquals("Oppenheimer", a.hero!!.title)
        a.press(KEYCODE_DPAD_UP, KEYCODE_DPAD_UP); assertEquals(0, a.spot.line); assertTrue(a.showcase)
        repeat(30) { a.press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_RIGHT) }
        assertEquals(4, a.spot.line); assertEquals(3, a.spot.col)
    }

    @Test fun showcaseRollsAndFollowsTheRemote() = runTest {
        val a = app()
        a.nextSlide(); assertEquals(1, a.slide); assertEquals(1, a.spot.col)
        a.press(KEYCODE_DPAD_RIGHT); assertEquals(2, a.slide)
        a.press(KEYCODE_DPAD_UP); a.nextSlide(); assertEquals(3, a.slide); assertEquals(0, a.spot.col)
        a.press(KEYCODE_DPAD_DOWN); assertEquals(3, a.spot.col)
        a.nextSlide(); a.nextSlide(); assertEquals(0, a.slide)
        a.press(KEYCODE_DPAD_DOWN); a.nextSlide(); assertEquals(0, a.slide)
        a.press(KEYCODE_DPAD_UP, KEYCODE_DPAD_CENTER); assertEquals(FILMS[0], (a.spot.screen as Screen.Detail).movie)
    }

    @Test fun rowsAppearingAboveKeepTheViewersPlace() = runTest {
        val a = app()
        a.press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_CENTER); advanceUntilIdle()
        // The player saves through a store of its own.
        Store(RuntimeEnvironment.getApplication()).saveProgress(FILMS[1], 600.0, 9000.0); a.resumed(); advanceUntilIdle()
        a.press(KEYCODE_BACK); advanceUntilIdle()
        assertEquals(listOf("Continue watching", "Popular this week", "Because you watched Dune: Part Two", "Top rated", "Comedy"), a.rows.map { it.name })
        assertEquals("Parasite", a.hero!!.title)
    }

    @Test fun backLineLeavesTheFilm() = runTest {
        val a = app()
        a.press(KEYCODE_DPAD_CENTER); advanceUntilIdle()
        assertEquals("Home", a.backName)
        a.press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_CENTER); assertEquals("Back", a.backName)
        a.press(KEYCODE_DPAD_UP, KEYCODE_DPAD_CENTER); assertTrue(a.spot.screen is Screen.Detail); assertEquals(2, a.spot.line)
        a.press(KEYCODE_DPAD_UP, KEYCODE_DPAD_UP, KEYCODE_DPAD_CENTER); assertEquals(Screen.Home, a.spot.screen)
    }

    @Test fun opensPlaysAndReturnsToTheSameCard() = runTest {
        val a = app()
        a.press(KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_CENTER); advanceUntilIdle()
        assertEquals(listOf("Play", "Add to My List"), a.actions().map { it.label })
        a.press(KEYCODE_DPAD_CENTER)
        assertEquals("Dune: Part Two" to 0.0, played.single())
        a.store.saveProgress(FILMS[1], 600.0, 9000.0); a.resumed()
        assertEquals(listOf("Resume", "Start over", "Add to My List"), a.actions().map { it.label })
        a.press(KEYCODE_DPAD_CENTER); assertEquals(600.0, played.last().second, 0.0)
        assertTrue(a.key(KEYCODE_BACK))
        assertEquals(Screen.Home, a.spot.screen); assertEquals("Continue watching", a.rows[0].name)
    }

    @Test fun missingFilmCannotPlay() = runTest {
        val a = app(FakeCatalog(missing = setOf(1)))
        a.press(KEYCODE_DPAD_CENTER); advanceUntilIdle()
        assertEquals(listOf("Add to My List"), a.actions().map { it.label })
    }

    @Test fun myListFillsAndEmpties() = runTest {
        val a = app()
        a.press(KEYCODE_DPAD_CENTER, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_CENTER); advanceUntilIdle()
        assertEquals(1, Store(RuntimeEnvironment.getApplication()).myList.size)
        a.press(KEYCODE_BACK, KEYCODE_DPAD_UP, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_CENTER)
        assertEquals(Screen.MyList, a.spot.screen); assertEquals(1, a.rows.single().movies.size)
        a.press(KEYCODE_DPAD_CENTER, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_CENTER, KEYCODE_BACK); advanceUntilIdle()
        assertTrue(a.rows.isEmpty()); assertEquals(0, a.spot.line)
    }

    private fun TestScope.search(a: AppModel) { a.press(KEYCODE_DPAD_UP, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_CENTER); advanceUntilIdle() }

    @Test fun searchTypesAndOpensResult() = runTest {
        val a = app(); search(a)
        assertEquals(Screen.Search, a.spot.screen); assertFalse(a.typing)
        a.press(KEYCODE_DPAD_CENTER); assertTrue(a.typing)
        a.type("a"); a.type("ar"); advanceUntilIdle()
        assertEquals(listOf("Dune: Part Two", "Interstellar", "Arrival", "Parasite"), a.results.map { it.title })
        a.typed(); assertFalse(a.typing); assertEquals(3, a.spot.line)
        a.press(KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_CENTER); advanceUntilIdle()
        assertEquals("Interstellar", (a.spot.screen as Screen.Detail).movie.title); assertEquals("Search", a.backName)
        a.press(KEYCODE_BACK); assertEquals(3, a.spot.line); assertEquals(1, a.spot.col); assertEquals("ar", a.query)
    }

    @Test fun backClosesTheKeyboardFirst() = runTest {
        val a = app(); search(a)
        a.press(KEYCODE_DPAD_CENTER); assertTrue(a.key(KEYCODE_BACK))
        assertFalse(a.typing); assertEquals(Screen.Search, a.spot.screen)
        a.press(KEYCODE_DPAD_CENTER, KEYCODE_DPAD_DOWN); assertFalse(a.typing); assertEquals(2, a.spot.line)
        // The TV's keyboard takes Back for itself, so OK can arrive with the field still open.
        a.press(KEYCODE_DPAD_UP, KEYCODE_DPAD_CENTER, KEYCODE_DPAD_CENTER); assertFalse(a.typing); assertEquals(3, a.spot.line)
    }

    @Test fun categoriesFillTheGrid() = runTest {
        val a = app(); search(a)
        assertEquals(10, a.results.size)
        a.press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_RIGHT); assertEquals(3, a.spot.line)
        a.press(KEYCODE_DPAD_DOWN); assertEquals(6, a.spot.col)
        repeat(9) { a.press(KEYCODE_DPAD_RIGHT) }; assertEquals(9, a.spot.col)
        a.press(KEYCODE_DPAD_DOWN); assertEquals(9, a.spot.col)
        a.press(KEYCODE_DPAD_UP); assertEquals(3, a.spot.col)
        repeat(4) { a.press(KEYCODE_DPAD_LEFT) }; assertEquals(2, a.spot.line); assertEquals(0, a.spot.col)
        repeat(9) { a.press(KEYCODE_DPAD_DOWN) }; advanceUntilIdle()
        assertEquals("Horror", CATEGORIES[a.category].name); assertEquals(listOf("Alien"), a.results.map { it.title })
        a.press(KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_LEFT); assertEquals(9, a.spot.col)
        a.press(KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_UP, KEYCODE_DPAD_CENTER); a.type("a"); advanceUntilIdle()
        assertEquals(0, a.category); assertTrue(a.results.size > 1)
        a.press(KEYCODE_DPAD_DOWN); assertEquals(0, a.spot.col)
    }

    @Test fun errorCanBeRetriedAndBackLeavesApp() = runTest {
        val c = FakeCatalog(fail = "offline"); val a = app(c)
        assertEquals("offline", a.error)
        c.fail = null; a.press(KEYCODE_DPAD_CENTER); advanceUntilIdle()
        assertNull(a.error); assertEquals(3, a.rows.size)
        a.press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN)
        assertTrue(a.key(KEYCODE_BACK)); assertTrue(a.showcase); assertEquals(1, a.spot.line)
        assertFalse(a.key(KEYCODE_BACK))
    }

    @Test fun nearlyFinishedFilmsLeaveContinueWatching() = runTest {
        val s = app().store
        s.saveProgress(FILMS[0], 100.0, 1000.0); assertEquals(1, s.progress.size)
        s.saveProgress(FILMS[0], 970.0, 1000.0); assertEquals(0, s.progress.size)
    }
}
