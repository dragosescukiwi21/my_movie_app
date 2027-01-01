package tv.mymovies

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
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
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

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
    private var pageSettings = JSONObject()
    private var subtitleSynced = false
    private var finished = false
    private var resumeAt = 0.0
    /** Bumped for each page, so a late message from a page that was replaced can't change the new one. */
    private var generation = 0
    /** Video frame rate, used to ask the screen to match it and for the live stats. */
    private var frameRate = 0f
    private var statsAt = 0L
    private var statRendered = 0
    private var statDropped = 0
    private var playedMs = 0L
    private var lastTick = 0L
    /** Tries since the film last played well, and whether one is under way. */
    private var retries = 0
    private var recovering = false
    private var healthyMs = 0L
    /** Where a skip is heading, until the player has got there. */
    private var pendingSeek: Double? = null
    private var seekJob: Job? = null
    private var seekAt = 0L
    private val netBytes = AtomicLong()
    private var statsUiAt = 0L
    private var statsUiBytes = -1L
    private val netListener = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            if (isNetwork) netBytes.addAndGet(bytesTransferred.toLong())
        }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        store = Store(this)
        resumeAt = intent.getDoubleExtra("start", 0.0)
        model = PlayerModel(Movie.fromJson(JSONObject(intent.getStringExtra("movie")!!)), this)
        model.showStats = store.showStats
        if (model.showStats) model.stats = "Collecting stats…"

        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(mapOf("Accept" to Source.ACCEPT))
            .setTransferListener(netListener)
        val memory = PlayerLogic.memory(Runtime.getRuntime().maxMemory())
        player = ExoPlayer.Builder(this, DefaultRenderersFactory(this).setEnableDecoderFallback(true))
            // More tries than the default 3, which run while the buffer still plays.
            .setMediaSourceFactory(DefaultMediaSourceFactory(http).setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(6)))
            // Start after one second of video, then keep up to two minutes ready against network dips.
            // Loading resumes at one minute, and some of what was played stays so a short jump back doesn't reload.
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(60_000, 120_000, 1_000, 3_000)
                .setTargetBufferBytes(memory.bytes).setBackBuffer(memory.behindMs, true).build())
            // Let the screen match the film's frame rate where the TV offers a matching mode.
            .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .build()
        player.addListener(this)

        view = PlayerView(this).apply { useController = false; setShutterBackgroundColor(Color.BLACK); player = this@PlayerActivity.player }
        (view.videoSurfaceView as? SurfaceView)?.holder?.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) = applySurfaceRate()
            override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) = applySurfaceRate()
            override fun surfaceDestroyed(h: SurfaceHolder) {}
        })
        styleSubtitles()
        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(view)
            addView(ComposeView(context).apply { setContent { PlayerScreen(model) } })
        }
        setContentView(root)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION

        open()
        lifecycleScope.launch { watch() }
    }

    private fun open() {
        lifecycleScope.launch { start(withContext(Dispatchers.IO) { Source.find(PlayerLogic.movieUrl(store.server, "${model.movie.id}")) }) }
    }

    override fun retry() {
        model.problem = null
        retries = 0
        val old = web
        when {
            old != null -> reopenPage(old)
            player.mediaItemCount > 0 -> { player.prepare(); player.play() }
            else -> open()
        }
    }

    private fun start(source: Source) = when (source) {
        is Source.Problem -> model.problem = source
        is Source.Web -> openPage(source.url)
        is Source.Video -> {
            val now = SystemClock.elapsedRealtime()
            statsAt = now; lastTick = now; playedMs = 0
            val c = player.videoDecoderCounters
            statRendered = c?.renderedOutputBufferCount ?: 0
            statDropped = c?.droppedBufferCount ?: 0
            Log.i(TAG, "Display modes: ${activeDisplay()?.supportedModes?.joinToString { "${it.physicalWidth}x${it.physicalHeight}@${it.refreshRate}" }}")
            val type = when (source.kind) { Source.Kind.HLS -> MimeTypes.APPLICATION_M3U8; Source.Kind.DASH -> MimeTypes.APPLICATION_MPD; Source.Kind.FILE -> null }
            player.setMediaItem(MediaItem.Builder().setUri(source.url).setMimeType(type).build(), (intent.getDoubleExtra("start", 0.0) * 1000).toLong())
            player.playWhenReady = true
            player.prepare()
        }
    }

    private fun openPage(url: String) {
        root.removeView(view)
        val gen = ++generation
        frameRate = 0f
        pageSettings = JSONObject()
        subtitleSynced = false
        model.skipSeconds = 10
        statsUiAt = 0
        statsUiBytes = -1
        if (model.showStats) model.stats = "Collecting stats…"
        web = WebFilm(
            this, pageUrl(url), resumeAt, store.audioSyncMs, 0, store.webQuality, store.subtitleSize, store.subtitleBox,
            onState = { s -> if (gen == generation) onPage(s) },
            onProblem = { p -> if (gen == generation) { save(); model.started = false; model.problem = p } },
            onProgress = { pos, dur, at -> if (gen == generation && !finished) store.syncProgress(model.movie, pos, dur, at) },
            onSettings = { s -> if (gen == generation) onSettings(s) },
            movieId = model.movie.id,
            subtitleDelayMs = store.subtitleDelayMs(model.movie.id),
        ).also { root.addView(it, 0) }
    }

    /** The page's own app options travel in the query: start in the app's place, without its title or poster. */
    private fun pageUrl(url: String): String {
        val params = linkedMapOf(
            "autoplay" to "true", "title" to "false", "poster" to "false",
            "startAt" to resumeAt.coerceAtLeast(0.0).toLong().toString(),
        )
        return PlayerLogic.withParams(url, params)
    }

    /** Quality applies as the film loads, so changing it loads it again at the same place. */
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
        val subsChanged = s.optJSONArray("subs") !== page.optJSONArray("subs")
        val oldSrc = page.optInt("src", -1)
        val choicesChanged = s.optInt("src", -1) != oldSrc ||
            s.optJSONArray("srcs") !== page.optJSONArray("srcs") ||
            s.optJSONArray("srcBad") !== page.optJSONArray("srcBad")
        page = s
        val fps = s.optDouble("fps", 0.0)
        if (fps >= 5.0) noteFrameRate(fps.toFloat())
        if (pendingSeek == null) model.position = s.optDouble("pos", 0.0)
        model.duration = s.optDouble("dur", 0.0)
        model.buffered = s.optDouble("buf", 0.0)
        model.playing = !s.optBoolean("paused")
        model.buffering = s.optBoolean("waiting")
        // A slow page can start after "No video found"; drop the message once the film really plays.
        if (model.problem != null && s.optInt("total") > 0 && model.playing && !model.buffering) model.problem = null
        if (s.optInt("total") > 0 && model.problem == null) model.started = true
        // Where Retry continues; a page that fails can report 0 first.
        if (model.started && model.position > 1) resumeAt = model.position
        if (subsChanged || choicesChanged) model.tracks++
        if (s.optInt("src", -1) != oldSrc) model.focusCurrent()
        updateWebStats(s)
        // A single video error can be transient: Chromium often recreates a decoder and carries on. The page
        // reports a real dead end through its "Playback failed" overlay, which WebFilm handles separately.
        if (s.optBoolean("ended")) ended()
        else syncSubtitles()
    }

    private fun onSettings(s: JSONObject) {
        pageSettings = s
        model.skipSeconds = s.optInt("seekSeconds", 10).coerceIn(1, 120)
        syncSubtitles()
    }

    /** Restores the subtitle track picked last time, or enables the page's default track when the page would. */
    private fun syncSubtitles() {
        if (subtitleSynced) return
        val subs = pageSubs()
        if (subs.isEmpty()) return
        val saved = store.subtitleTrack
        val pick: Int? = when {
            saved != null -> if (saved.isEmpty()) -1 else subs.indexOfFirst { it.optString("label") == saved }.takeIf { it >= 0 }
            pageSettings.optBoolean("autoEnableSubtitles") -> subs.indexOfFirst { it.optString("lang").startsWith("en") }.let { if (it >= 0) it else 0 }
            else -> return
        }
        subtitleSynced = true
        val on = subs.any { it.optBoolean("on") }
        if (pick == null || pick < 0) {
            if (on) { web?.send("subs", -1); model.tracks++ }
        } else if (!subs[pick].optBoolean("on")) {
            web?.send("subs", pick)
            model.tracks++
        }
    }

    private fun pickSub(web: WebFilm, index: Int) {
        val subs = pageSubs()
        web.send("subs", index)
        store.subtitleTrack = if (index in subs.indices) subs[index].optString("label") else ""
        subtitleSynced = true
        model.tracks++
    }

    private suspend fun watch() {
        var ticks = 0
        while (true) {
            delay(250)
            val now = SystemClock.elapsedRealtime()
            val dt = (now - lastTick).coerceIn(0, 1_000)
            lastTick = now
            if (web == null && model.started && model.playing && !model.buffering) {
                playedMs += dt
                healthyMs += dt
                if (healthyMs >= 30_000) retries = 0
            }
            if (model.showStats && web == null && (statsUiAt == 0L || now - statsUiAt >= 700)) {
                val bytes = netBytes.get()
                val speed = if (statsUiBytes >= 0 && statsUiAt > 0) mbps(bytes - statsUiBytes, now - statsUiAt) else 0.0
                model.stats = nativeStats(speed)
                statsUiAt = now
                statsUiBytes = bytes
            }
            if (!model.started) continue
            if (web == null) {
                if (pendingSeek == null) model.position = player.currentPosition / 1000.0
                model.buffered = player.bufferedPosition / 1000.0
                if (now - statsAt >= 10_000) logStats(now)
                // Some files don't declare a frame rate; measure it from the rendered frames.
                if (frameRate <= 0f && playedMs >= 3_000) {
                    val rendered = player.videoDecoderCounters?.renderedOutputBufferCount ?: 0
                    val measured = rendered * 1000f / playedMs
                    if (measured > 5f) noteFrameRate(measured)
                }
            }
            if (++ticks % 40 == 0 && model.playing) save()
        }
    }

    private fun save() { if (model.started && !finished) store.saveProgress(model.movie, model.position, model.duration) }

    private fun mbps(bytes: Long, ms: Long) = if (ms <= 0 || bytes <= 0) 0.0 else bytes * 8.0 / ms / 1000.0
    private fun one(v: Number) = "%.1f".format(Locale.US, v.toDouble())

    private fun updateWebStats(s: JSONObject) {
        if (!model.showStats) return
        val now = SystemClock.elapsedRealtime()
        if (statsUiAt != 0L && now - statsUiAt < 700) return
        val speed = s.optDouble("mbps", 0.0)
        val srcs = s.optJSONArray("srcs")
        val src = srcs?.optString(s.optInt("src", -1)).orEmpty().ifEmpty { "Page" }
        val showing = s.optJSONArray("subs")?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optBoolean("on") }.joinToString { it.optString("label") }
        }.orEmpty()
        val dropped = s.optInt("dropped")
        val total = s.optInt("total")
        val pct = if (total > 0) dropped * 100.0 / total else 0.0
        val ahead = (s.optDouble("buf") - s.optDouble("pos")).coerceAtLeast(0.0)
        val movable = s.optString("audio").isNotEmpty()
        val codec = s.optString("codec")
        val lines = mutableListOf(
            "Page • $src • ${s.optInt("w")}x${s.optInt("h")} • ${one(s.optDouble("fps"))} fps" + (if (codec.isNotEmpty()) " • $codec" else ""),
            "Speed ${one(speed)} Mbps" + (if (movable) " • audio ${PlayerLogic.audioDelayLabel(store.audioSyncMs)}" else ""),
            "Buffer ${one(ahead)} s ahead • dropped $dropped/$total (${one(pct)}%)",
        )
        lines += "Blocked ${s.optInt("blocked")} ad/tracker requests, ${s.optInt("resumes")} resumes by the page"
        if (showing.isNotEmpty()) lines += "Subtitles $showing • delay ${PlayerLogic.subtitleDelayLabel(store.subtitleDelayMs(model.movie.id))}"
        model.stats = lines.joinToString("\n")
        statsUiAt = now
    }

    private fun nativeStats(speedMbps: Double): String {
        val f = player.videoFormat
        val w = f?.width?.takeIf { it > 0 } ?: player.videoSize.width
        val h = f?.height?.takeIf { it > 0 } ?: player.videoSize.height
        val c = player.videoDecoderCounters
        val dropped = c?.droppedBufferCount ?: 0
        val rendered = c?.renderedOutputBufferCount ?: 0
        val total = dropped + rendered
        val pct = if (total > 0) dropped * 100.0 / total else 0.0
        val fps = f?.frameRate?.takeIf { it > 0f } ?: frameRate
        val codec = (f?.codecs ?: f?.sampleMimeType).orEmpty()
        val bitrate = (f?.bitrate ?: 0) / 1_000_000.0
        val ahead = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0) / 1000.0
        val screen = activeDisplay()?.mode
        return listOf(
            "TV player • ${w}x$h • ${one(fps)} fps" + (if (codec.isNotEmpty()) " • $codec" else ""),
            "Speed ${one(speedMbps)} Mbps" + (if (bitrate > 0) " • stream ${one(bitrate)} Mbps" else ""),
            "Buffer ${one(ahead)} s ahead • dropped $dropped/$total (${one(pct)}%)",
            "Screen ${screen?.physicalWidth}x${screen?.physicalHeight}@${one(screen?.refreshRate ?: 0.0)} Hz",
        ).joinToString("\n")
    }

    // Player events

    override fun onRenderedFirstFrame() { model.started = true }

    override fun onEvents(player: Player, events: Player.Events) {
        model.playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        model.buffering = recovering || player.playbackState == Player.STATE_BUFFERING
        model.duration = player.duration.let { if (it == C.TIME_UNSET) 0.0 else it / 1000.0 }
    }

    override fun onTracksChanged(tracks: Tracks) {
        model.tracks++
        for (g in tracks.groups) {
            if (g.type != C.TRACK_TYPE_VIDEO) continue
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                if (f.frameRate > 0f && (g.length == 1 || g.isTrackSelected(i))) { noteFrameRate(f.frameRate); return }
            }
        }
    }

    override fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_READY) recovering = false
        if (state == Player.STATE_ENDED) ended()
    }

    private fun ended() {
        finished = true
        store.clearProgress(model.movie.id)
        finish()
    }

    override fun onPlayerError(error: PlaybackException) {
        save()
        healthyMs = 0
        PlayerLogic.retryDelayMs(error.errorCode, retries)?.let { wait ->
            retries++
            recovering = true
            Log.w(TAG, "${error.errorCodeName}, try $retries in $wait ms")
            // Preparing again continues from the same place.
            lifecycleScope.launch { delay(wait); player.prepare() }
            return
        }
        recovering = false
        model.started = false
        model.problem = when (error.errorCode) {
            in 2000..2999 -> Source.Problem("The connection to your server dropped", "Your place is saved.")
            in 3000..3999 -> Source.Problem("The app can't read this file", "MP4, MKV, WebM, HLS and DASH work.")
            in 4000..4999 -> Source.Problem("Your TV can't decode this video", "It may use a format this Bravia doesn't support (${error.errorCodeName}).")
            else -> Source.Problem("Playback stopped", error.errorCodeName)
        }
    }

    // Menus

    override fun togglePlay() { web?.let { return it.send("toggle") }; if (player.playWhenReady) player.pause() else player.play() }

    /** The first press skips at once. While more follow, only the last place is loaded, not every step on the way. */
    override fun seekTo(seconds: Double) {
        val now = SystemClock.elapsedRealtime()
        val wait = if (now - seekAt < 400) 250L else 0L
        seekAt = now
        pendingSeek = seconds
        seekJob?.cancel()
        seekJob = lifecycleScope.launch {
            delay(wait)
            web?.send("seek", seconds) ?: player.seekTo((seconds * 1000).toLong())
            // The page still reports the old place for a moment.
            delay(400)
            pendingSeek = null
        }
    }

    override fun subtitlesOn() = if (web != null) pageSubs().any { it.optBoolean("on") } else player.currentTracks.isTypeSelected(C.TRACK_TYPE_TEXT)

    override fun toggleShowStats() {
        store.showStats = !store.showStats
        model.showStats = store.showStats
        statsUiAt = 0
        statsUiBytes = -1
        model.stats = if (model.showStats) "Collecting stats…" else ""
        model.tracks++
    }

    override fun toggleSubtitles() {
        web?.let { w ->
            val subs = pageSubs()
            if (subs.isEmpty()) return
            pickSub(w, if (subtitlesOn()) -1 else subs.indexOfFirst { it.optString("lang").startsWith("en") }.coerceAtLeast(0))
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
        Page.AUDIO -> when {
            page.optString("audio").isEmpty() -> listOf(Option("Original", true) {})
            else -> AUDIO_SYNC.map { ms ->
                Option(PlayerLogic.audioDelayLabel(ms), store.audioSyncMs == ms) {
                    if (store.audioSyncMs != ms) { store.audioSyncMs = ms; web.send("sync", ms); model.tracks++ }
                }
            }
        }
        Page.SOURCE -> {
            val labels = page.optJSONArray("srcs")?.let { a -> List(a.length()) { a.optString(it) } }.orEmpty()
            val bad = page.optJSONArray("srcBad")
            val current = page.optInt("src", -1)
            labels.mapIndexed { i, label -> Triple(i, label.ifEmpty { "Source ${i + 1}" }, bad?.optBoolean(i) == true) }
                .filter { (i, _, unsupported) -> i == current || !unsupported }
                .map { (i, label, unsupported) ->
                    Option(if (unsupported) "$label (unsupported)" else label, i == current) {
                        if (i != current) { web.send("source", i); model.tracks++ }
                    }
                }
        }
        Page.SUBTITLES -> pageSubs().let { all ->
            if (all.isEmpty()) emptyList() else listOf(Option("Off", !subtitlesOn()) { pickSub(web, -1) }) + all.mapIndexed { n, t ->
                Option(PlayerLogic.track(t.optString("label"), t.optString("lang").ifEmpty { null }, "Track ${n + 1}"), t.optBoolean("on")) { pickSub(web, n) }
            }
        }
        Page.SPEED -> SPEEDS.map { s -> Option(if (s == 1f) "Normal" else "${s}x", page.optDouble("speed", 1.0).toFloat() == s) { web.send("speed", s); model.tracks++ } }
        Page.STYLE -> listOf("Small" to .042f, "Medium" to .053f, "Large" to .07f).map { (n, v) ->
            Option("$n text", store.subtitleSize == v) { store.subtitleSize = v; web.sendStyle(v, store.subtitleBox); model.tracks++ }
        } + listOf(false, true).map { b ->
            Option(if (b) "Dark box behind text" else "Outline only", store.subtitleBox == b) { store.subtitleBox = b; web.sendStyle(store.subtitleSize, b); model.tracks++ }
        }
        Page.SUBTITLE_DELAY -> if (pageSubs().isEmpty()) emptyList() else store.subtitleDelayMs(model.movie.id).let { now ->
            SUBTITLE_DELAY.map { ms ->
                Option(PlayerLogic.subtitleDelayLabel(ms), now == ms) { store.setSubtitleDelayMs(model.movie.id, ms); web.send("subDelay", ms); model.tracks++ }
            }
        }
        else -> emptyList()
    }

    override fun options(page: Page): List<Option> = web?.let { pageOptions(it, page) } ?: when (page) {
        Page.MAIN, Page.SOURCE, Page.SUBTITLE_DELAY -> emptyList()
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

    // Live stats for the TV's own player, in the same shape as WebFilm's (adb logcat -s Player).

    private fun activeDisplay(): Display? =
        if (Build.VERSION.SDK_INT >= 30) display else @Suppress("DEPRECATION") windowManager.defaultDisplay

    private fun noteFrameRate(raw: Float) {
        val rate = PlayerLogic.standardRate(raw)
        if (rate <= 0f || abs(rate - frameRate) < 0.05f) return
        frameRate = rate
        val d = activeDisplay()
        Log.i(TAG, "Video frame rate ${"%.3f".format(java.util.Locale.US, raw)} fps, screen modes ${d?.supportedModes?.joinToString { "${it.physicalWidth}x${it.physicalHeight}@${it.refreshRate}" }}")
        matchScreenRate(rate)
        applySurfaceRate()
    }

    /** Picks a screen mode with the film's refresh rate when the TV exposes one. */
    private fun matchScreenRate(rate: Float) {
        val d = activeDisplay() ?: return
        val modes = d.supportedModes
        val matching = modes.filter { abs(it.refreshRate - rate) <= 0.6f }
        if (matching.isEmpty()) {
            Log.i(TAG, "No ${rate} Hz mode (offers ${modes.map { it.refreshRate }.distinct().joinToString()}), keeping screen as is")
            return
        }
        val current = d.mode
        val pick = matching.sortedWith(
            compareByDescending<Display.Mode> { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
                .thenByDescending { it.physicalWidth.toLong() * it.physicalHeight }
                .thenBy { abs(it.refreshRate - rate) }
        ).first()
        if (window.attributes.preferredDisplayModeId == pick.modeId) return
        window.attributes = window.attributes.apply { preferredDisplayModeId = pick.modeId }
        Log.i(TAG, "Screen mode -> ${pick.physicalWidth}x${pick.physicalHeight}@${pick.refreshRate} Hz for ${rate} fps")
    }

    /** The same hint ExoPlayer uses for frame pacing; harmless when the panel can't change rate. */
    @SuppressLint("NewApi")
    private fun applySurfaceRate() {
        if (frameRate <= 0f) return
        web?.let { it.setFrameRate(frameRate); return }
        if (Build.VERSION.SDK_INT < 30) return
        val surface = (view.videoSurfaceView as? SurfaceView)?.holder?.surface ?: return
        if (!surface.isValid) return
        try {
            surface.setFrameRate(frameRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
        } catch (e: Exception) {
            Log.w(TAG, "setFrameRate($frameRate) failed: ${e.message}")
        }
    }

    private fun logStats(now: Long) {
        val c = player.videoDecoderCounters
        val rendered = c?.renderedOutputBufferCount ?: 0
        val droppedCount = c?.droppedBufferCount ?: 0
        // The counts start again if the decoder is recreated; count only what happened since last time.
        val dRendered = if (rendered >= statRendered) rendered - statRendered else rendered
        val dDropped = if (droppedCount >= statDropped) droppedCount - statDropped else droppedCount
        val f = player.videoFormat
        val declared = f?.frameRate ?: 0f
        val fps = if (dRendered > 0 && playedMs > 0) dRendered * 1000f / playedMs else declared
        val w = f?.width?.takeIf { it > 0 } ?: player.videoSize.width
        val h = f?.height?.takeIf { it > 0 } ?: player.videoSize.height
        val codec = f?.codecs ?: f?.sampleMimeType.orEmpty()
        val ahead = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0) / 1000
        val showing = tracks(C.TRACK_TYPE_TEXT).filter { (g, i) -> g.isTrackSelected(i) }
            .map { (g, i) -> g.getTrackFormat(i).let { PlayerLogic.track(it.label, it.language, "Track ${i + 1}") } }
            .distinct().joinToString()
        val memory = ActivityManager.MemoryInfo().also(getSystemService(ActivityManager::class.java)::getMemoryInfo)
        val screen = activeDisplay()?.mode
        Log.i(TAG, "${w}x${h} fullscreen=true $codec fps=${"%.1f".format(java.util.Locale.US, fps)} dropped=$dDropped/$dRendered separateAudio=false showing=$showing ahead=${ahead}s " +
            "free=${memory.availMem shr 20}/${memory.totalMem shr 20}MB${if (memory.lowMemory) " LOW" else ""} page=${root.width}x${root.height} screen=${screen?.physicalWidth}x${screen?.physicalHeight}@${screen?.refreshRate}")
        statsAt = now; statRendered = rendered; statDropped = droppedCount; playedMs = 0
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
        private const val TAG = "Player"
        private val SPEEDS = listOf(.75f, 1f, 1.25f, 1.5f, 2f)
        /** Quarter seconds near zero, then whole seconds: files made for another version of a film can be far off. */
        private val SUBTITLE_DELAY = (-30_000..-6_000 step 1_000) + (-5_000..5_000 step 250) + (6_000..30_000 step 1_000)
        private val AUDIO_SYNC = (400 downTo -400 step 20).toList()

        fun intent(from: Context, movie: Movie, start: Double): Intent = Intent(from, PlayerActivity::class.java)
            .putExtra("movie", movie.toJson().toString())
            .putExtra("start", start)
    }
}
