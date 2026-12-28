package tv.mymovies

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.core.net.toUri
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/** Plays the film on the server's own page. Nothing from another domain is loaded or controlled. */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor", "RequiresFeature")
class WebFilm(context: Context, url: String, start: Double, private val onState: (JSONObject) -> Unit, private val onProblem: (Source.Problem) -> Unit) : FrameLayout(context) {
    private val web = WebView(context)
    private var page: JavaScriptReplyProxy? = null
    private var full: View? = null
    private var tapped = false
    private var logged = 0L
    private val noVideo = Runnable { onProblem(Source.Problem("No video found on your server's page", "The film has to play from your server's own domain.")) }

    init {
        addView(web)
        web.setBackgroundColor(Color.BLACK)
        web.isFocusable = false
        web.settings.run { javaScriptEnabled = true; domStorageEnabled = true; mediaPlaybackRequiresUserGesture = false }

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = !PlayerLogic.sameSite("${r.url}", url)
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                if (PlayerLogic.sameSite("${r.url}", url)) return null
                Log.w(TAG, "Blocked other domain: ${r.url.host}")
                return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), "".byteInputStream())
            }
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                if (r.isForMainFrame) fail(Source.Problem("Can't reach your server", "Check the server address and that the TV is on the same network."))
            }
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                fail(Source.Problem("Playback stopped", "The TV ran out of memory for this page. Open the film again to continue."))
                return true
            }
        }
        // Real fullscreen, not a stretched page, lets the TV show the video on its own 4K layer.
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(v: View, done: CustomViewCallback) { full = v; addView(v, LayoutParams(-1, -1)); web.visibility = INVISIBLE }
            override fun onHideCustomView() { full?.let(::removeView); full = null; web.visibility = VISIBLE }
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            val origin = setOf(url.toUri().run { "$scheme://$encodedAuthority" })
            WebViewCompat.addWebMessageListener(web, "TvBridge", origin) { _, message, _, mainFrame, reply ->
                if (mainFrame) receive(JSONObject(message.data!!), reply, start)
            }
            WebViewCompat.addDocumentStartJavaScript(web, context.assets.open("film.js").bufferedReader().use { it.readText() }, origin)
            postDelayed(noVideo, 25_000)
            web.loadUrl(url)
        } else post { fail(Source.Problem("This TV's web player is too old", "Update Android System WebView in the Play Store.")) }
    }

    private fun receive(m: JSONObject, reply: JavaScriptReplyProxy, start: Double) {
        page = reply
        if (m.has("ready")) return send("start", start)
        removeCallbacks(noVideo)
        if (!tapped) { tapped = true; tap() }
        onState(m)
        // adb logcat -s WebFilm
        val now = SystemClock.elapsedRealtime()
        if (now - logged > 10_000) {
            logged = now
            Log.i(TAG, "${m.optInt("w")}x${m.optInt("h")} fullscreen=${m.optBoolean("full")} dropped=${m.optInt("dropped")}/${m.optInt("total")} picture-sound=${m.optInt("drift")}ms ahead=${(m.optDouble("buf") - m.optDouble("pos")).toInt()}s")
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
    fun pause() { send("pause"); web.onPause() }
    fun resume() = web.onResume()
    fun release() { removeCallbacks(noVideo); removeAllViews(); web.destroy() }

    private companion object { const val TAG = "WebFilm" }
}
