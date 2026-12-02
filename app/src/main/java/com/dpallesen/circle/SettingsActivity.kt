package com.dpallesen.circle

import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.dpallesen.circle.search.Engine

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
            "Text is read on your phone and searched in your browser. Nothing is uploaded by this app.", 15f, top = 8))

        status = text("", 15f, top = 24)
        col.addView(status)
        col.addView(Button(this).apply {
            text = "Choose default assistant app"
            setOnClickListener { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        col.addView(text("In the assistant settings, also turn on \"Use screenshot\" and \"Analyse text on screen\".", 13f, top = 4))

        col.addView(text("Search engine", 18f, top = 32))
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

        col.addView(Switch(this).apply {
            text = "Search straight away (skip the text sheet)"
            textSize = 16f
            isChecked = Prefs.autoSearch(this@SettingsActivity)
            setOnCheckedChangeListener { _, on -> Prefs.setAutoSearch(this@SettingsActivity, on) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(24) })

        setContentView(ScrollView(this).apply { addView(col) })
    }

    override fun onResume() {
        super.onResume()
        val held = getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)
        status.text = if (held) "✓ Circle is your assistant app." else "Circle is not your assistant app yet."
        status.setTextColor(if (held) 0xFF81C995.toInt() else 0xFFF28B82.toInt())
    }

    private fun text(s: String, size: Float, top: Int = 0) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(Color.WHITE)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
