package com.dpallesen.circle.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrPostTest {

    private fun map(w: Int, h: Int, vararg rects: IntArray, value: Float = 0.9f): FloatArray {
        val m = FloatArray(w * h)
        for (r in rects) for (y in r[1] until r[3]) for (x in r[0] until r[2]) m[y * w + x] = value
        return m
    }

    @Test fun findsSeparateRegions() {
        val m = map(100, 40, intArrayOf(5, 5, 45, 15), intArrayOf(60, 20, 95, 30))
        val boxes = OcrPost.boxes(m, 100, 40).sortedBy { it.left }
        assertEquals(2, boxes.size)
        // Expanded beyond the raw region but clamped to the map.
        assertTrue(boxes[0].left < 5f && boxes[0].right > 45f)
        assertTrue(boxes[1].right <= 100f && boxes[1].bottom <= 40f)
    }

    @Test fun dropsWeakAndTinyRegions() {
        val weak = map(50, 20, intArrayOf(5, 5, 40, 15), value = 0.45f) // above thresh, below box thresh
        assertTrue(OcrPost.boxes(weak, 50, 20).isEmpty())
        val tiny = map(50, 20, intArrayOf(5, 5, 7, 7))
        assertTrue(OcrPost.boxes(tiny, 50, 20).isEmpty())
    }

    private val labels = listOf("<blank>", "a", "b", "c", " ")

    /** One-hot logits for a sequence of class indices. */
    private fun logits(vararg seq: Int): FloatArray {
        val out = FloatArray(seq.size * labels.size)
        seq.forEachIndexed { f, c -> out[f * labels.size + c] = 1f }
        return out
    }

    @Test fun ctcCollapsesRepeatsAndBlanks() {
        val words = OcrPost.decode(logits(1, 1, 0, 1, 2, 2, 0), 7, labels.size, labels)
        assertEquals(listOf("aab"), words.map { it.text })
    }

    @Test fun ctcSplitsWordsAndKeepsFrames() {
        // "ab c": frames 0-1 word one, frame 2 space, frame 4 word two
        val words = OcrPost.decode(logits(1, 2, 4, 0, 3, 0), 6, labels.size, labels)
        assertEquals(listOf("ab", "c"), words.map { it.text })
        assertEquals(0, words[0].firstFrame); assertEquals(1, words[0].lastFrame)
        assertEquals(4, words[1].firstFrame); assertEquals(4, words[1].lastFrame)
    }

    @Test fun ctcEmpty() {
        assertTrue(OcrPost.decode(logits(0, 0, 4, 0), 4, labels.size, labels).isEmpty())
    }

    @Test fun shortImageIsOneTile() {
        assertEquals(listOf(OcrPost.Tile(0, 1200, 0, 1200)), OcrPost.tiles(1080, 1200))
    }

    @Test fun tilesCoverScreenAndOwnEachRowOnce() {
        val tiles = OcrPost.tiles(1080, 2340)
        assertTrue(tiles.size > 1)
        assertEquals(0, tiles.first().top)
        assertEquals(2340, tiles.last().bottom)
        assertEquals(0, tiles.first().ownTop)
        assertEquals(2340, tiles.last().ownBottom)
        for ((a, b) in tiles.zipWithNext()) {
            assertEquals(a.ownBottom, b.ownTop)        // ownership bands meet exactly
            assertTrue(a.bottom - b.top >= 160)       // strips overlap by at least a text line
            // A line up to 80 px tall centred on the boundary is whole in both strips.
            assertTrue(a.ownBottom + 40 <= a.bottom && b.ownTop - 40 >= b.top)
        }
        for (t in tiles) assertTrue(t.bottom - t.top <= 1080)
    }

    @Test fun suspiciousWhenLettersGoMissing() {
        val good = listOf(OcrPost.Word("Hello", 0, 4, 0.99f), OcrPost.Word("world", 6, 10, 0.98f))
        assertEquals(false, OcrPost.suspicious(good, 300, 30))
        // A Cyrillic line read by the Latin model: confident but almost empty.
        assertEquals(true, OcrPost.suspicious(listOf(OcrPost.Word("a.", 0, 1, 0.95f)), 600, 30))
        assertEquals(true, OcrPost.suspicious(listOf(OcrPost.Word("Hcllo", 0, 4, 0.7f)), 150, 30))
    }

    @Test fun nativeShareCountsLettersOnly() {
        val cyr = setOf(Character.UnicodeScript.CYRILLIC)
        assertEquals(1f, OcrPost.nativeShare("Привет, мир!", cyr), 0.001f)
        assertEquals(0f, OcrPost.nativeShare("pwbet, Kak reia?", cyr), 0.001f)
        val cjk = setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA)
        assertTrue(OcrPost.nativeShare("東京へようこそ Tokyo", cjk) > 0.5f)
    }
}
