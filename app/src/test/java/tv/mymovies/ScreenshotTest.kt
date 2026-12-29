package tv.mymovies

import android.view.KeyEvent.*
import com.github.takahirom.roborazzi.captureRoboImage
import coil3.ColorImage
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.test.FakeImageLoaderEngine
import coil3.test.default
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import android.os.Looper
import java.util.concurrent.TimeUnit

/** Draws each screen to build/screens so the layout can be checked without a TV. */
@RunWith(RobolectricTestRunner::class)
class ScreenshotTest {
    private val colors = listOf(0xFFE07B34, 0xFFD8A468, 0xFF7A2A12, 0xFFD9652A, 0xFF27405C, 0xFF9DB0B4, 0xFF16302A, 0xFFF0B7B0, 0xFF7E9A84, 0xFF26406F).map { it.toInt() }
    private lateinit var store: Store

    /** The showcase rolls for ever, and a screenshot waits until nothing moves. */
    @Before fun holdShowcase() { android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.java).invoke(null, 0f) }

    @Before fun images() {
        val engine = FakeImageLoaderEngine.Builder()
        colors.forEachIndexed { i, c -> engine.intercept({ it is String && it.matches(Regex(".*/[pb]${i + 1}\\.jpg")) }, ColorImage(c)) }
        engine.default(ColorImage(0xFF444444.toInt()))
        SingletonImageLoader.setUnsafe(ImageLoader.Builder(RuntimeEnvironment.getApplication()).components { add(engine.build()) }.build())
        store = Store(RuntimeEnvironment.getApplication()).apply { server = "https://myurl"; tmdbKey = "k" }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)

    private fun shot(name: String, vararg keys: Int, catalog: FakeCatalog = FakeCatalog()) {
        val model = AppModel(CoroutineScope(Dispatchers.Main), catalog, store, {}, { _, _ -> })
        model.load(); idle()
        keys.forEach { model.key(it); idle() }
        captureRoboImage(System.getProperty("java.io.tmpdir") + "/tvscreens/$name.png") { App(model) }
    }

    @Test fun home() = shot("home")
    @Test fun browsing() = shot("browsing", KEYCODE_DPAD_DOWN, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_RIGHT)
    @Test fun continueWatching() {
        store.saveProgress(FILMS[0], 4000.0, 8880.0); store.saveProgress(FILMS[7], 5000.0, 6000.0)
        shot("continue", KEYCODE_DPAD_DOWN)
    }
    @Test fun lowerRow() = shot("lower", KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN, *IntArray(8) { KEYCODE_DPAD_RIGHT })
    @Test fun detail() = shot("detail", KEYCODE_DPAD_CENTER)
    @Test fun detailMore() = shot("detail-more", KEYCODE_DPAD_CENTER, KEYCODE_DPAD_DOWN)
    @Test fun detailResume() { store.saveProgress(FILMS[0], 4000.0, 8880.0); shot("detail-resume", KEYCODE_DPAD_CENTER, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_RIGHT) }
    @Test fun missing() = shot("missing", KEYCODE_DPAD_CENTER, catalog = FakeCatalog(missing = setOf(1)))
    @Test fun search() = shot("search", KEYCODE_DPAD_UP, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_CENTER, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN)
    @Test fun searchGrid() = shot("search-grid", KEYCODE_DPAD_UP, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_CENTER, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_DOWN)
    @Test fun searchTyping() = shot("search-typing", KEYCODE_DPAD_UP, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_CENTER, KEYCODE_DPAD_CENTER)
    @Test fun error() = shot("error", catalog = FakeCatalog(fail = "Can't reach TMDB. Check the TV's internet connection."))

    @Test fun settings() {
        val a = Robolectric.buildActivity(SetupActivity::class.java).setup().get(); idle()
        a.window.decorView.captureRoboImage(System.getProperty("java.io.tmpdir") + "/tvscreens/settings.png")
    }
    private fun player(name: String, setUp: PlayerModel.() -> Unit) {
        val m = PlayerModel(FILMS[0], FakeControls()).apply { duration = 8700.0; position = 2830.0; buffered = 3300.0; buffering = false; started = true; setUp() }
        captureRoboImage(System.getProperty("java.io.tmpdir") + "/tvscreens/$name.png") { PlayerScreen(m) }
    }
    @Test fun playerProblem() = player("player-problem") { started = false; problem = Source.Problem("Your server sent a web page, not a video", "This address has to return the film itself when the app asks for video.") }
    @Test fun playerBar() = player("player-bar") { key(KEYCODE_DPAD_DOWN); key(KEYCODE_DPAD_DOWN); repeat(3) { key(KEYCODE_DPAD_RIGHT) } }
    @Test fun playerSettings() = player("player-settings") { key(KEYCODE_MENU) }
    @Test fun playerSubtitles() = player("player-subtitles") { key(KEYCODE_CAPTIONS); key(KEYCODE_DPAD_DOWN) }
}
