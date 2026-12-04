package com.dpallesen.circle.text

import org.junit.Assert.assertEquals
import org.junit.Test

class BlocksTest {
    private fun w(t: String, l: Int, top: Int, r: Int, h: Int = 30) = TextNode(t, Box(l, top, r, top + h))

    @Test fun paragraphLinesJoin() {
        val words = listOf(
            w("Bonjour", 10, 100, 120), w("tout", 130, 100, 190), w("le", 200, 100, 230),
            w("monde,", 10, 140, 110), w("ça", 120, 140, 150), w("va?", 160, 140, 210),
        )
        val b = Blocks.group(words)
        assertEquals(1, b.size)
        assertEquals("Bonjour tout le monde, ça va?", b[0].text)
        assertEquals(Box(10, 100, 230, 170), b[0].box)
    }

    @Test fun farApartLinesAndColumnsSplit() {
        val words = listOf(
            w("Title", 10, 100, 100, h = 50),
            w("Body", 10, 170, 80), w("text", 90, 170, 150),
            w("Price", 600, 170, 680), // another column on the same row
            w("Footer", 10, 600, 120),
        )
        val texts = Blocks.group(words).map { it.text }
        assertEquals(listOf("Title", "Body text", "Price", "Footer"), texts)
    }

    @Test fun hyphenatedWordsMend() {
        assertEquals("an example here", Blocks.joinLines(listOf("an exam-", "ple here")))
        assertEquals("well- Known", Blocks.joinLines(listOf("well-", "Known")))
    }
}
