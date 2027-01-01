package tv.mymovies

/** Pure playback rules, kept free of Android so they can be unit tested. */
object PlayerLogic {
    private val ID = Regex("""\{\w+\}""")
    private val PRIVATE_HOST = Regex("""^(localhost|10\.|127\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.).*""")

    /** Accepts "myurl", "https://myurl/movies" or a full pattern such as "https://myurl/movies/{tmdbId}". */
    fun movieUrl(server: String, id: String): String {
        var base = server.trim().trimEnd('/')
        if (!base.contains("://")) base = (if (PRIVATE_HOST.matches(base)) "http://" else "https://") + base
        return when {
            ID.containsMatchIn(base) -> base.replace(ID, id)
            base.endsWith("/movie") || base.endsWith("/movies") -> "$base/$id"
            else -> "$base/movies/$id"
        }
    }

    /** Adds or replaces query values on a page address, keeping other parameters and the #fragment. */
    fun withParams(url: String, params: Map<String, String>): String {
        if (params.isEmpty()) return url
        val hashAt = url.indexOf('#')
        val hash = if (hashAt >= 0) url.substring(hashAt) else ""
        val body = if (hashAt >= 0) url.substring(0, hashAt) else url
        val queryAt = body.indexOf('?')
        val base = if (queryAt >= 0) body.substring(0, queryAt) else body
        val kept = if (queryAt >= 0) body.substring(queryAt + 1).split('&')
            .filter { it.isNotEmpty() && it.substringBefore('=') !in params.keys } else emptyList()
        val enc = { s: String -> java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20") }
        return base + "?" + (kept + params.map { "${it.key}=${enc(it.value)}" }).joinToString("&") + hash
    }

    enum class ProgressChange { IGNORE, CLEAR, SAVE }

    /** Newer progress wins; a film watched past 95% is cleared, and anything under 30 s is not a saved place. */
    fun progressChange(hasLocal: Boolean, localUpdatedAt: Long, position: Double, duration: Double, updatedAt: Long): ProgressChange = when {
        !position.isFinite() || !duration.isFinite() || duration <= 0.0 || position < 30.0 -> ProgressChange.IGNORE
        hasLocal && updatedAt < localUpdatedAt -> ProgressChange.IGNORE
        position > duration * 0.95 -> ProgressChange.CLEAR
        else -> ProgressChange.SAVE
    }

    /** True for the server's own host and its subdomains. Addresses without a host, such as blob:, stay inside the page. */
    fun sameSite(url: String, server: String): Boolean {
        fun host(u: String) = runCatching { java.net.URI(u.substringBefore('?').substringBefore('#')).host }.getOrNull()?.lowercase()
        if (!url.startsWith("http", true) && !url.startsWith("ws", true)) return true
        val home = host(server) ?: return false
        return host(url)?.let { it == home || it.endsWith(".$home") } == true
    }

    private val TRACKERS = setOf(
        "google-analytics.com", "googletagmanager.com", "googletagservices.com", "googlesyndication.com", "googleadservices.com", "doubleclick.net",
        "adservice.google.com", "connect.facebook.net", "amazon-adsystem.com", "scorecardresearch.com", "quantserve.com", "hotjar.com", "clarity.ms",
        "cloudflareinsights.com", "mc.yandex.ru", "histats.com", "whos.amung.us", "mixpanel.com", "segment.io", "popads.net", "popcash.net",
        "propellerads.com", "adsterra.com", "exoclick.com", "juicyads.com", "hilltopads.net", "taboola.com", "outbrain.com", "criteo.com", "adnxs.com",
    )

    /** True for well-known ad and visitor-counting services, and their subdomains. None of them serve films. */
    fun isTracker(host: String?): Boolean {
        var h = host?.lowercase() ?: return false
        while (h !in TRACKERS) h = h.substringAfter('.', "").ifEmpty { return false }
        return true
    }

    fun quality(width: Int, height: Int): String = when {
        width <= 0 && height <= 0 -> "Original"
        width >= 3200 || height >= 1800 -> "4K"
        width >= 2400 || height >= 1300 -> "1440p"
        width >= 1800 || height >= 1000 -> "1080p"
        width >= 1200 || height >= 700 -> "720p"
        else -> "${height}p"
    }

    fun track(label: String?, language: String?, fallback: String): String =
        label?.takeIf { it.isNotBlank() } ?: language?.takeIf { it != "und" }?.let { java.util.Locale.forLanguageTag(it).getDisplayLanguage(java.util.Locale.ENGLISH) }?.takeIf { it.isNotBlank() } ?: fallback

    fun channels(count: Int): String = when (count) { 6 -> " 5.1"; 8 -> " 7.1"; else -> "" }

    /** Signed audio delay in ms: positive plays the sound earlier than the picture, negative later. */
    fun audioDelayLabel(ms: Int): String = when {
        ms == 0 -> "Off"
        ms > 0 -> "$ms ms earlier"
        else -> "${-ms} ms later"
    }

    /** Signed subtitle delay in ms: positive shows the lines later, negative earlier. */
    fun subtitleDelayLabel(ms: Int): String =
        if (ms == 0) "Off" else "${(kotlin.math.abs(ms) / 1000.0).toBigDecimal().stripTrailingZeros().toPlainString()} s ${if (ms > 0) "later" else "earlier"}"

    /** Snaps a declared or measured frame rate to the nearest standard one (23.976, 24, 25, 30, 50, 60). */
    fun standardRate(fps: Float): Float = when {
        fps < 5f -> 0f
        else -> listOf(23.976f, 24f, 25f, 29.97f, 30f, 48f, 50f, 59.94f, 60f)
            .map { it to kotlin.math.abs(it - fps) }
            .filter { it.second <= 1.5f }
            .minByOrNull { it.second }?.first ?: fps
    }

    /** Bytes and seconds behind to keep in memory. Both share one budget, so a long back buffer would starve a high-bitrate film. */
    class Memory(val bytes: Int, val behindMs: Int)
    fun memory(heapBytes: Long) = Memory(
        (heapBytes * 11 / 20).coerceIn(64L shl 20, 320L shl 20).toInt(),
        if (heapBytes >= 400L shl 20) 20_000 else 10_000,
    )

    /** How long to wait before trying again after a playback error, or null to give up. Codes are Media3's PlaybackException ones. */
    fun retryDelayMs(errorCode: Int, attempt: Int): Long? = when (errorCode) {
        1003, 2000, 2001, 2002 -> listOf(1_000L, 2_000L, 4_000L).getOrNull(attempt)
        // The decoder can be lost for a moment, for example when another app takes it.
        4001, 4003, 4006 -> if (attempt == 0) 500L else null
        else -> null
    }

    /** Holding the button makes each step larger; the first step is the page's own skip size. */
    fun skipStep(repeatCount: Int, base: Int = 10): Int {
        val first = base.coerceIn(1, 120)
        return when {
            repeatCount < 8 -> first
            repeatCount < 24 -> maxOf(first, 30)
            else -> maxOf(first, 60)
        }
    }

    fun clock(seconds: Double): String {
        val s = seconds.toLong().coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
        else "%d:%02d".format(s / 60, s % 60)
    }
}
