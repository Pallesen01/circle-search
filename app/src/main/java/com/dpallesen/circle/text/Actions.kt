package com.dpallesen.circle.text

/** Something in the selection Circle can act on directly. */
sealed class Action {
    data class Link(val url: String) : Action()
    data class Phone(val number: String) : Action()
    data class Email(val address: String) : Action()
    data class Place(val query: String) : Action()
    data class Wifi(val ssid: String, val password: String?) : Action()
}

/** Finds links, phone numbers, email addresses and street addresses in text. Pure Kotlin, unit tested. */
object Actions {

    private val email = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}""")

    private const val TLDS = "com|org|net|nz|io|dev|app|co|gov|edu|uk|au|de|fr|info|me|tv|ai|ly|gg|xyz|ca|us|eu|jp|cn|in|ru|br|es|it|nl|se|no|fi|ch|be|at|pl|kr|sg|ie|link|site|online|shop|news|blog"
    private val url = Regex(
        """(?i)\b(?:(?:https?://|www\.)[^\s<>"'`]+|[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)*\.(?:$TLDS)\b(?:/[^\s<>"'`]*)?)"""
    )

    private val phone = Regex("""(?<![\w+])\+?\(?\d[\d ().-]{5,}\d(?![\w])""")
    private val usPhone = Regex("""^\(?\d{3}\)?[ .-]\d{3}[ .-]\d{4}$""")

    private const val STREETS = "Street|St|Road|Rd|Avenue|Ave|Lane|Ln|Drive|Dr|Place|Pl|Terrace|Tce|Crescent|Cres|Boulevard|Blvd|Way|Highway|Hwy|Parade|Pde|Court|Ct|Quay|Square|Sq|Close|Grove|Rise|Esplanade|Mews|Track"
    private val street = Regex("""\b\d{1,5}[A-Za-z]?(?:/\d{1,5})?\s+(?:[A-Z][\w'’.-]*\s+){1,4}(?:$STREETS)\b\.?(?:,\s*[A-Z][\w'’ .-]{1,40}){0,3}""")

    /** Up to [max] actions found in [text], links first. */
    fun find(text: String, max: Int = 4): List<Action> {
        val out = LinkedHashSet<Action>()
        val emails = email.findAll(text).map { it.value }.toList()
        for (m in url.findAll(text)) {
            val start = m.range.first
            if (start > 0 && text[start - 1] == '@') continue // the domain of an email address
            if (emails.any { it.contains(m.value, ignoreCase = true) }) continue
            val v = m.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}', '\'', '"')
            if (v.count { it == '.' } == 0 && !v.contains("://")) continue
            out += Action.Link(if (v.contains("://")) v else "https://$v")
        }
        for (m in phone.findAll(text)) {
            val v = m.value.trim()
            val digits = v.count { it.isDigit() }
            if (digits !in 7..15) continue
            if (Regex("""^\d{4}[-.]\d{1,2}[-.]\d{1,2}$""").matches(v)) continue // a date
            val looksLikePhone = v.startsWith("+") || v.startsWith("0") || v.startsWith("(") || usPhone.matches(v)
            if (!looksLikePhone) continue
            out += Action.Phone(v)
        }
        emails.forEach { out += Action.Email(it) }
        for (m in street.findAll(text)) out += Action.Place(m.value.trim().trimEnd(',', '.').take(120))
        return out.take(max)
    }

    /** Turns the text of a QR code or barcode into an action, or null for plain text. */
    fun fromCode(text: String): Action? {
        val t = text.trim()
        return when {
            t.startsWith("http://", true) || t.startsWith("https://", true) -> Action.Link(t)
            t.startsWith("WIFI:", true) -> parseWifi(t)
            t.startsWith("tel:", true) -> Action.Phone(t.substring(4))
            t.startsWith("mailto:", true) -> Action.Email(t.substring(7).substringBefore('?'))
            t.startsWith("geo:", true) -> Action.Place(t.substring(4).substringBefore('?'))
            else -> null
        }
    }

    /** `WIFI:T:WPA;S:name;P:secret;;` with `\` escaping `;`, `,`, `:` and `\`. */
    fun parseWifi(t: String): Action.Wifi? {
        val fields = mutableMapOf<String, String>()
        val body = t.substring(5)
        var i = 0
        while (i < body.length) {
            val colon = body.indexOf(':', i)
            if (colon < 0) break
            val key = body.substring(i, colon).uppercase()
            val sb = StringBuilder()
            var j = colon + 1
            while (j < body.length && body[j] != ';') {
                if (body[j] == '\\' && j + 1 < body.length) j++
                sb.append(body[j])
                j++
            }
            if (key.isNotEmpty()) fields[key] = sb.toString()
            i = j + 1
        }
        val ssid = fields["S"] ?: return null
        return Action.Wifi(ssid, fields["P"]?.takeIf { it.isNotEmpty() })
    }
}
