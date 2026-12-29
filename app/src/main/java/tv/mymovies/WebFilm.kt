package tv.mymovies

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.Color
import android.media.MediaCodecList
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil

/** Plays the film on the server's page. Third-party domains are allowed for now (guardrails removed temporarily). */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor", "RequiresFeature")
class WebFilm(context: Context, val url: String, start: Double, syncMs: Int, maxWidth: Int, subtitleSize: Float, subtitleBox: Boolean, private val onState: (JSONObject) -> Unit, private val onProblem: (Source.Problem) -> Unit) : FrameLayout(context) {
    private val web = WebView(context)
    private var page: JavaScriptReplyProxy? = null
    private var full: View? = null
    private var tapped = false
    private var logged = 0L
    private var last = JSONObject()
    private var styleSize = subtitleSize
    private var styleBox = subtitleBox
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
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                if (r.isForMainFrame) fail(Source.Problem("Can't reach your server", "Check the server address and that the TV is on the same network."))
            }
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                fail(Source.Problem("Playback stopped", "The TV ran out of memory for this page. Open the film again to continue."))
                return true
            }
        }
        // Fullscreen only hides the rest of the page. On most TVs WebView still draws video at the app's resolution, not on a 4K layer:
        // it limits them to one frame at a time (LimitAImageReaderMaxSizeToOne), which rules out the TV's video layer. Apps can't change
        // that, but WebView's own flag screen can: adb shell am start -a com.android.webview.SHOW_DEV_UI
        // It worked if this prints something during a film: adb shell "dumpsys SurfaceFlinger --list | grep webview_overlay"
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(v: View, done: CustomViewCallback) { full = v; addView(v, LayoutParams(-1, -1)); web.visibility = INVISIBLE }
            override fun onHideCustomView() { full?.let(::removeView); full = null; web.visibility = VISIBLE }
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            val origin = setOf("*")
            WebViewCompat.addWebMessageListener(web, "TvBridge", origin) { _, message, _, _, reply ->
                receive(JSONObject(message.data!!), reply)
            }
            // Start and subtitle style travel with the script, so the frame that owns the video gets them without a round trip.
            val config = JSONObject().put("sync", syncMs / 1000.0).put("maxWidth", maxWidth).put("start", start).put("hardware", hardware())
                .put("subtitleSize", subtitleSize.toDouble()).put("subtitleBox", subtitleBox)
            WebViewCompat.addDocumentStartJavaScript(web, context.assets.open("film.js").bufferedReader().use { it.readText().trim() } + "($config)", origin)
            Log.i(TAG, "${Build.MODEL} (${Build.DEVICE}) Android ${Build.VERSION.SDK_INT}, WebView ${WebViewCompat.getCurrentWebViewPackage(context)?.versionName}, $config")
            postDelayed(noVideo, 25_000)
            web.loadUrl(url)
        } else post { fail(Source.Problem("This TV's web player is too old", "Update Android System WebView in the Play Store.")) }
    }

    /** The frame that reports a video is the one that gets the remote's commands; "ready" from another frame must not steal it. */
    private fun receive(m: JSONObject, reply: JavaScriptReplyProxy) {
        if (m.has("ready")) return
        val hadPage = page != null
        page = reply
        if (!hadPage) postStyle()
        removeCallbacks(noVideo)
        if (!tapped) { tapped = true; tap() }
        onState(m)
        // adb logcat -s WebFilm
        val now = SystemClock.elapsedRealtime()
        if (now - logged > 10_000) {
            logged = now
            // Frames since the last line: 240 in 10 s is a 24 fps film, 600 a 60 fps one.
            fun since(k: String) = m.optInt(k) - last.optInt(k)
            val memory = ActivityManager.MemoryInfo().also(context.getSystemService(ActivityManager::class.java)::getMemoryInfo)
            val screen = display?.mode
            Log.i(TAG, "${m.optInt("w")}x${m.optInt("h")} fullscreen=${m.optBoolean("full")} ${m.optString("codec")} dropped=${since("dropped")}/${since("total")} picture-clock=${m.optInt("drift")}ms separateAudio=${m.optBoolean("separateAudio")} ahead=${(m.optDouble("buf") - m.optDouble("pos")).toInt()}s " +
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

    fun send(cmd: String, to: Number = 0) { page?.postMessage(JSONObject().put("cmd", cmd).put("to", to).toString()) }
    /** Subtitle size and box are CSS on the page's own cues, so they change without reloading the film. */
    fun sendStyle(size: Float, box: Boolean) { styleSize = size; styleBox = box; postStyle() }
    private fun postStyle() { page?.postMessage(JSONObject().put("cmd", "style").put("size", styleSize.toDouble()).put("box", styleBox).toString()) }
    /** Where the page actually ended up, so a quality or sync change reloads the player, not the page that redirected to it. */
    fun currentUrl() = web.url ?: url
    fun pause() { send("pause"); web.onPause() }
    fun resume() = web.onResume()
    fun release() { removeCallbacks(noVideo); removeAllViews(); web.destroy() }

    private companion object {
        const val TAG = "WebFilm"

        /** Fastest frame rate the TV's video chip decodes at 1080p and at 4K, 0 if it can't. */
        fun hardware() = JSONObject().apply {
            val chips = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter {
                !it.isEncoder && if (Build.VERSION.SDK_INT >= 29) it.isHardwareAccelerated else !it.name.startsWith("OMX.google.")
            }
            for ((codec, mime) in listOf("avc" to "video/avc", "hevc" to "video/hevc", "vp9" to "video/x-vnd.on2.vp9", "av1" to "video/av01")) {
                val video = chips.filter { mime in it.supportedTypes }.mapNotNull { it.getCapabilitiesForType(mime).videoCapabilities }
                put(codec, JSONArray(listOf(1920 to 1080, 3840 to 2160).map { (w, h) ->
                    video.filter { it.isSizeSupported(w, h) }.maxOfOrNull { ceil(it.getSupportedFrameRatesFor(w, h).upper).toInt() } ?: 0
                }))
            }
        }
    }
}
