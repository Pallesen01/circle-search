package com.dpallesen.circle.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionsTest {

    @Test fun findsLinksWithAndWithoutScheme() {
        val a = Actions.find("Docs at https://mozilla.github.io/geckoview/. Or see example.co.nz/help, thanks")
        assertEquals(
            listOf(Action.Link("https://mozilla.github.io/geckoview/"), Action.Link("https://example.co.nz/help")),
            a,
        )
    }

    @Test fun emailDomainIsNotALink() {
        assertEquals(listOf(Action.Email("someone@example.com")), Actions.find("Write to someone@example.com today"))
    }

    @Test fun findsPhoneNumbers() {
        assertEquals(listOf(Action.Phone("021 123 4567")), Actions.find("Call 021 123 4567 now"))
        assertEquals(listOf(Action.Phone("+64 9 123 4567")), Actions.find("Ph: +64 9 123 4567."))
        assertEquals(listOf(Action.Phone("(555) 123-4567")), Actions.find("Office (555) 123-4567"))
    }

    @Test fun ignoresNumbersThatAreNotPhones() {
        assertTrue(Actions.find("Released 2024-11-03, version 12345678, 2024 2025 2026").isEmpty())
        assertTrue(Actions.find("Price \$1,299.00").isEmpty())
    }

    @Test fun findsStreetAddresses() {
        assertEquals(listOf(Action.Place("12 Queen Street, Auckland Central")), Actions.find("Visit us at 12 Queen Street, Auckland Central"))
        assertEquals(listOf(Action.Place("3/45 Great South Rd")), Actions.find("Shop 3/45 Great South Rd."))
    }

    @Test fun codes() {
        assertEquals(Action.Link("https://x.org/a?b=1"), Actions.fromCode("https://x.org/a?b=1"))
        assertEquals(Action.Wifi("Home;Net", "p@ss:word"), Actions.fromCode("WIFI:T:WPA;S:Home\\;Net;P:p@ss\\:word;;"))
        assertEquals(Action.Wifi("Cafe", null), Actions.fromCode("WIFI:S:Cafe;T:nopass;;"))
        assertEquals(Action.Phone("+6491234567"), Actions.fromCode("tel:+6491234567"))
        assertEquals(null, Actions.fromCode("9780141036144"))
    }
}
