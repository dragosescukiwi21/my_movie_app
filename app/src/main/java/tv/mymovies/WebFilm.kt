package tv.mymovies

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewOutcomeReceiver
import androidx.webkit.WebViewStartUpConfig
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Plays the film on the server's page. Third-party domains are allowed for now (guardrails removed temporarily). */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor", "RequiresFeature")
class WebFilm(context: Context, val url: String, start: Double, syncMs: Int, maxWidth: Int, quality: Int, subtitleSize: Float, subtitleBox: Boolean, private val onState: (JSONObject) -> Unit, private val onProblem: (Source.Problem) -> Unit,
              private val onProgress: (Double, Double, Long) -> Unit = { _, _, _ -> }, private val onSettings: (JSONObject) -> Unit = {}, private val movieId: Int = 0, subtitleDelayMs: Int = 0) : FrameLayout(context) {
    private val web = WebView(context)
    private var page: JavaScriptReplyProxy? = null
    private var full: View? = null
    private var tapped = false
    private var logged = 0L
    private var loggedProgress = false
    private var loggedChoices = ""
    private var settings = JSONObject()
    private var last = JSONObject()
    private var styleSize = subtitleSize
    private var styleBox = subtitleBox
    private var rate = 0f
    private val blocked = AtomicInteger()
    /** The page's latest track, quality and source lists. It sends them only when they change. */
    private var lists = JSONObject()
    private val noVideo = Runnable { onProblem(Source.Problem("No video found on the page", "The page didn't report a video it can play.")) }

    init {
        addView(web)
        web.setBackgroundColor(Color.BLACK)
        web.isFocusable = false
        web.settings.run {
            javaScriptEnabled = true; domStorageEnabled = true; mediaPlaybackRequiresUserGesture = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                // An empty answer instead of an error, so the page carries on as usual.
                if (PlayerLogic.isTracker(r.url.host)) { blocked.incrementAndGet(); return WebResourceResponse("text/javascript", "utf-8", ByteArrayInputStream(ByteArray(0))) }
                val u = r.url.toString()
                if (u.contains(".m3u8") || u.contains(".mpd") || u.contains(".mp4") || u.contains("manifest")) Log.i(TAG, "Media: $u")
                return null
            }
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                if (r.isForMainFrame) fail(Source.Problem("Can't reach your server", "Check the server address and that the TV is on the same network."))
            }
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                fail(Source.Problem("Playback stopped", "The TV ran out of memory for this page. Your place is saved."))
                return true
            }
        }
        // Fullscreen only hides the rest of the page. On most TVs WebView still draws video at the app's resolution, not on a 4K layer.
        // A Bravia VH21 still plays 4K H.264 at 24 fps without drops this way, with WebView's flags left on their defaults.
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(v: View, done: CustomViewCallback) {
                full = v; addView(v, LayoutParams(-1, -1)); web.visibility = INVISIBLE
                hookSurfaces(v)
            }
            override fun onHideCustomView() { full?.let(::removeView); full = null; web.visibility = VISIBLE }
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            val origin = setOf("*")
            WebViewCompat.addWebMessageListener(web, "TvBridge", origin) { _, message, _, _, reply ->
                receive(JSONObject(message.data!!), reply)
            }
            // Start and subtitle style travel with the script, so the frame that owns the video gets them without a round trip.
            val config = JSONObject().put("sync", syncMs / 1000.0).put("maxWidth", maxWidth).put("quality", quality).put("start", start)
                .put("subtitleSize", subtitleSize.toDouble()).put("subtitleBox", subtitleBox).put("subtitleDelay", subtitleDelayMs / 1000.0).put("id", movieId)
            WebViewCompat.addDocumentStartJavaScript(web, context.assets.open("film.js").bufferedReader().use { it.readText().trim() } + "($config)", origin)
            Log.i(TAG, "Page: $url")
            Log.i(TAG, "${Build.MODEL} (${Build.DEVICE}) Android ${Build.VERSION.SDK_INT}, WebView ${WebViewCompat.getCurrentWebViewPackage(context)?.versionName}, $config")
            // Long enough for the page to try several sources; it reports a real dead end itself.
            postDelayed(noVideo, 45_000)
            web.loadUrl(url)
        } else post { fail(Source.Problem("This TV's web player is too old", "Update Android System WebView in the Play Store.")) }
    }

    /** The frame that reports a video is the one that gets the remote's commands; "ready" from another frame must not steal it. */
    private fun receive(m: JSONObject, reply: JavaScriptReplyProxy) {
        when (m.optString("kind")) {
            "progress" -> {
                val watched = m.optDouble("watched", 0.0)
                val duration = m.optDouble("duration", 0.0)
                val updatedAt = m.optLong("updatedAt", 0L)
                if (watched.isFinite() && duration.isFinite() && duration > 0.0 && watched >= 0.0) {
                    if (!loggedProgress && watched > 0.0) {
                        loggedProgress = true
                        Log.i(TAG, "Vidora progress: ${"%.1f".format(java.util.Locale.US, watched)}/${"%.1f".format(java.util.Locale.US, duration)}s updated=$updatedAt")
                    }
                    onProgress(watched, duration, updatedAt)
                }
                return
            }
            "settings" -> {
                val source = m.optString("source")
                val changed = source != settings.optString("source")
                settings = m
                if (changed) Log.i(TAG, "Vidora source: ${source.ifEmpty { "auto" }} of ${m.optJSONArray("sourceOrder")?.length() ?: 0}")
                onSettings(m)
                return
            }
            "event" -> {
                Log.i(TAG, "Vidora event: ${m.optString("event")} at ${"%.1f".format(java.util.Locale.US, m.optDouble("pos"))}s")
                return
            }
            "failed" -> {
                Log.w(TAG, "Vidora page failed: ${m.optString("reason")}")
                fail(Source.Problem("The page couldn't play this film", "None of the page's sources would play."))
                return
            }
        }
        if (m.has("ready")) return
        if (m.has("debug")) { Log.i(TAG, "JS: ${m.optString("debug")}"); return }
        if (m.has("subs")) lists = JSONObject().also { for (k in LISTS) it.putOpt(k, m.opt(k)) }
        else for (k in LISTS) m.putOpt(k, lists.opt(k))
        m.put("blocked", blocked.get())
        val hadPage = page != null
        page = reply
        if (!hadPage) postStyle()
        removeCallbacks(noVideo)
        if (!tapped) { tapped = true; tap() }
        val srcs = m.optJSONArray("srcs")
        if (srcs != null) {
            val src = m.optInt("src", -1)
            val line = srcs.let { a -> (0 until a.length()).joinToString(" | ") { i -> (if (i == src) "*" else "") + a.optString(i) } }
            if (line.isNotEmpty() && line != loggedChoices) {
                loggedChoices = line
                Log.i(TAG, "Vidora choices: $line")
            }
        }
        onState(m)
        // adb logcat -s WebFilm
        val now = SystemClock.elapsedRealtime()
        if (now - logged > 10_000) {
            logged = now
            // Frames since the last line: 240 in 10 s is a 24 fps film, 600 a 60 fps one.
            fun since(k: String) = m.optInt(k) - last.optInt(k)
            val fps = m.optDouble("fps", 0.0)
            val memory = ActivityManager.MemoryInfo().also(context.getSystemService(ActivityManager::class.java)::getMemoryInfo)
            val screen = display?.mode
            val showing = m.optJSONArray("subs")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optBoolean("on") }.joinToString { it.optString("label") } }.orEmpty()
            val sourceLabel = m.optJSONArray("srcs")?.optString(m.optInt("src", -1)).orEmpty().ifEmpty { settings.optString("source") }.ifEmpty { "auto" }
            Log.i(TAG, "${m.optInt("w")}x${m.optInt("h")} fullscreen=${m.optBoolean("full")} ${m.optString("codec")} fps=${"%.1f".format(java.util.Locale.US, fps)} dropped=${since("dropped")}/${since("total")} picture-clock=${m.optInt("drift")}ms audio=${m.optString("audio").ifEmpty { "file" }} source=$sourceLabel showing=$showing ahead=${(m.optDouble("buf") - m.optDouble("pos")).toInt()}s " +
                "free=${memory.availMem shr 20}/${memory.totalMem shr 20}MB${if (memory.lowMemory) " LOW" else ""} page=${web.width}x${web.height} screen=${screen?.physicalWidth}x${screen?.physicalHeight}@${screen?.refreshRate}")
            last = m
        }
    }

    private fun tap() {
        val t = SystemClock.uptimeMillis()
        for ((action, at) in listOf(MotionEvent.ACTION_DOWN to t, MotionEvent.ACTION_UP to t + 50)) {
            val e = MotionEvent.obtain(t, at, action, web.width / 2f, web.height / 2f, 0)
            web.dispatchTouchEvent(e)
            e.recycle()
        }
    }

    private fun fail(p: Source.Problem) { removeCallbacks(noVideo); onProblem(p) }

    /** Same frame-rate hint as the TV's own player, applied to the fullscreen video surface the page creates. */
    fun setFrameRate(fps: Float) { rate = fps; applyRate(full) }

    private fun hookSurfaces(v: View) {
        if (v is SurfaceView) v.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) = applyRate(full)
            override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) = applyRate(full)
            override fun surfaceDestroyed(h: SurfaceHolder) {}
        })
        if (v is ViewGroup) for (i in 0 until v.childCount) hookSurfaces(v.getChildAt(i))
    }

    private fun applyRate(v: View?) {
        if (Build.VERSION.SDK_INT < 30 || rate <= 0f || v == null) return
        if (v is SurfaceView) {
            val s = v.holder.surface
            if (s.isValid) try { s.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE) } catch (e: Exception) { Log.w(TAG, "setFrameRate($rate): ${e.message}") }
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) applyRate(v.getChildAt(i))
    }

    fun send(cmd: String, to: Number = 0) { page?.postMessage(JSONObject().put("cmd", cmd).put("to", to).toString()) }
    /** Subtitle size and box are CSS on the page's own cues, so they change without reloading the film. */
    fun sendStyle(size: Float, box: Boolean) { styleSize = size; styleBox = box; postStyle() }
    private fun postStyle() { page?.postMessage(JSONObject().put("cmd", "style").put("size", styleSize.toDouble()).put("box", styleBox).toString()) }
    /** Where the page actually ended up, so a quality change reloads the player, not the page that redirected to it. */
    fun currentUrl() = web.url?.takeIf { it.startsWith("http") } ?: url
    fun pause() { send("pause"); web.onPause() }
    fun resume() = web.onResume()
    fun release() { removeCallbacks(noVideo); removeAllViews(); web.destroy() }

    companion object {
        private const val TAG = "WebFilm"
        private val LISTS = listOf("subs", "levels", "srcs", "srcBad", "src")

        /** Loads the web player's code in the background, so the first film opens sooner. Does nothing on screen. */
        fun warmUp(context: Context) {
            val config = WebViewStartUpConfig.Builder(Executors.newSingleThreadExecutor()).setShouldRunUiThreadStartUpTasks(false).build()
            runCatching { WebViewCompat.startUpWebView(context.applicationContext, config, WebViewOutcomeReceiver { Log.i(TAG, "Web player warmed up") }) }
        }
    }
}
