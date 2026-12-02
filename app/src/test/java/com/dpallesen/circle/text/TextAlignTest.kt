package com.dpallesen.circle.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextAlignTest {
    /** OCR words laid out left to right on one line starting at x=100. */
    private fun line(vararg words: String, y: Int = 100): List<TextNode> {
        var x = 100
        return words.map { w -> TextNode(w, Box(x, y, x + 60, y + 30)).also { x += 70 } }
    }

    private val node = TextNode("The quick brown fox jumps over the lazy dog.", Box(0, 0, 1080, 200))

    @Test fun fixesOcrSpellingFromAppText() {
        val ocr = line("Tbe", "quick", "brwn", "fox")
        assertEquals("The quick brown fox", TextAlign.refine(ocr, ocr, listOf(node)))
    }

    @Test fun selectionInTheMiddleOfAParagraph() {
        val ocr = line("brown", "f0x", "jumps", "ovr")
        val chosen = ocr.subList(1, 3)
        assertEquals("fox jumps", TextAlign.refine(chosen, ocr, listOf(node)))
    }

    @Test fun keepsPunctuationFromAppText() {
        val ocr = line("lazy", "dog")
        assertEquals("lazy dog.", TextAlign.refine(ocr, ocr, listOf(node)))
    }

    @Test fun fallsBackToOcrWithoutAppText() {
        val ocr = line("Tbe", "quick")
        assertEquals("Tbe quick", TextAlign.refine(ocr, ocr, emptyList()))
    }

    @Test fun fallsBackToOcrWhenWordsDoNotMatch() {
        val ocr = line("totally", "different", "words")
        assertEquals("totally different words", TextAlign.refine(ocr, ocr, listOf(node)))
    }

    @Test fun wordsOutsideTheViewKeepOcrText() {
        val inside = line("quick", "brown")
        val outside = line("Hello", y = 600)
        val all = inside + outside
        assertEquals("quick brown\nHello", TextAlign.refine(all, all, listOf(node)))
    }

    @Test fun ocrSplitWordStillMaps() {
        val n = TextNode("Text isn't highlighted and the OCR", Box(0, 0, 1080, 200))
        val ocr = line("Text", "isnt", "high", "lighted", "and")
        assertEquals("Text isn't highlighted and", TextAlign.refine(ocr, ocr, listOf(n)))
    }

    @Test fun similarity() {
        assertEquals(1.0, TextAlign.similarity("Dog.", "dog"), 1e-9)
        assertTrue(TextAlign.similarity("brwn", "brown") > 0.7)
        assertTrue(TextAlign.similarity("cat", "dog") < 0.5)
    }
}
