package tv.mymovies

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** Server address and TMDB key. */
class SetupActivity : Activity() {
    private val dp get() = resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val store = Store(this)

        val server = field("https://myurl/movies/{tmdbId}", store.server, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        // The saved key is never shown again, only whether there is one.
        val key = field(if (store.tmdbKey.isEmpty()) "API key or read access token" else "Saved. Type here to replace it", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        val save = Button(this).apply {
            text = "Save"
            isAllCaps = false
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            stateListAnimator = null
            pill(this, false)
            setOnFocusChangeListener { v, on -> pill(v as Button, on) }
        }
        save.setOnClickListener {
            val s = server.text.toString().trim()
            val k = key.text.toString().trim()
            if (s.isEmpty()) { server.error = "Enter your server address"; server.requestFocus(); return@setOnClickListener }
            if (k.isEmpty() && store.tmdbKey.isEmpty()) { key.error = "Enter your TMDB key"; key.requestFocus(); return@setOnClickListener }
            store.server = s
            if (k.isNotEmpty()) store.tmdbKey = k
            finish()
        }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(48), px(27), px(48), px(27))
            addView(label("Settings", 36f, Color.WHITE, true))
            addView(label("Server address", 16f, GREY), below(20))
            addView(server, LinearLayout.LayoutParams(px(520), -2))
            addView(label("TMDB key", 16f, GREY), below(12))
            addView(key, LinearLayout.LayoutParams(px(520), -2))
            addView(save, LinearLayout.LayoutParams(px(160), px(48)).apply { topMargin = px(20) })
            addView(label("This product uses the TMDB API but is not endorsed or certified by TMDB.", 14f, GREY), below(20))
        })
        (if (server.text.isEmpty()) server else if (store.tmdbKey.isEmpty()) key else save).requestFocus()
    }

    private fun field(hintText: String, value: String, type: Int) = EditText(this).apply {
        hint = hintText
        setText(value)
        inputType = type
        textSize = 20f
        isSingleLine = true
    }

    private fun label(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun below(top: Int) = LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(top) }

    private fun pill(b: View, on: Boolean) {
        (b as Button).setTextColor(if (on) DARK else Color.WHITE)
        b.background = GradientDrawable().apply { cornerRadius = 100 * dp; setColor(if (on) Color.WHITE else Color.parseColor("#2C2C2E")) }
        b.animate().scaleX(if (on) 1.07f else 1f).scaleY(if (on) 1.07f else 1f).setDuration(150)
    }

    private companion object {
        val GREY = Color.parseColor("#A1A1A6")
        val DARK = Color.parseColor("#1A1A1A")
    }
}
