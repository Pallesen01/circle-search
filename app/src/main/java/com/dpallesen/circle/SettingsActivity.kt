package com.dpallesen.circle

import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Toast
import com.dpallesen.circle.text.ScriptPack
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import android.provider.Settings
import android.util.TypedValue
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import com.dpallesen.circle.search.Engine
import com.dpallesen.circle.search.ImageEngine

class SettingsActivity : Activity() {

    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(48), dp(24), dp(24))
        }

        col.addView(text("Circle", 28f))
        col.addView(text("Long-press the home button (or swipe up from a bottom corner), then circle or tap text. " +
            "Text is read on your phone. Only your search goes online, to the search engine you pick. " +
            "Image search uploads the circled area to the image search engine you pick.", 15f, top = 8))

        status = text("", 15f, top = 24)
        col.addView(status)
        col.addView(Button(this).apply {
            text = "Choose default assistant app"
            setOnClickListener { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        col.addView(text("In the assistant settings, also turn on \"Use screenshot\" and \"Analyse text on screen\".", 13f, top = 4))

        col.addView(text("Search engine", 18f, top = 32))
        col.addView(text("Results show inside Circle. Brave may sometimes ask you to prove you're not a bot.", 13f, top = 4))
        val group = RadioGroup(this)
        Engine.entries.forEach { e ->
            group.addView(RadioButton(this).apply {
                id = e.ordinal + 1
                text = e.label
                textSize = 16f
                isChecked = Prefs.engine(this@SettingsActivity) == e
            })
        }
        group.setOnCheckedChangeListener { _, id -> Prefs.setEngine(this, Engine.entries[id - 1]) }
        col.addView(group)

        col.addView(text("Image search", 18f, top = 32))
        col.addView(text("Circling something without text, or tapping Image, uploads the circled area here.", 13f, top = 4))
        val imageGroup = RadioGroup(this)
        ImageEngine.entries.forEach { e ->
            imageGroup.addView(RadioButton(this).apply {
                id = e.ordinal + 1
                text = e.label
                textSize = 16f
                isChecked = Prefs.imageEngine(this@SettingsActivity) == e
            })
        }
        imageGroup.setOnCheckedChangeListener { _, id -> Prefs.setImageEngine(this, ImageEngine.entries[id - 1]) }
        col.addView(imageGroup)

        col.addView(text("Text languages", 18f, top = 32))
        col.addView(text("English is built in. Download other scripts so Circle can read (and translate) them. " +
            "Downloads come from Hugging Face and stay on your phone.", 13f, top = 4))
        ScriptPack.entries.forEach { col.addView(packRow(it)) }


        setContentView(ScrollView(this).apply { addView(col) })
    }

    private val downloads = Executors.newSingleThreadExecutor()
    private val running = mutableMapOf<ScriptPack, AtomicBoolean>() // pack -> cancel flag

    override fun onDestroy() {
        running.values.forEach { it.set(true) }
        downloads.shutdown()
        super.onDestroy()
    }

    /** One script: name, languages, size and a Download / Cancel / Delete button. */
    private fun packRow(p: ScriptPack): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, 0)
        }
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        info.addView(text(p.label, 16f))
        val detail = text("", 13f)
        info.addView(detail)
        row.addView(info, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val button = Button(this)
        row.addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))

        fun mb(b: Long) = "%.0f MB".format(b / 1_000_000.0)
        fun refresh() {
            val cancel = running[p]
            when {
                cancel != null -> button.text = "Cancel"
                p.isInstalled(this) -> { button.text = "Delete"; detail.text = "${p.languages} · installed" }
                else -> { button.text = "Download"; detail.text = "${p.languages} · ${mb(p.bytes)}" }
            }
        }
        button.setOnClickListener {
            val cancel = running[p]
            when {
                cancel != null -> cancel.set(true)
                p.isInstalled(this) -> { p.delete(this); refresh() }
                else -> {
                    val flag = AtomicBoolean(false)
                    running[p] = flag
                    refresh()
                    downloads.execute {
                        val result = runCatching {
                            p.download(this, { done, total ->
                                runOnUiThread { detail.text = "Downloading… ${done * 100 / total.coerceAtLeast(1)}% of ${mb(total)}" }
                            }, { flag.get() })
                        }
                        runOnUiThread {
                            running.remove(p)
                            refresh()
                            result.exceptionOrNull()?.let { e ->
                                if (!flag.get()) Toast.makeText(this, "${p.label}: ${e.message ?: "download failed"}", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
        }
        refresh()
        return row
    }

    override fun onResume() {
        super.onResume()
        val held = getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)
        status.text = if (held) "✓ Circle is your assistant app." else "Circle is not your assistant app yet."
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        status.setTextColor(
            if (held) (if (night) 0xFF81C995 else 0xFF1E8E3E).toInt()
            else (if (night) 0xFFF28B82 else 0xFFD93025).toInt()
        )
    }

    private fun text(s: String, size: Float, top: Int = 0) = TextView(this).apply {
        text = s
        textSize = size
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
