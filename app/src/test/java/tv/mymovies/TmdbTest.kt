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

    @Test fun parsesDetails() {
        val d = Tmdb.details(JSONObject("""{"runtime":148,"vote_average":7.54,"original_language":"en","genres":[{"name":"Action"},{"name":"Adventure"}],
            "production_countries":[{"iso_3166_1":"AU"},{"iso_3166_1":"US"}],
            "release_dates":{"results":[{"iso_3166_1":"DE","release_dates":[{"certification":"16"}]},{"iso_3166_1":"US","release_dates":[{"certification":""},{"certification":"R"}]}]},
            "credits":{"cast":[{"name":"Anya Taylor-Joy","character":"Furiosa"}],"crew":[{"name":"George Miller","job":"Director"},{"name":"George Miller","job":"Writer"},{"name":"Nico Lathouris","job":"Writer"},{"name":"X","job":"Editor"}]}}"""), emptyMap())
        assertEquals("R", d.certificate); assertEquals(7.54, d.rating, 0.0); assertEquals("Furiosa", d.cast.single().role)
        assertEquals(listOf("Director" to "George Miller", "Writers" to "George Miller, Nico Lathouris", "Country and language" to "Australia, United States, English"), d.facts)
        val bare = Tmdb.details(JSONObject("""{"runtime":0}"""), emptyMap())
        assertEquals("", bare.certificate); assertTrue(bare.cast.isEmpty() && bare.facts.isEmpty() && bare.similar.isEmpty())
    }

    @Test fun keepsOneGenre() {
        val json = JSONObject("""{"results":[{"id":1,"title":"A","poster_path":"/a","genre_ids":[18,35,27],"vote_average":6.1},{"id":2,"title":"B","poster_path":"/b","genre_ids":[18]}]}""")
        assertEquals(listOf(1), Tmdb.movies(json, emptyMap(), 27).map { it.id })
        assertEquals(6.1, Tmdb.movies(json, emptyMap()).first().rating, 0.0)
    }
}
