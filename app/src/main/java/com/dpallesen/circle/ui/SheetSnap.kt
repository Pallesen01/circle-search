package com.dpallesen.circle.ui

import kotlin.math.abs

/** Where the results sheet settles after a drag. Pure Kotlin, unit tested. */
object SheetSnap {

    /**
     * Returns the index in [heights] (visible sheet heights, ascending) to settle at, or -1 to
     * close the overlay. [velocity] is in pixels per second, positive when the sheet grows;
     * anything faster than [fling] moves to the next height in that direction.
     */
    fun target(current: Float, velocity: Float, heights: FloatArray, fling: Float): Int {
        if (velocity > fling) {
            val i = heights.indexOfFirst { it > current + 1f }
            return if (i < 0) heights.lastIndex else i
        }
        if (velocity < -fling) return heights.indexOfLast { it < current - 1f }
        if (current < heights[0] * 0.75f) return -1 // dragged well below the smallest size
        return heights.indices.minBy { abs(heights[it] - current) }
    }
}
