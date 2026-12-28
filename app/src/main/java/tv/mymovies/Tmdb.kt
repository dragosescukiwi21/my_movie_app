package tv.mymovies

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

interface Catalog {
    suspend fun home(): List<Shelf>
    suspend fun search(query: String): List<Movie>
    suspend fun details(id: Int): Details

    /** False only when the server clearly says it doesn't have the film. */
    suspend fun onServer(id: Int): Boolean
}

class CatalogError(message: String) : IOException(message)

class Tmdb(private val key: () -> String, private val movieUrl: (Int) -> String) : Catalog {
    private val http = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
    @Volatile private var genreNames: Map<Int, String> = emptyMap()

    private suspend fun get(path: String, vararg query: Pair<String, String>): JSONObject = withContext(Dispatchers.IO) {
        val url = "https://api.themoviedb.org/3/$path".toHttpUrl().newBuilder().addQueryParameter("language", "en-US")
        query.forEach { (k, v) -> url.addQueryParameter(k, v) }
        val request = Request.Builder()
        // TMDB hands out a short API key and a long read access token. Either works here.
        if (key().length > 40) request.header("Authorization", "Bearer ${key()}") else url.addQueryParameter("api_key", key())
        val response = try {
            http.newCall(request.url(url.build()).build()).execute()
        } catch (e: IOException) {
            throw CatalogError("Can't reach TMDB. Check the TV's internet connection.")
        }
        response.use {
            if (it.code == 401) throw CatalogError("TMDB didn't accept the API key. Check it in Settings.")
            if (!it.isSuccessful) throw CatalogError("TMDB answered with error ${it.code}.")
            JSONObject(it.body!!.string())
        }
    }

    override suspend fun home(): List<Shelf> = coroutineScope {
        genreNames = genres(get("genre/movie/list"))
        listOf(
            "Popular this week" to async { runCatching { get("trending/movie/week") } },
            "In cinemas" to async { runCatching { get("movie/now_playing") } },
            "Top rated" to async { runCatching { get("movie/top_rated") } },
            "Action" to genre(28),
            "Comedy" to genre(35),
            "Science fiction" to genre(878),
            "Drama" to genre(18),
            "Thrillers" to genre(53),
            "Horror" to genre(27),
            "Animation" to genre(16),
        ).mapNotNull { (name, job) -> job.await().getOrNull()?.let { Shelf(name, movies(it, genreNames)) } }
            .filter { it.movies.isNotEmpty() }
            .ifEmpty { throw CatalogError("TMDB returned no films. Try again in a moment.") }
    }

    private fun kotlinx.coroutines.CoroutineScope.genre(id: Int) =
        async { runCatching { get("discover/movie", "with_genres" to "$id", "sort_by" to "popularity.desc") } }

    override suspend fun search(query: String) = movies(get("search/movie", "query" to query), genreNames)

    override suspend fun details(id: Int): Details {
        val o = get("movie/$id", "append_to_response" to "recommendations")
        val names = o.optJSONArray("genres")?.let { a -> List(a.length()) { a.getJSONObject(it).getString("name") } }.orEmpty()
        val similar = o.optJSONObject("recommendations")?.let { movies(it, genreNames) }.orEmpty()
        return Details(runtime(o.optInt("runtime")), names.take(2).joinToString(", "), similar.filter { it.backdrop != null }.take(5))
    }

    override suspend fun onServer(id: Int) = withContext(Dispatchers.IO) {
        try {
            http.newCall(Request.Builder().url(movieUrl(id)).header("Accept", Source.ACCEPT).header("Range", "bytes=0-").build()).execute().use { it.code != 404 && it.code != 410 }
        } catch (e: Exception) {
            true // unreachable or odd address: let the player show the real problem
        }
    }

    companion object {
        fun image(path: String?, size: String) = path?.let { "https://image.tmdb.org/t/p/$size$it" }

        fun runtime(minutes: Int) = when {
            minutes <= 0 -> ""
            minutes < 60 -> "${minutes}m"
            else -> "${minutes / 60}h ${minutes % 60}m"
        }

        fun genres(o: JSONObject): Map<Int, String> = o.getJSONArray("genres").let { a ->
            (0 until a.length()).associate { a.getJSONObject(it).run { getInt("id") to getString("name") } }
        }

        fun movies(o: JSONObject, genres: Map<Int, String>): List<Movie> {
            val a = o.optJSONArray("results") ?: return emptyList()
            return (0 until a.length()).map { a.getJSONObject(it) }
                .filter { it.text("poster_path") != null || it.text("backdrop_path") != null }
                .map { m ->
                    val ids = m.optJSONArray("genre_ids")
                    Movie(
                        id = m.getInt("id"),
                        title = m.optString("title"),
                        year = m.optString("release_date").take(4),
                        overview = m.optString("overview"),
                        poster = m.text("poster_path"),
                        backdrop = m.text("backdrop_path"),
                        genres = if (ids == null) "" else (0 until ids.length()).mapNotNull { genres[ids.getInt(it)] }.take(2).joinToString(", "),
                    )
                }.distinctBy { it.id }
        }
    }
}
