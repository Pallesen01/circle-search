package com.dpallesen.circle.search

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** [embedded] is added to results shown inside Circle (DuckDuckGo's ko=-2 turns its header off). */
enum class Engine(val label: String, private val base: String, private val embedded: String) {
    DUCKDUCKGO("DuckDuckGo", "https://duckduckgo.com/?q=", "&ko=-2"),
    BRAVE("Brave", "https://search.brave.com/search?q=", "");

    /** Search URL; [embedded] for the results sheet, without the engine's own header where possible. */
    fun urlFor(query: String, embedded: Boolean = false): String =
        base + URLEncoder.encode(query, StandardCharsets.UTF_8) + if (embedded) this.embedded else ""

    companion object {
        fun fromName(name: String?): Engine = entries.firstOrNull { it.name == name } ?: DUCKDUCKGO
    }
}
