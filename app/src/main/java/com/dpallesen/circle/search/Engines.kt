package com.dpallesen.circle.search

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

enum class Engine(val label: String, private val base: String) {
    DUCKDUCKGO("DuckDuckGo", "https://duckduckgo.com/?q="),
    BRAVE("Brave", "https://search.brave.com/search?q=");

    fun urlFor(query: String): String = base + URLEncoder.encode(query, StandardCharsets.UTF_8)

    fun other(): Engine = if (this == DUCKDUCKGO) BRAVE else DUCKDUCKGO

    companion object {
        fun fromName(name: String?): Engine = entries.firstOrNull { it.name == name } ?: DUCKDUCKGO
    }
}
