package com.dpallesen.circle.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextSelectionTest {
    private fun n(t: String, l: Int, top: Int, r: Int, b: Int) = TextNode(t, Box(l, top, r, b))

    @Test fun selectsNodesWhoseCentreIsInside() {
        val nodes = listOf(n("inside", 100, 100, 200, 140), n("outside", 400, 400, 500, 440))
        assertEquals(listOf("inside"), TextSelection.nodesIn(nodes, Box(80, 80, 260, 200)).map { it.text })
    }

    @Test fun selectsLargeParagraphWhenCirclingItsMiddle() {
        val para = n("long paragraph", 0, 0, 1000, 1000)
        assertEquals(1, TextSelection.nodesIn(listOf(para), Box(400, 400, 500, 450)).size)
    }

    @Test fun ignoresNodesBarelyTouched() {
        val nodes = listOf(n("edge", 0, 0, 200, 100))
        assertTrue(TextSelection.nodesIn(nodes, Box(190, 90, 600, 600)).isEmpty())
    }

    @Test fun ignoresBlankAndEmptyBoxes() {
        val nodes = listOf(n("  ", 0, 0, 100, 100), n("x", 10, 10, 10, 10))
        assertTrue(TextSelection.nodesIn(nodes, Box(0, 0, 500, 500)).isEmpty())
    }

    @Test fun joinsInReadingOrder() {
        val nodes = listOf(
            n("world", 220, 100, 320, 140),
            n("second", 100, 200, 200, 240),
            n("hello", 100, 104, 200, 144),
        )
        assertEquals("hello world\nsecond", TextSelection.join(nodes))
    }

    @Test fun dropsDuplicateNestedText() {
        val nodes = listOf(
            n("Buy now", 100, 100, 300, 160),
            n("Buy now", 110, 110, 290, 150),
            n("Buy", 110, 110, 160, 150),
        )
        assertEquals("Buy now", TextSelection.join(nodes))
    }

    @Test fun keepsSameTextInDifferentPlaces() {
        val nodes = listOf(n("Reply", 0, 0, 100, 40), n("Reply", 0, 500, 100, 540))
        assertEquals("Reply\nReply", TextSelection.join(nodes))
    }

    @Test fun emptyJoin() = assertEquals("", TextSelection.join(emptyList()))

    @Test fun tapPicksSmallestNode() {
        val nodes = listOf(n("card", 0, 0, 1000, 500), n("title", 50, 50, 300, 100))
        assertEquals("title", TextSelection.nodeAt(nodes, 60, 60)?.text)
        assertNull(TextSelection.nodeAt(nodes, 2000, 2000))
    }

    @Test fun wordsInUsesCentres() {
        val words = listOf(n("in", 100, 100, 140, 120), n("half", 180, 100, 260, 120), n("out", 400, 100, 440, 120))
        assertEquals(listOf("in"), TextSelection.wordsIn(words, Box(90, 90, 210, 130)).map { it.text })
    }

    @Test fun wordNearPicksClosestWithinSlop() {
        val words = listOf(n("left", 100, 100, 160, 120), n("right", 180, 100, 240, 120))
        assertEquals("right", TextSelection.wordNear(words, 175, 110)?.text)
        assertEquals("left", TextSelection.wordNear(words, 120, 140)?.text)
        assertNull(TextSelection.wordNear(words, 120, 300))
    }

    @Test fun strokeBounds() {
        assertEquals(Box(10, 20, 51, 81), Box.around(listOf(10f, 50f, 30f), listOf(20f, 40f, 80f)))
        assertNull(Box.around(emptyList(), emptyList()))
    }

    @Test fun clampAndPad() {
        assertEquals(Box(0, 0, 100, 60), Box(5, 5, 95, 55).padded(10).clampTo(100, 60))
    }

    @Test fun queryCollapsesWhitespaceAndLimitsLength() {
        assertEquals("a b c", TextSelection.toQuery("  a\n b\t\tc  "))
        assertEquals(10, TextSelection.toQuery("x".repeat(50), maxLen = 10).length)
    }

    @Test fun rightToLeftLinesJoinFromTheRight() {
        val words = listOf(
            TextNode("المدينة", Box(0, 0, 100, 30)),
            TextNode("في", Box(110, 0, 140, 30)),
            TextNode("مرحبا", Box(150, 0, 230, 30)),
        )
        org.junit.Assert.assertEquals("مرحبا في المدينة", TextSelection.join(words))
    }

    @Test fun strayLettersOnAPhotoLookLikeAPicture() {
        val area = Box(0, 0, 650, 1100)
        org.junit.Assert.assertTrue(TextSelection.looksLikePicture(emptyList(), area))
        // Eiffel Tower lattice read as "XX" (seen on the phone, 2026-12-05).
        org.junit.Assert.assertTrue(TextSelection.looksLikePicture(listOf(TextNode("XX", Box(290, 840, 340, 870))), area))
    }

    @Test fun tightCircleAroundShortWordIsText() {
        org.junit.Assert.assertFalse(TextSelection.looksLikePicture(listOf(TextNode("OK", Box(10, 10, 60, 40))), Box(0, 0, 80, 50)))
        val lines = List(4) { TextNode("Some words here", Box(0, it * 40, 600, it * 40 + 30)) }
        org.junit.Assert.assertFalse(TextSelection.looksLikePicture(lines, Box(0, 0, 650, 1100)))
    }

    @Test fun swapLinesReplacesReReadLinesAndKeepsTheSelection() {
        val line1 = Box(0, 0, 300, 30)
        val line2 = Box(0, 40, 300, 70)
        val a = TextNode("Mori", Box(0, 0, 90, 30), line1)
        val b = TextNode("kai", Box(100, 0, 160, 30), line1)
        val c = TextNode("other", Box(0, 40, 100, 70), line2)
        val a2 = TextNode("Māori", Box(0, 0, 95, 30), line1)
        val b2 = TextNode("kai", Box(102, 0, 160, 30), line1)
        val (words, selected) = TextSelection.swapLines(listOf(a, b, c), listOf(a, c), mapOf(line1 to listOf(a2, b2)))
        assertEquals(listOf(a2, b2, c), words)
        assertEquals(listOf(a2, c), selected)
    }
}
