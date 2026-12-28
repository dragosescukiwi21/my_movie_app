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
        assertEquals("Furiosa: A Mad Max Saga", a.hero!!.title)
        a.press(KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_RIGHT)
        assertEquals("Oppenheimer", a.hero!!.title)
        a.press(KEYCODE_DPAD_DOWN); assertEquals("Spirited Away", a.hero!!.title)
        a.press(KEYCODE_DPAD_UP); assertEquals("Oppenheimer", a.hero!!.title)
        a.press(KEYCODE_DPAD_UP); assertEquals(0, a.spot.line); assertEquals("Oppenheimer", a.hero!!.title)
        repeat(30) { a.press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_RIGHT) }
        assertEquals(3, a.spot.line); assertEquals(3, a.spot.col)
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

    @Test fun searchTypesAndOpensResult() = runTest {
        val a = app()
        a.press(KEYCODE_DPAD_UP, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_CENTER)
        assertEquals(Screen.Search, a.spot.screen)
        a.press(KEYCODE_DPAD_CENTER); repeat(17) { a.press(KEYCODE_DPAD_RIGHT) }; a.press(KEYCODE_DPAD_CENTER)
        assertEquals("ar", a.query); advanceUntilIdle()
        assertEquals(listOf("Dune: Part Two", "Interstellar", "Arrival", "Parasite"), a.results.map { it.title })
        a.press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_CENTER); advanceUntilIdle()
        assertEquals("Dune: Part Two", (a.spot.screen as Screen.Detail).movie.title)
        a.press(KEYCODE_BACK); assertEquals(3, a.spot.line); assertEquals("ar", a.query)
    }

    @Test fun errorCanBeRetriedAndBackLeavesApp() = runTest {
        val c = FakeCatalog(fail = "offline"); val a = app(c)
        assertEquals("offline", a.error)
        c.fail = null; a.press(KEYCODE_DPAD_CENTER); advanceUntilIdle()
        assertNull(a.error); assertEquals(3, a.rows.size)
        a.press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN)
        assertTrue(a.key(KEYCODE_BACK)); assertEquals(1, a.spot.line)
        assertFalse(a.key(KEYCODE_BACK))
    }

    @Test fun nearlyFinishedFilmsLeaveContinueWatching() = runTest {
        val s = app().store
        s.saveProgress(FILMS[0], 100.0, 1000.0); assertEquals(1, s.progress.size)
        s.saveProgress(FILMS[0], 970.0, 1000.0); assertEquals(0, s.progress.size)
    }
}
