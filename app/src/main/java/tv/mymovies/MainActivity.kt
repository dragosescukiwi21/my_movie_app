package tv.mymovies

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var model: AppModel
    private var askedForSetup = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val store = Store(this)
        val tmdb = Tmdb({ store.tmdbKey }) { PlayerLogic.movieUrl(store.server, "$it") }
        model = AppModel(lifecycleScope, tmdb, store, ::openSettings) { movie, start ->
            startActivity(PlayerActivity.intent(this, movie, start))
        }
        setContent { App(model) }
        // A film's page is the last stop before the player.
        lifecycleScope.launch { snapshotFlow { model.spot.screen is Screen.Detail }.first { it }; WebFilm.warmUp(this@MainActivity) }
    }

    override fun onResume() {
        super.onResume()
        model.resumed()
        if (!model.store.ready && !askedForSetup) { askedForSetup = true; openSettings() }
    }

    private fun openSettings() = startActivity(Intent(this, SetupActivity::class.java))

    // Public Android API; lint flags it only because androidx re-declares it.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val mine = e.keyCode in KEYS
        if (mine && e.action == KeyEvent.ACTION_DOWN && model.key(e.keyCode, e.repeatCount)) return true
        if (mine && e.keyCode != KeyEvent.KEYCODE_BACK) return true
        return super.dispatchKeyEvent(e)
    }

    private companion object {
        val KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BACK,
        )
    }
}
