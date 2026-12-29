package tv.mymovies

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Plays the film with the TV's own player, or on the server's page when that is what it sends. */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity(), Controls, Player.Listener {
    private lateinit var store: Store
    private lateinit var model: PlayerModel
    private lateinit var player: ExoPlayer
    private lateinit var view: PlayerView
    private lateinit var root: FrameLayout
    private var web: WebFilm? = null
    private var page = JSONObject()
    private var finished = false
    private var resumeAt = 0.0
    /** Bumped for each page, so a late message from a page that was replaced can't change the new one. */
    private var generation = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        store = Store(this)
        resumeAt = intent.getDoubleExtra("start", 0.0)
        model = PlayerModel(Movie.fromJson(JSONObject(intent.getStringExtra("movie")!!)), this)

        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setDefaultRequestProperties(mapOf("Accept" to Source.ACCEPT))
        player = ExoPlayer.Builder(this, DefaultRenderersFactory(this).setEnableDecoderFallback(true))
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
            // Start after one second of video, then keep up to a minute ready against network dips.
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(30_000, 60_000, 1_000, 3_000).build())
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .build()
        player.addListener(this)

        view = PlayerView(this).apply { useController = false; setShutterBackgroundColor(Color.BLACK); player = this@PlayerActivity.player }
        styleSubtitles()
        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(view)
            addView(ComposeView(context).apply { setContent { PlayerScreen(model) } })
        }
        setContentView(root)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION

        lifecycleScope.launch { start(withContext(Dispatchers.IO) { Source.find(PlayerLogic.movieUrl(store.server, "${model.movie.id}")) }) }
        lifecycleScope.launch { watch() }
    }

    private fun start(source: Source) = when (source) {
        is Source.Problem -> model.problem = source
        is Source.Web -> openPage(source.url)
        is Source.Video -> {
            val type = when (source.kind) { Source.Kind.HLS -> MimeTypes.APPLICATION_M3U8; Source.Kind.DASH -> MimeTypes.APPLICATION_MPD; Source.Kind.FILE -> null }
            player.setMediaItem(MediaItem.Builder().setUri(source.url).setMimeType(type).build(), (intent.getDoubleExtra("start", 0.0) * 1000).toLong())
            player.playWhenReady = true
            player.prepare()
        }
    }

    private fun openPage(url: String) {
        root.removeView(view)
        val gen = ++generation
        web = WebFilm(this, url, resumeAt, store.audioSyncMs, 0, store.webQuality, store.subtitleSize, store.subtitleBox,
            { s -> if (gen == generation) onPage(s) }) { p -> if (gen == generation) { save(); model.started = false; model.problem = p } }
            .also { root.addView(it, 0) }
    }

    /** Sync and quality apply as the film loads, so changing them loads it again at the same place. */
    private fun reopenPage(old: WebFilm) {
        if (model.started) resumeAt = model.position
        save()
        model.started = false
        page = JSONObject()
        root.removeView(old)
        old.release()
        openPage(old.currentUrl())
        model.tracks++
    }

    private fun onPage(s: JSONObject) {
        if (finished) return
        val subsChanged = "${s.optJSONArray("subs")}" != "${page.optJSONArray("subs")}"
        page = s
        model.position = s.optDouble("pos", 0.0)
        model.duration = s.optDouble("dur", 0.0)
        model.buffered = s.optDouble("buf", 0.0)
        model.playing = !s.optBoolean("paused")
        model.buffering = s.optBoolean("waiting")
        if (s.optInt("total") > 0) model.started = true
        if (subsChanged) model.tracks++
        if (s.optInt("error") != 0) { save(); model.started = false; model.problem = Source.Problem("The page couldn't play this film", "Media error ${s.optInt("error")}.") }
        else if (s.optBoolean("ended")) ended()
    }

    private suspend fun watch() {
        var ticks = 0
        while (true) {
            delay(250)
            if (!model.started) continue
            if (web == null) {
                model.position = player.currentPosition / 1000.0
                model.buffered = player.bufferedPosition / 1000.0
            }
            if (++ticks % 40 == 0 && model.playing) save()
        }
    }

    private fun save() { if (model.started && !finished) store.saveProgress(model.movie, model.position, model.duration) }

    // Player events

    override fun onRenderedFirstFrame() { model.started = true }

    override fun onEvents(player: Player, events: Player.Events) {
        model.playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        model.buffering = player.playbackState == Player.STATE_BUFFERING
        model.duration = player.duration.let { if (it == C.TIME_UNSET) 0.0 else it / 1000.0 }
    }

    override fun onTracksChanged(tracks: Tracks) { model.tracks++ }

    override fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_ENDED) ended()
    }

    private fun ended() {
        finished = true
        store.clearProgress(model.movie.id)
        finish()
    }

    override fun onPlayerError(error: PlaybackException) {
        save()
        model.started = false
        model.problem = when (error.errorCode) {
            in 2000..2999 -> Source.Problem("The connection to your server dropped", "Your place is saved. Open the film again to continue.")
            in 3000..3999 -> Source.Problem("The app can't read this file", "MP4, MKV, WebM, HLS and DASH work.")
            in 4000..4999 -> Source.Problem("Your TV can't decode this video", "It may use a format this Bravia doesn't support (${error.errorCodeName}).")
            else -> Source.Problem("Playback stopped", error.errorCodeName)
        }
    }

    // Menus

    override fun togglePlay() { web?.let { return it.send("toggle") }; if (player.playWhenReady) player.pause() else player.play() }
    override fun seekTo(seconds: Double) { web?.send("seek", seconds) ?: player.seekTo((seconds * 1000).toLong()) }
    override fun subtitlesOn() = if (web != null) pageSubs().any { it.optBoolean("on") } else player.currentTracks.isTypeSelected(C.TRACK_TYPE_TEXT)

    override fun toggleSubtitles() {
        web?.let { w ->
            val subs = pageSubs()
            w.send("subs", if (subtitlesOn()) -1 else subs.indexOfFirst { it.optString("lang").startsWith("en") }.coerceAtLeast(0))
            model.tracks++
            return
        }
        if (subtitlesOn()) return subtitlesOff()
        val all = tracks(C.TRACK_TYPE_TEXT)
        (all.firstOrNull { (g, i) -> g.getTrackFormat(i).language?.startsWith("en") == true } ?: all.firstOrNull())?.let { (g, i) -> pick(g, i) }
    }

    private fun subtitlesOff() { player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build(); model.tracks++ }

    private fun tracks(type: Int) = player.currentTracks.groups.filter { it.type == type }
        .flatMap { g -> (0 until g.length).filter { g.isTrackSupported(it) }.map { g to it } }

    private fun pick(g: Tracks.Group, i: Int) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(g.type, false).setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
        model.tracks++
    }

    private fun chosen(type: Int) = player.trackSelectionParameters.overrides.values.any { it.type == type }

    private fun pageSubs() = page.optJSONArray("subs")?.let { a -> List(a.length()) { a.getJSONObject(it) } }.orEmpty()

    /** A page only exposes some choices; the rest are up to the page. */
    private fun pageOptions(web: WebFilm, p: Page): List<Option> = when (p) {
        Page.QUALITY -> {
            val levels = page.optJSONArray("levels")?.let { a -> List(a.length()) { a.getJSONObject(it) } }.orEmpty()
                .filter { it.optInt("h") > 0 }.distinctBy { it.optInt("h") }.sortedByDescending { it.optInt("h") }
            val auto = Option("Auto", store.webQuality == 0) { if (store.webQuality != 0) { store.webQuality = 0; reopenPage(web) } }
            if (levels.isEmpty()) listOf(auto) else listOf(auto) + levels.map { l ->
                val h = l.optInt("h"); val w = l.optInt("w")
                Option(PlayerLogic.quality(w, h), store.webQuality == h) { if (store.webQuality != h) { store.webQuality = h; reopenPage(web) } }
            }
        }
        Page.AUDIO -> if (!page.optBoolean("separateAudio")) emptyList() else (0..400 step 20).map { ms ->
            Option(if (ms == 0) "Off" else "$ms ms earlier", store.audioSyncMs == ms) { if (store.audioSyncMs != ms) { store.audioSyncMs = ms; reopenPage(web) } }
        }
        Page.SUBTITLES -> pageSubs().let { all ->
            if (all.isEmpty()) emptyList() else listOf(Option("Off", !subtitlesOn()) { web.send("subs", -1); model.tracks++ }) + all.mapIndexed { n, t ->
                Option(PlayerLogic.track(t.optString("label"), t.optString("lang").ifEmpty { null }, "Track ${n + 1}"), t.optBoolean("on")) { web.send("subs", n); model.tracks++ }
            }
        }
        Page.SPEED -> SPEEDS.map { s -> Option(if (s == 1f) "Normal" else "${s}x", page.optDouble("speed", 1.0).toFloat() == s) { web.send("speed", s); model.tracks++ } }
        Page.STYLE -> listOf("Small" to .042f, "Medium" to .053f, "Large" to .07f).map { (n, v) ->
            Option("$n text", store.subtitleSize == v) { store.subtitleSize = v; web.sendStyle(v, store.subtitleBox); model.tracks++ }
        } + listOf(false, true).map { b ->
            Option(if (b) "Dark box behind text" else "Outline only", store.subtitleBox == b) { store.subtitleBox = b; web.sendStyle(store.subtitleSize, b); model.tracks++ }
        }
        else -> emptyList()
    }

    override fun options(page: Page): List<Option> = web?.let { pageOptions(it, page) } ?: when (page) {
        Page.MAIN -> emptyList()
        Page.QUALITY -> {
            val all = tracks(C.TRACK_TYPE_VIDEO).sortedByDescending { (g, i) -> g.getTrackFormat(i).run { height * 100_000L + bitrate / 1000 } }
            fun label(t: Pair<Tracks.Group, Int>) = PlayerLogic.quality(t.first.getTrackFormat(t.second).width, t.first.getTrackFormat(t.second).height)
            if (all.size < 2) all.map { Option(label(it), true) {} }
            else listOf(Option("Auto", !chosen(C.TRACK_TYPE_VIDEO)) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO).build(); model.tracks++
            }) + all.distinctBy(::label).map { (g, i) -> Option(label(g to i), chosen(C.TRACK_TYPE_VIDEO) && g.isTrackSelected(i)) { pick(g, i) } }
        }
        Page.AUDIO -> tracks(C.TRACK_TYPE_AUDIO).mapIndexed { n, (g, i) ->
            val f = g.getTrackFormat(i)
            Option(PlayerLogic.track(f.label, f.language, "Track ${n + 1}") + PlayerLogic.channels(f.channelCount), g.isTrackSelected(i)) { pick(g, i) }
        }
        Page.SUBTITLES -> tracks(C.TRACK_TYPE_TEXT).let { all ->
            if (all.isEmpty()) emptyList() else listOf(Option("Off", !subtitlesOn()) { subtitlesOff() }) + all.mapIndexed { n, (g, i) ->
                Option(PlayerLogic.track(g.getTrackFormat(i).label, g.getTrackFormat(i).language, "Track ${n + 1}"), g.isTrackSelected(i)) { pick(g, i) }
            }
        }
        Page.SPEED -> SPEEDS.map { s -> Option(if (s == 1f) "Normal" else "${s}x", player.playbackParameters.speed == s) { player.setPlaybackSpeed(s); model.tracks++ } }
        Page.STYLE -> listOf("Small" to .042f, "Medium" to .053f, "Large" to .07f).map { (n, v) -> Option("$n text", store.subtitleSize == v) { store.subtitleSize = v; styleSubtitles() } } +
            listOf(false, true).map { b -> Option(if (b) "Dark box behind text" else "Outline only", store.subtitleBox == b) { store.subtitleBox = b; styleSubtitles() } }
    }

    private fun styleSubtitles() {
        view.subtitleView?.run {
            setApplyEmbeddedStyles(false)
            setFractionalTextSize(store.subtitleSize)
            setStyle(CaptionStyleCompat(Color.WHITE, if (store.subtitleBox) 0xB3000000.toInt() else Color.TRANSPARENT, Color.TRANSPARENT,
                if (store.subtitleBox) CaptionStyleCompat.EDGE_TYPE_NONE else CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, resources.getFont(R.font.source_sans)))
        }
        model.tracks++
    }

    // Public Android API; lint flags it only because androidx re-declares it.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && model.key(event.keyCode, event.repeatCount)) { swallowed = event.keyCode; return true }
        // The release of a press the menus used must not reach Android, or Back would also close the film.
        if (event.action == KeyEvent.ACTION_UP && swallowed == event.keyCode) { swallowed = 0; return true }
        return super.dispatchKeyEvent(event)
    }
    private var swallowed = 0

    override fun onStart() { super.onStart(); web?.resume() }
    override fun onStop() { save(); player.pause(); web?.pause(); super.onStop() }
    override fun onDestroy() { web?.release(); player.release(); super.onDestroy() }

    companion object {
        private val SPEEDS = listOf(.75f, 1f, 1.25f, 1.5f, 2f)

        fun intent(from: Context, movie: Movie, start: Double): Intent = Intent(from, PlayerActivity::class.java)
            .putExtra("movie", movie.toJson().toString())
            .putExtra("start", start)
    }
}
