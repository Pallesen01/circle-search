package com.dpallesen.circle.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslatePageTest {

    private val tweet = "道頓堀で外国人と日本人の喧嘩勃発w周りが見てる だけで誰も近づけない空気が怖すぎる https://t.co/ K91foxk85F"

    @Test fun japaneseWithLinkIsNotLinkOnly() {
        assertFalse(TranslatePage.isLink(tweet))
    }

    @Test fun shortLinkTextIsLinkOnly() {
        assertTrue(TranslatePage.isLink("Read more at www.stuff.co.nz/sport"))
        assertTrue(TranslatePage.isLink("詳しくは example.jp"))
    }

    @Test fun japaneseInEnglishArticle() {
        val texts = listOf("The club has confirmed that the person appearing in the footage", tweet, "In a separate statement")
        assertEquals("ja", TranslatePage.foreignLanguage(texts, "en")?.first)
    }

    @Test fun chineseKoreanCyrillic() {
        assertEquals("zh", TranslatePage.foreignLanguage(listOf("Hello", "我们今天去北京"), "en")?.first)
        assertEquals("ko", TranslatePage.foreignLanguage(listOf("Hello", "안녕하세요 여러분"), "en")?.first)
        assertEquals("ru", TranslatePage.foreignLanguage(listOf("Hello", "Привет всем"), "en")?.first)
    }

    @Test fun latinOnlyOrNoiseOrForeignTarget() {
        assertNull(TranslatePage.foreignLanguage(listOf("Bonjour tout le monde", "Hello"), "en"))
        assertNull(TranslatePage.foreignLanguage(listOf("Hello 日本"), "en"))
        assertNull(TranslatePage.foreignLanguage(listOf("Hello", tweet), "ja"))
    }

    @Test fun englishParagraphsAreSkippedOnMixedScreens() {
        val html = TranslatePage.html(
            listOf("The club has confirmed it", tweet).map {
                TranslatePage.Styled(com.dpallesen.circle.text.Block(it, com.dpallesen.circle.text.Box(0, 0, 10, 10), listOf(com.dpallesen.circle.text.Box(0, 0, 10, 10))), 0, 0)
            }, 1080, "tok", "en",
        )
        assertTrue(html.contains("<html lang=\"ja\">"))
        assertTrue(html.contains("translate=\"no\" data-i=\"0\""))
        assertFalse(html.contains("translate=\"no\" data-i=\"1\""))
    }
}
