package com.dpallesen.circle

import android.content.Context
import com.dpallesen.circle.search.Engine

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("circle", Context.MODE_PRIVATE)

    fun engine(c: Context): Engine = Engine.fromName(sp(c).getString("engine", null))
    fun setEngine(c: Context, e: Engine) = sp(c).edit().putString("engine", e.name).apply()

}
