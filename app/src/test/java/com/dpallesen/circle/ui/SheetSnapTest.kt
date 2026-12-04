package com.dpallesen.circle.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SheetSnapTest {
    private val h = floatArrayOf(300f, 1200f, 2000f)
    private val fling = 1000f

    @Test fun slowReleaseSnapsToNearest() {
        assertEquals(1, SheetSnap.target(1100f, 0f, h, fling))
        assertEquals(2, SheetSnap.target(1700f, 200f, h, fling))
        assertEquals(0, SheetSnap.target(500f, -200f, h, fling))
    }

    @Test fun flingMovesOneStepInItsDirection() {
        assertEquals(2, SheetSnap.target(1250f, 3000f, h, fling))
        assertEquals(1, SheetSnap.target(400f, 3000f, h, fling))
        assertEquals(1, SheetSnap.target(1900f, -3000f, h, fling))
        assertEquals(0, SheetSnap.target(1150f, -3000f, h, fling))
    }

    @Test fun flingUpAtTopStaysAtTop() {
        assertEquals(2, SheetSnap.target(2000f, 5000f, h, fling))
    }

    @Test fun flingDownFromSmallestCloses() {
        assertEquals(-1, SheetSnap.target(300f, -3000f, h, fling))
        assertEquals(-1, SheetSnap.target(280f, -3000f, h, fling))
    }

    @Test fun draggedFarBelowSmallestCloses() {
        assertEquals(-1, SheetSnap.target(200f, 0f, h, fling))
        assertEquals(0, SheetSnap.target(260f, 0f, h, fling))
    }
}
