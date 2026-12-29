package tv.mymovies

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

interface Catalog {
    suspend fun home(): List<Shelf>
    /** Films matching [query], narrowed to a genre when one is given. */
    suspend fun search(query: String, genre: Int? = null): List<Movie>

    /** Popular films of a genre, or of every genre for null. */
    suspend fun category(genre: Int?): List<Movie>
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
            "Action and adventure" to genre("28|12"),
            "Top rated" to async { runCatching { get("movie/top_rated") } },
            "Horror" to genre("27"),
            "Comedy" to genre("35"),
            CRIME to genre("80|53"),
            "Animation and family" to genre("16|10751"),
            "Science fiction" to genre("878"),
            "Romance" to genre("10749"),
            "Drama" to genre("18"),
        ).mapNotNull { (name, job) -> job.await().getOrNull()?.let { Shelf(name, movies(it, genreNames), wide = name == CRIME) } }
            .filter { it.movies.isNotEmpty() }
            .ifEmpty { throw CatalogError("TMDB returned no films. Try again in a moment.") }
    }

    private fun kotlinx.coroutines.CoroutineScope.genre(ids: String) =
        async { runCatching { get("discover/movie", "with_genres" to ids, "sort_by" to "popularity.desc") } }

    override suspend fun search(query: String, genre: Int?) = movies(get("search/movie", "query" to query), genreNames, genre)

    override suspend fun category(genre: Int?): List<Movie> = coroutineScope {
        val filter = if (genre == null) emptyArray() else arrayOf("with_genres" to "$genre")
        (1..3).map { page -> async { get("discover/movie", "sort_by" to "popularity.desc", "page" to "$page", *filter) } }
            .awaitAll().flatMap { movies(it, genreNames) }.distinctBy { it.id }
    }

    override suspend fun details(id: Int) =
        details(get("movie/$id", "append_to_response" to "recommendations,credits,release_dates"), genreNames)

    override suspend fun onServer(id: Int) = withContext(Dispatchers.IO) {
        try {
            http.newCall(Request.Builder().url(movieUrl(id)).header("Accept", Source.ACCEPT).header("Range", "bytes=0-").build()).execute().use { it.code != 404 && it.code != 410 }
        } catch (e: Exception) {
            true // unreachable or odd address: let the player show the real problem
        }
    }

    companion object {
        private const val CRIME = "Crime and thrillers"

        fun image(path: String?, size: String) = path?.let { "https://image.tmdb.org/t/p/$size$it" }

        fun runtime(minutes: Int) = when {
            minutes <= 0 -> ""
            minutes < 60 -> "${minutes}m"
            else -> "${minutes / 60}h ${minutes % 60}m"
        }

        fun genres(o: JSONObject): Map<Int, String> = o.getJSONArray("genres").let { a ->
            (0 until a.length()).associate { a.getJSONObject(it).run { getInt("id") to getString("name") } }
        }

        fun details(o: JSONObject, genreNames: Map<Int, String>): Details {
            val credits = o.optJSONObject("credits")
            val crew = credits.items("crew")
            fun names(vararg jobs: String) = crew.filter { it.optString("job") in jobs }.map { it.optString("name") }.distinct().take(3)
            fun people(one: String, names: List<String>) = (if (names.size > 1) "${one}s" else one) to names.joinToString(", ")
            val places = o.items("production_countries").mapNotNull { it.text("iso_3166_1") }.take(2).map { Locale.Builder().setRegion(it).build().getDisplayCountry(Locale.US) }
            val language = o.text("original_language")?.let { Locale.forLanguageTag(it).getDisplayLanguage(Locale.US) }
            return Details(
                runtime = runtime(o.optInt("runtime")),
                genres = o.items("genres").take(3).joinToString(", ") { it.optString("name") },
                similar = o.optJSONObject("recommendations")?.let { movies(it, genreNames) }.orEmpty().filter { it.poster != null }.take(6),
                rating = o.optDouble("vote_average", 0.0),
                certificate = o.optJSONObject("release_dates").items("results").firstOrNull { it.optString("iso_3166_1") == "US" }
                    .items("release_dates").firstNotNullOfOrNull { it.text("certification") }.orEmpty(),
                cast = credits.items("cast").take(5).map { Person(it.optString("name"), it.optString("character").substringBefore(" / ")) },
                facts = listOf(
                    people("Director", names("Director")),
                    people("Writer", names("Screenplay", "Writer")),
                    "Country and language" to (places + listOfNotNull(language)).joinToString(", "),
                ).filter { it.second.isNotEmpty() },
            )
        }

        private fun JSONObject?.items(key: String): List<JSONObject> =
            this?.optJSONArray(key)?.let { a -> List(a.length()) { a.getJSONObject(it) } }.orEmpty()

        /** [only] keeps the films of one genre. */
        fun movies(o: JSONObject, genres: Map<Int, String>, only: Int? = null): List<Movie> {
            val a = o.optJSONArray("results") ?: return emptyList()
            return (0 until a.length()).map { a.getJSONObject(it) }
                .filter { it.text("poster_path") != null || it.text("backdrop_path") != null }
                .mapNotNull { m ->
                    val ids = m.optJSONArray("genre_ids")
                    if (only != null && (0 until (ids?.length() ?: 0)).none { ids!!.getInt(it) == only }) return@mapNotNull null
                    Movie(
                        id = m.getInt("id"),
                        title = m.optString("title"),
                        year = m.optString("release_date").take(4),
                        overview = m.optString("overview"),
                        poster = m.text("poster_path"),
                        backdrop = m.text("backdrop_path"),
                        genres = if (ids == null) "" else (0 until ids.length()).mapNotNull { genres[ids.getInt(it)] }.take(2).joinToString(", "),
                        rating = m.optDouble("vote_average", 0.0),
                    )
                }.distinctBy { it.id }
        }
    }
}
