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

    /** How much earlier the web player plays the sound, to make up for the TV's own audio delay. 120 was measured on a Bravia VH21; kept to the menu's steps of 20. */
    var audioSyncMs: Int
        get() = (prefs.getInt("audioSyncMs", 120) + 10) / 20 * 20
        set(v) = prefs.edit { putInt("audioSyncMs", v) }
    /** Off by default: most TVs can't show 4K smoothly from a web page. */
    var web4k: Boolean
        get() = prefs.getBoolean("web4k", false)
        set(v) = prefs.edit { putBoolean("web4k", v) }
    /** The HLS height the web player must use, or 0 for the page's own choice. */
    var webQuality: Int
        get() = prefs.getInt("webQuality", 0)
        set(v) = prefs.edit { putInt("webQuality", v) }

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

    init { reload() }

    fun reload() {
        myList = read("myList") { Movie.fromJson(it) }
        progress = read("progress") { Progress(Movie.fromJson(it.getJSONObject("movie")), it.getDouble("position"), it.getDouble("duration")) }
    }

    fun progressOf(id: Int) = progress.firstOrNull { it.movie.id == id }

    fun toggleMyList(m: Movie) {
        myList = if (myList.any { it.id == m.id }) myList.filter { it.id != m.id } else listOf(m) + myList
        write("myList", myList.map { it.toJson() })
    }

    fun saveProgress(m: Movie, position: Double, duration: Double) {
        if (duration <= 0 || position < 30) return
        val others = progress.filter { it.movie.id != m.id }
        progress = if (position > duration * 0.95) others else (listOf(Progress(m, position, duration)) + others).take(20)
        write("progress", progress.map { JSONObject().put("movie", it.movie.toJson()).put("position", it.position).put("duration", it.duration) })
    }

    fun clearProgress(id: Int) {
        progress = progress.filter { it.movie.id != id }
        write("progress", progress.map { JSONObject().put("movie", it.movie.toJson()).put("position", it.position).put("duration", it.duration) })
    }

    private fun <T> read(name: String, parse: (JSONObject) -> T): List<T> = runCatching {
        JSONArray(library.getString(name, "[]")).let { a -> List(a.length()) { parse(a.getJSONObject(it)) } }
    }.getOrDefault(emptyList())

    private fun write(name: String, items: List<JSONObject>) = library.edit { putString(name, JSONArray(items).toString()) }
}
