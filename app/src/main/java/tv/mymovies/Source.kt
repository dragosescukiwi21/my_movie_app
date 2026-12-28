package tv.mymovies

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** What the server's movie address turned out to be. */
sealed interface Source {
    enum class Kind { FILE, HLS, DASH }
    data class Video(val url: String, val kind: Kind) : Source
    data class Web(val url: String) : Source
    data class Problem(val title: String, val hint: String = "") : Source

    companion object {
        /** Sent with every request, so one address can serve browsers a page and the app the video. */
        const val ACCEPT = "video/*, application/vnd.apple.mpegurl, application/dash+xml"
        private val http = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()

        /** Asks once what is there, because the address has no file extension to tell. Blocking. */
        fun find(url: String): Source = try {
            val request = Request.Builder().url(url).header("Accept", ACCEPT).header("Range", "bytes=0-").build()
            http.newCall(request).execute().use {
                val type = it.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
                when {
                    it.code == 404 || it.code == 410 -> Problem("This film isn't on your server")
                    !it.isSuccessful -> Problem("Your server answered with error ${it.code}")
                    type == "text/html" -> Web(url)
                    "mpegurl" in type -> Video(url, Kind.HLS)
                    type == "application/dash+xml" -> Video(url, Kind.DASH)
                    else -> Video(url, Kind.FILE)
                }
            }
        } catch (e: IOException) {
            Problem("Can't reach your server", "Check the server address and that the TV is on the same network.")
        } catch (e: IllegalArgumentException) {
            Problem("The server address isn't valid", "Check it in Settings.")
        }
    }
}
