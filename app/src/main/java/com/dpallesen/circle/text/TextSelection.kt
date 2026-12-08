package com.dpallesen.circle.text

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A rectangle in screen pixels. Kept free of Android classes so it can be unit tested. */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val area get() = max(0, width).toLong() * max(0, height).toLong()
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2

    fun contains(x: Int, y: Int) = x in left until right && y in top until bottom

    fun intersectionArea(o: Box): Long {
        val w = min(right, o.right) - max(left, o.left)
        val h = min(bottom, o.bottom) - max(top, o.top)
        return if (w <= 0 || h <= 0) 0 else w.toLong() * h.toLong()
    }

    fun padded(p: Int) = Box(left - p, top - p, right + p, bottom + p)

    fun clampTo(w: Int, h: Int) = Box(left.coerceIn(0, w), top.coerceIn(0, h), right.coerceIn(0, w), bottom.coerceIn(0, h))

    companion object {
        /** Bounding box of a finger stroke. */
        fun around(xs: List<Float>, ys: List<Float>): Box? {
            if (xs.isEmpty() || xs.size != ys.size) return null
            return Box(xs.min().toInt(), ys.min().toInt(), xs.max().toInt() + 1, ys.max().toInt() + 1)
        }
    }
}

/** A piece of on-screen text and where it is, from the assist structure or from OCR. */
/**
 * A piece of text on screen. [line] is the text line OCR read it from (screen pixels), so the
 * line can be read again with every model (see Ocr.reread); null for the app's own text.
 */
data class TextNode(val text: String, val box: Box, val line: Box? = null)

object TextSelection {

    /** A stroke smaller than this (in pixels, both ways) counts as a tap. */
    const val TAP_SLOP = 40

    /**
     * Text nodes the selection covers: the node's centre is inside the selection,
     * most of the node is inside it, or most of the selection lies on the node
     * (circling the middle of a large paragraph).
     */
    fun nodesIn(nodes: List<TextNode>, sel: Box): List<TextNode> = nodes.filter { n ->
        if (n.text.isBlank() || n.box.area == 0L || sel.area == 0L) return@filter false
        val inter = n.box.intersectionArea(sel)
        inter > 0 && (
            sel.contains(n.box.centerX, n.box.centerY) ||
                inter * 2 >= n.box.area ||
                inter * 2 >= sel.area
            )
    }

    /**
     * True when a circle around [area] is really of a picture: a few characters (OCR noise on
     * a photo, e.g. a lattice read as "XX") filling a tiny part of a large area. A tight circle
     * around a short word is still text.
     */
    fun looksLikePicture(words: List<TextNode>, area: Box): Boolean {
        if (words.isEmpty()) return true
        val chars = words.sumOf { w -> w.text.count { it.isLetterOrDigit() } }
        if (chars > 6 || area.area == 0L) return false
        val covered = words.sumOf { it.box.intersectionArea(area) }
        return covered * 25 < area.area // under 4% of the area
    }

    /**
     * Puts the words of re-read lines ([reread], keyed by [TextNode.line]) in place of the words
     * that came from those lines. Returns the new [words] and the new [selected]: a selected word
     * on a re-read line becomes the new words of that line that overlap it.
     */
    fun swapLines(
        words: List<TextNode>, selected: Collection<TextNode>, reread: Map<Box, List<TextNode>>,
    ): Pair<List<TextNode>, List<TextNode>> {
        val done = HashSet<Box>()
        val newWords = mutableListOf<TextNode>()
        for (w in words) {
            val line = w.line
            val fresh = if (line != null) reread[line] else null
            if (fresh == null) newWords += w
            else if (done.add(line!!)) newWords += fresh
        }
        val newSelected = LinkedHashSet<TextNode>()
        for (w in selected) {
            val fresh = w.line?.let { reread[it] }
            if (fresh == null) { newSelected += w; continue }
            fresh.filterTo(newSelected) { n ->
                n.box.centerX in w.box.left until w.box.right || w.box.centerX in n.box.left until n.box.right
            }
        }
        return newWords to newSelected.toList()
    }

    /** OCR words inside a circled area: the word's centre must be inside it. */
    fun wordsIn(words: List<TextNode>, sel: Box): List<TextNode> =
        words.filter { it.text.isNotBlank() && sel.contains(it.box.centerX, it.box.centerY) }

    /** For a tap on OCR words: the word under the finger, or the nearest one within [slop] pixels. */
    fun wordNear(words: List<TextNode>, x: Int, y: Int, slop: Int = 30): TextNode? =
        words.filter { it.box.padded(slop).contains(x, y) }
            .minByOrNull { val dx = (it.box.centerX - x).toLong(); val dy = (it.box.centerY - y).toLong(); dx * dx + dy * dy }

    /** For a tap: the smallest node under the finger. */
    fun nodeAt(nodes: List<TextNode>, x: Int, y: Int): TextNode? =
        nodes.filter { it.text.isNotBlank() && it.box.contains(x, y) }.minByOrNull { it.box.area }

    /**
     * Joins nodes in reading order. Nodes whose vertical centres are close are on the same line
     * and are joined with a space; lines are joined with newlines. Repeated text in the same
     * place (a container echoing its child) is dropped.
     */
    fun join(nodes: List<TextNode>): String {
        val unique = dedupe(nodes)
        if (unique.isEmpty()) return ""
        val sorted = unique.sortedWith(compareBy({ it.box.centerY }, { it.box.left }))
        val lines = mutableListOf<MutableList<TextNode>>()
        for (n in sorted) {
            val line = lines.lastOrNull()
            val ref = line?.first()
            if (ref != null && abs(n.box.centerY - ref.box.centerY) * 2 < min(ref.box.height, n.box.height)) {
                line.add(n)
            } else {
                lines.add(mutableListOf(n))
            }
        }
        return lines.joinToString("\n") { l ->
            val ordered = if (isRtl(l)) l.sortedByDescending { it.box.right } else l.sortedBy { it.box.left }
            ordered.joinToString(" ") { it.text.trim() }
        }.trim()
    }

    /** A line is right to left when most of its words start with a right-to-left letter. */
    private fun isRtl(line: List<TextNode>): Boolean {
        val dirs = line.mapNotNull { n ->
            n.text.firstOrNull { Character.isLetter(it) }?.let {
                val d = Character.getDirectionality(it)
                d == Character.DIRECTIONALITY_RIGHT_TO_LEFT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
            }
        }
        return dirs.count { it } * 2 > dirs.size
    }

    /** Longest texts win: a node is dropped if an overlapping kept node already contains its text. */
    private fun dedupe(nodes: List<TextNode>): List<TextNode> {
        val out = mutableListOf<TextNode>()
        for (n in nodes.filter { it.text.isNotBlank() }.sortedByDescending { it.text.trim().length }) {
            val t = n.text.trim()
            if (out.none { o -> o.box.intersectionArea(n.box) > 0 && o.text.contains(t) }) out.add(n)
        }
        return out
    }

    /** Turns selected text into a single-line search query. */
    fun toQuery(text: String, maxLen: Int = 400): String =
        text.replace(Regex("\\s+"), " ").trim().take(maxLen).trim()
}
