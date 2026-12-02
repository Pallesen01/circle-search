package com.dpallesen.circle

import android.content.Context
import com.dpallesen.circle.search.Engine

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("circle", Context.MODE_PRIVATE)

    fun engine(c: Context): Engine = Engine.fromName(sp(c).getString("engine", null))
    fun setEngine(c: Context, e: Engine) = sp(c).edit().putString("engine", e.name).apply()

    /** Search straight away when circling finds text, instead of showing it first. */
    fun autoSearch(c: Context): Boolean = sp(c).getBoolean("auto_search", false)
    fun setAutoSearch(c: Context, on: Boolean) = sp(c).edit().putBoolean("auto_search", on).apply()
}
