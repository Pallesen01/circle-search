package com.dpallesen.circle.search

import org.junit.Assert.assertEquals
import org.junit.Test

class EnginesTest {
    @Test fun duckDuckGoEncodesQuery() {
        assertEquals("https://duckduckgo.com/?q=fish+%26+chips+%23best", Engine.DUCKDUCKGO.urlFor("fish & chips #best"))
    }

    @Test fun embeddedDuckDuckGoHidesHeader() {
        assertEquals("https://duckduckgo.com/?q=fish&ko=-2", Engine.DUCKDUCKGO.urlFor("fish", embedded = true))
        assertEquals("https://search.brave.com/search?q=fish", Engine.BRAVE.urlFor("fish", embedded = true))
    }

    @Test fun braveEncodesNonAscii() {
        assertEquals("https://search.brave.com/search?q=caf%C3%A9+M%C4%81ori", Engine.BRAVE.urlFor("café Māori"))
    }

    @Test fun fromNameDefaultsToDuckDuckGo() {
        assertEquals(Engine.DUCKDUCKGO, Engine.fromName(null))
        assertEquals(Engine.DUCKDUCKGO, Engine.fromName("bogus"))
        assertEquals(Engine.BRAVE, Engine.fromName("BRAVE"))
    }
}
