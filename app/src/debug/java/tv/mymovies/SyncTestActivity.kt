package tv.mymovies

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.view.WindowManager

/** Plays a test page in the real web player, without touching settings: adb shell am start -n tv.mymovies/.SyncTestActivity -d URL --ei sync 0 --ei width 1920 (0 allows 4K) */
class SyncTestActivity : Activity() {
    private var film: WebFilm? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val url = intent.dataString ?: return finish()
        film = WebFilm(this, url, 0.0, intent.getIntExtra("sync", 0), intent.getIntExtra("width", 1920), 0, .053f, false,
            onState = {}, onProblem = { Log.e("WebFilm", "Sync test: ${it.title}") }).also(::setContentView)
    }

    override fun onStop() { super.onStop(); finish() }
    override fun onDestroy() { film?.release(); super.onDestroy() }
}
