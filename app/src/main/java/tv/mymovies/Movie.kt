package tv.mymovies

import org.json.JSONObject

data class Movie(
    val id: Int,
    val title: String,
    val year: String = "",
    val overview: String = "",
    val poster: String? = null,
    val backdrop: String? = null,
    val genres: String = "",
) {
    val meta get() = listOf(year, genres).filter { it.isNotEmpty() }

    fun toJson() = JSONObject().put("id", id).put("title", title).put("year", year).put("overview", overview)
        .put("poster", poster).put("backdrop", backdrop).put("genres", genres)

    companion object {
        fun fromJson(o: JSONObject) = Movie(
            o.getInt("id"), o.getString("title"), o.optString("year"), o.optString("overview"),
            o.text("poster"), o.text("backdrop"), o.optString("genres"),
        )
    }
}

/** org.json turns a JSON null into the string "null". */
fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).ifEmpty { null }

data class Progress(val movie: Movie, val position: Double, val duration: Double, val updatedAt: Long = 0L) {
    val fraction get() = if (duration > 0) (position / duration).toFloat().coerceIn(0f, 1f) else 0f
}

class Shelf(val name: String, val movies: List<Movie>, val wide: Boolean = false)

class Details(val runtime: String, val genres: String, val similar: List<Movie>)
