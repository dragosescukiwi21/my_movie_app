package tv.mymovies

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/** Settings, My List and watch progress, kept on the TV. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val library = context.getSharedPreferences("library", Context.MODE_PRIVATE)

    var server: String
        get() = prefs.getString("server", "")!!
        set(v) = prefs.edit { putString("server", v.trim()) }
    var subtitleSize: Float
        get() = prefs.getFloat("subtitleSize", .053f)
        set(v) = prefs.edit { putFloat("subtitleSize", v) }
    var subtitleBox: Boolean
        get() = prefs.getBoolean("subtitleBox", false)
        set(v) = prefs.edit { putBoolean("subtitleBox", v) }
    /** Last subtitle track label picked on the web player; "" when turned off, null if never chosen. */
    var subtitleTrack: String?
        get() = prefs.getString("subtitleTrack", null)
        set(v) = prefs.edit { if (v == null) remove("subtitleTrack") else putString("subtitleTrack", v) }

    /** Signed delay for the web player's sound, in ms: positive plays sound earlier, negative later. 120 is the default measured on a Bravia VH21. */
    var audioSyncMs: Int
        get() = Math.round(prefs.getInt("audioSyncMs", 120) / 20.0).toInt() * 20
        set(v) = prefs.edit { putInt("audioSyncMs", v) }
    /** Signed subtitle delay for one film, in ms: positive shows the lines later. Each film's file is off by its own amount. */
    fun subtitleDelayMs(id: Int) = library.getInt("subtitleDelay_$id", 0)
    fun setSubtitleDelayMs(id: Int, ms: Int) = library.edit { if (ms == 0) remove("subtitleDelay_$id") else putInt("subtitleDelay_$id", ms) }
    /** Off by default: most TVs can't show 4K smoothly from a web page. */
    var web4k: Boolean
        get() = prefs.getBoolean("web4k", false)
        set(v) = prefs.edit { putBoolean("web4k", v) }
    /** The HLS height the web player must use, or 0 for the page's own choice. */
    var webQuality: Int
        get() = prefs.getInt("webQuality", 0)
        set(v) = prefs.edit { putInt("webQuality", v) }
    /** Show live speed, buffer and frame stats over the playing film. */
    var showStats: Boolean
        get() = prefs.getBoolean("showStats", false)
        set(v) = prefs.edit { putBoolean("showStats", v) }

    /** A key typed in Settings wins over one built into the app. */
    var tmdbKey: String
        get() = prefs.getString("tmdbKey", "")!!.ifEmpty { BuildConfig.TMDB_KEY }
        set(v) = prefs.edit { putString("tmdbKey", v.trim()) }
    val ready get() = server.isNotEmpty() && tmdbKey.isNotEmpty()

    /** Newest first. */
    var myList by mutableStateOf<List<Movie>>(emptyList())
        private set
    var progress by mutableStateOf<List<Progress>>(emptyList())
        private set

    init {
        // Older builds defaulted to 140 ms and wrote that default on first run; move it to today's 120 ms.
        if (!prefs.getBoolean("audioSyncDefault120", false)) {
            if (prefs.contains("audioSyncMs") && prefs.getInt("audioSyncMs", 120) == 140) prefs.edit { putInt("audioSyncMs", 120) }
            prefs.edit { putBoolean("audioSyncDefault120", true) }
        }
        reload()
    }

    fun reload() {
        myList = read("myList") { Movie.fromJson(it) }
        progress = read("progress") { Progress(Movie.fromJson(it.getJSONObject("movie")), it.getDouble("position"), it.getDouble("duration"), it.optLong("updatedAt", 0L)) }
    }

    fun progressOf(id: Int) = progress.firstOrNull { it.movie.id == id }

    fun toggleMyList(m: Movie) {
        myList = if (myList.any { it.id == m.id }) myList.filter { it.id != m.id } else listOf(m) + myList
        write("myList", myList.map { it.toJson() })
    }

    fun saveProgress(m: Movie, position: Double, duration: Double) {
        if (duration <= 0 || position < 30) return
        val others = progress.filter { it.movie.id != m.id }
        progress = if (position > duration * 0.95) others else (listOf(Progress(m, position, duration, System.currentTimeMillis())) + others).take(20)
        writeProgress()
    }

    /** Takes progress from the page's own store when it is newer than ours. */
    fun syncProgress(m: Movie, position: Double, duration: Double, updatedAt: Long) {
        val old = progressOf(m.id)
        when (PlayerLogic.progressChange(old != null, old?.updatedAt ?: 0L, position, duration, updatedAt)) {
            PlayerLogic.ProgressChange.IGNORE -> return
            PlayerLogic.ProgressChange.CLEAR -> clearProgress(m.id)
            PlayerLogic.ProgressChange.SAVE -> {
                val p = Progress(m, position, duration, updatedAt)
                if (p == old) return
                progress = (listOf(p) + progress.filter { it.movie.id != m.id }).take(20)
                writeProgress()
            }
        }
    }

    fun clearProgress(id: Int) {
        progress = progress.filter { it.movie.id != id }
        writeProgress()
    }

    private fun writeProgress() = write("progress", progress.map { JSONObject().put("movie", it.movie.toJson()).put("position", it.position).put("duration", it.duration).put("updatedAt", it.updatedAt) })

    private fun <T> read(name: String, parse: (JSONObject) -> T): List<T> = runCatching {
        JSONArray(library.getString(name, "[]")).let { a -> List(a.length()) { parse(a.getJSONObject(it)) } }
    }.getOrDefault(emptyList())

    private fun write(name: String, items: List<JSONObject>) = library.edit { putString(name, JSONArray(items).toString()) }
}
