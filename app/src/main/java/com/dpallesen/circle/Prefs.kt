package com.dpallesen.circle

import android.content.Context
import com.dpallesen.circle.search.Engine
import com.dpallesen.circle.search.ImageEngine

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("circle", Context.MODE_PRIVATE)

    fun engine(c: Context): Engine = Engine.fromName(sp(c).getString("engine", null))
    fun setEngine(c: Context, e: Engine) = sp(c).edit().putString("engine", e.name).apply()

    fun imageEngine(c: Context): ImageEngine = ImageEngine.fromName(sp(c).getString("image_engine", null))
    fun setImageEngine(c: Context, e: ImageEngine) = sp(c).edit().putString("image_engine", e.name).apply()

}
