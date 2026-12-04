package com.dpallesen.circle.text

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A paragraph of on-screen text: its lines, joined text and outline, in screen pixels. */
data class Block(val text: String, val box: Box, val lines: List<Box>) {
    /** Typical line height, for sizing the translated text. */
    val lineHeight: Int get() = lines.map { it.height }.sorted()[lines.size / 2]
}

/** Groups OCR words into lines and lines into paragraphs, for translating in place. Pure Kotlin, unit tested. */
object Blocks {

    private data class Line(val words: List<TextNode>, val box: Box) {
        val text: String get() = TextSelection.join(words)
    }

    fun group(words: List<TextNode>): List<Block> {
        val lines = lines(words.filter { it.text.isNotBlank() })
        val blocks = mutableListOf<MutableList<Line>>()
        for (l in lines.sortedWith(compareBy({ it.box.top }, { it.box.left }))) {
            val target = blocks.lastOrNull { b -> continues(b.last(), l) }
            if (target != null) target += l else blocks += mutableListOf(l)
        }
        return blocks.map { b ->
            val box = Box(b.minOf { it.box.left }, b.minOf { it.box.top }, b.maxOf { it.box.right }, b.maxOf { it.box.bottom })
            Block(joinLines(b.map { it.text }), box, b.map { it.box })
        }
    }

    /** Words on the same row, split where the gap is wide enough to be another column. */
    private fun lines(words: List<TextNode>): List<Line> {
        val rows = mutableListOf<MutableList<TextNode>>()
        for (w in words.sortedWith(compareBy({ it.box.centerY }, { it.box.left }))) {
            val row = rows.lastOrNull()
            val ref = row?.first()
            if (ref != null && abs(w.box.centerY - ref.box.centerY) * 2 < min(ref.box.height, w.box.height)) row += w
            else rows += mutableListOf(w)
        }
        val out = mutableListOf<Line>()
        for (row in rows) {
            val sorted = row.sortedBy { it.box.left }
            var cur = mutableListOf(sorted.first())
            for (w in sorted.drop(1)) {
                val prev = cur.last()
                val h = max(prev.box.height, w.box.height)
                if (w.box.left - prev.box.right > h * 2) {
                    out += line(cur); cur = mutableListOf(w)
                } else cur += w
            }
            out += line(cur)
        }
        return out
    }

    private fun line(words: List<TextNode>) =
        Line(words, Box(words.minOf { it.box.left }, words.minOf { it.box.top }, words.maxOf { it.box.right }, words.maxOf { it.box.bottom }))

    /** True when [next] carries on the paragraph that ends with [last]. */
    private fun continues(last: Line, next: Line): Boolean {
        val a = last.box
        val b = next.box
        val h = min(a.height, b.height).coerceAtLeast(1)
        val similarSize = max(a.height, b.height).toFloat() / h < 1.25f
        val gap = b.top - a.bottom
        val close = gap > -h / 2 && gap < h * 0.9f
        val overlap = min(a.right, b.right) - max(a.left, b.left)
        val aligned = overlap > 0 || abs(a.left - b.left) < h
        return similarSize && close && aligned
    }

    /** Joins a paragraph's lines into running text, mending words hyphenated across lines. */
    fun joinLines(lines: List<String>): String {
        val sb = StringBuilder()
        for (l in lines.map { it.trim() }.filter { it.isNotEmpty() }) {
            if (sb.isEmpty()) { sb.append(l); continue }
            if (sb.endsWith("-") && sb.length > 1 && sb[sb.length - 2].isLetter() && l.first().isLowerCase()) {
                sb.setLength(sb.length - 1)
                sb.append(l)
            } else sb.append(' ').append(l)
        }
        return sb.toString()
    }
}
