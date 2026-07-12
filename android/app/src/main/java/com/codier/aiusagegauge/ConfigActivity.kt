package com.codier.aiusagegauge

import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlin.concurrent.thread

/**
 * Minimal setup screen: bridge URL + bearer token. Stored encrypted, then a
 * refresh is kicked off so the widget fills in.
 */
class ConfigActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

        fun label(text: String) = TextView(this).apply {
            setText(text)
            setPadding(0, pad / 2, 0, pad / 6)
        }

        val title = TextView(this).apply {
            text = "VibeGauge — setup"
            textSize = 20f
            setPadding(0, 0, 0, pad / 2)
        }

        val urlField = EditText(this).apply {
            hint = "https://xxxx.trycloudflare.com"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setText(Prefs.baseUrl(this@ConfigActivity) ?: "")
        }
        val tokenField = EditText(this).apply {
            hint = "bearer token"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setText(Prefs.token(this@ConfigActivity) ?: "")
        }

        val status = TextView(this).apply { setPadding(0, pad / 2, 0, 0) }

        val save = Button(this).apply {
            text = "Save & refresh"
            setOnClickListener {
                val url = urlField.text.toString().trim().trimEnd('/')
                val token = tokenField.text.toString().trim()
                if (url.isEmpty() || token.isEmpty()) {
                    status.text = "Both fields are required."
                    return@setOnClickListener
                }
                Prefs.saveConfig(this@ConfigActivity, url, token)
                RefreshWorker.enqueuePeriodic(this@ConfigActivity)
                RefreshWorker.refreshNow(this@ConfigActivity)
                Toast.makeText(this@ConfigActivity, "Saved — widget will update shortly", Toast.LENGTH_SHORT).show()
                status.text = "Saved. Add the widget to your home screen if you haven't."
            }
        }

        // ---- fetch log (definitive client-side diagnostics) ----
        val logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setText(Prefs.fetchLog(this@ConfigActivity))
        }
        val logScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (220 * resources.displayMetrics.density).toInt(),
            )
            addView(logView)
        }
        val testBtn = Button(this).apply {
            text = "Test fetch now + reload log"
            setOnClickListener {
                status.text = "Fetching…"
                thread {
                    val ok = UsageRepository.refresh(this@ConfigActivity, "test")
                    runOnUiThread {
                        logView.text = Prefs.fetchLog(this@ConfigActivity)
                        status.text = if (ok) "Fetch OK" else "Fetch failed — see log"
                    }
                }
            }
        }

        root.addView(title)
        root.addView(label("Bridge URL"))
        root.addView(urlField)
        root.addView(label("Bearer token"))
        root.addView(tokenField)
        root.addView(save)
        root.addView(status)
        root.addView(label("Fetch log (newest first)"))
        root.addView(testBtn)
        root.addView(logScroll)
        setContentView(root)
    }
}
