package com.dpallesen.circle.translate

import android.graphics.Bitmap
import android.graphics.Color
import com.dpallesen.circle.text.Box
import kotlin.math.abs

/** Picks background and text colours for a paragraph from the screenshot. */
object Colors {

    /** [box] is in bitmap pixels. Returns (background, foreground). */
    fun sample(b: Bitmap, box: Box): Pair<Int, Int> {
        val r = box.clampTo(b.width, b.height)
        if (r.width < 2 || r.height < 2) return Color.WHITE to Color.BLACK
        // Background: the most common colour on the box's edge.
        val counts = HashMap<Int, Int>()
        fun q(c: Int) = (c shr 4 and 0x0F0F0F) // 4 bits per channel
        val step = maxOf(1, (r.width + r.height) / 200)
        for (x in r.left until r.right step step) {
            for (y in intArrayOf(r.top, r.bottom - 1)) counts.merge(q(b.getPixel(x, y)), 1, Int::plus)
        }
        for (y in r.top until r.bottom step step) {
            for (x in intArrayOf(r.left, r.right - 1)) counts.merge(q(b.getPixel(x, y)), 1, Int::plus)
        }
        val bgQ = counts.maxByOrNull { it.value }?.key ?: 0xFFFFFF
        var bgR = 0L; var bgG = 0L; var bgB = 0L; var bgN = 0L
        var fgR = 0L; var fgG = 0L; var fgB = 0L; var fgN = 0L
        val bgL = lum(expand(bgQ))
        val inner = maxOf(1, (r.width * r.height) / 6000)
        var i = 0
        for (y in r.top until r.bottom) for (x in r.left until r.right) {
            if (i++ % inner != 0) continue
            val c = b.getPixel(x, y)
            if (q(c) == bgQ) { bgR += Color.red(c); bgG += Color.green(c); bgB += Color.blue(c); bgN++ }
            else if (abs(lum(c) - bgL) > 70) { fgR += Color.red(c); fgG += Color.green(c); fgB += Color.blue(c); fgN++ }
        }
        val bg = if (bgN > 0) Color.rgb((bgR / bgN).toInt(), (bgG / bgN).toInt(), (bgB / bgN).toInt()) else expand(bgQ)
        val fg = if (fgN > 0) Color.rgb((fgR / fgN).toInt(), (fgG / fgN).toInt(), (fgB / fgN).toInt())
        else if (lum(bg) > 128) Color.BLACK else Color.WHITE
        // Anti-aliased edges pull the average towards the background; make sure it still reads.
        val readable = if (abs(lum(fg) - lum(bg)) < 90) (if (lum(bg) > 128) Color.BLACK else Color.WHITE) else fg
        return bg to readable
    }

    private fun expand(q: Int) = Color.rgb((q shr 16 and 0xF) * 17, (q shr 8 and 0xF) * 17, (q and 0xF) * 17)
    private fun lum(c: Int) = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
}
