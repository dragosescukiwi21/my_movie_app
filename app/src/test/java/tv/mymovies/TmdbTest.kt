package tv.mymovies

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TmdbTest {
    @Test fun parsesResults() {
        val json = JSONObject("""{"results":[
            {"id":786892,"title":"Furiosa: A Mad Max Saga","release_date":"2024-05-22","overview":"o","poster_path":"/p.jpg","backdrop_path":null,"genre_ids":[28,12,99]},
            {"id":1,"title":"No pictures","poster_path":null,"backdrop_path":null}]}""")
        val m = Tmdb.movies(json, mapOf(28 to "Action", 12 to "Adventure", 99 to "Documentary")).single()
        assertEquals(Movie(786892, "Furiosa: A Mad Max Saga", "2024", "o", "/p.jpg", null, "Action, Adventure"), m)
        assertEquals(m, Movie.fromJson(JSONObject(m.toJson().toString())))
        assertEquals("https://image.tmdb.org/t/p/w342/p.jpg", Tmdb.image(m.poster, "w342"))
        assertEquals("2h 28m", Tmdb.runtime(148))
    }
}
