package com.dpallesen.circle.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ImageSearchTest {
    // Trimmed from real replies (2026-12-05).
    private val yandex = """{"cnt":"pageview_candidate","blocks":[{"name":{"block":"b-page_type_search-by-image__link","mods":{}},""" +
        """"params":{"originalImageUrl":"https:\/\/avatars.mds.yandex.net\/get-images-cbir\/9404254\/t160Iv51R_vNJ4gIkxdWuA9767\/orig",""" +
        """"cbirId":"9404254/t160Iv51R_vNJ4gIkxdWuA9767","bundles":[]},"html":""}]}"""
    private val tinEye = """{"page": 1, "sort_selector": null, "image_server": "https://img.tineye.com/", "query_hash": "9169aa945946a2ef7c62b1815fd5dd031f55dbf0", "num_matches": 5021}"""

    @Test fun yandexUrlFromReply() {
        assertEquals(
            "https://yandex.com/images/search?rpt=imageview&cbir_id=9404254%2Ft160Iv51R_vNJ4gIkxdWuA9767" +
                "&url=https%3A%2F%2Favatars.mds.yandex.net%2Fget-images-cbir%2F9404254%2Ft160Iv51R_vNJ4gIkxdWuA9767%2Forig",
            ImageEngine.yandexResultUrl(yandex),
        )
    }

    @Test fun tinEyeUrlFromReply() {
        assertEquals("https://tineye.com/search/9169aa945946a2ef7c62b1815fd5dd031f55dbf0", ImageEngine.tinEyeResultUrl(tinEye))
    }

    @Test fun missingIdsGiveNull() {
        assertNull(ImageEngine.yandexResultUrl("""{"blocks":[]}"""))
        assertNull(ImageEngine.tinEyeResultUrl("""{"error": "no image"}"""))
        assertNull(ImageEngine.tinEyeResultUrl("""{"query_hash": "../../evil"}"""))
    }

    @Test fun jsonStringHandlesEscapes() {
        assertEquals("a\\\"b", ImageEngine.jsonString("""{"k": "a\"b"}""", "k"))
        assertEquals("x/y", ImageEngine.jsonString("""{"k":"x\/y"}""", "k"))
    }

    @Test fun fromNameDefaultsToBing() {
        assertEquals(ImageEngine.BING, ImageEngine.fromName(null))
        assertEquals(ImageEngine.BING, ImageEngine.fromName("bogus"))
        assertEquals(ImageEngine.TINEYE, ImageEngine.fromName("TINEYE"))
    }
}
