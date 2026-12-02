package com.dpallesen.circle.text

import kotlin.math.max
import kotlin.math.min

/**
 * Improves OCR text using the exact text apps report through the assist structure.
 *
 * OCR gives good word positions (for highlighting) but imperfect spelling. Apps usually
 * report their text exactly, but only per view (a whole paragraph), not per word. This
 * lines the OCR words up against the view's real words and swaps in the real ones.
 */
object TextAlign {

    private const val MATCH_THRESHOLD = 0.5

    /**
     * Returns the text for [selected] OCR words. [all] are every OCR word found in the area
     * (they give context for the alignment); [nodes] are the app-reported text views.
     */
    fun refine(selected: List<TextNode>, all: List<TextNode>, nodes: List<TextNode>): String {
        if (selected.isEmpty()) return ""
        val textNodes = nodes.filter { tokens(it.text).isNotEmpty() }
        if (textNodes.isEmpty()) return TextSelection.join(selected)

        // Each OCR word belongs to the smallest app text view containing its centre.
        fun ownerOf(w: TextNode) = textNodes.filter { it.box.contains(w.box.centerX, w.box.centerY) }.minByOrNull { it.box.area }

        val selectedSet = selected.toSet()
        val pieces = mutableListOf<TextNode>()
        val byOwner = (all + selected).distinct().groupBy { ownerOf(it) }
        for ((owner, words) in byOwner) {
            val chosen = words.filter { it in selectedSet }
            if (chosen.isEmpty()) continue
            if (owner == null) {
                pieces += chosen
                continue
            }
            val replacement = replace(readingOrder(words), chosen.toSet(), tokens(owner.text))
            if (replacement == null) {
                pieces += chosen
            } else {
                pieces += TextNode(replacement, union(chosen.map { it.box }))
            }
        }
        return TextSelection.join(pieces)
    }

    /**
     * Aligns OCR [words] to the view's real [tokens] and returns the real tokens covering
     * the [chosen] words, or null when the alignment isn't convincing.
     */
    internal fun replace(words: List<TextNode>, chosen: Set<TextNode>, tokens: List<String>): String? {
        val map = align(words.map { it.text }, tokens)
        val idx = words.indices.filter { words[it] in chosen }
        val mapped = idx.mapNotNull { map[it] }
        if (mapped.isEmpty() || mapped.size * 2 < idx.size) return null
        return tokens.subList(mapped.min(), mapped.max() + 1).joinToString(" ")
    }

    /**
     * Semi-global alignment: the OCR words must all be placed, but may start and end
     * anywhere in the token list. Returns OCR index -> token index for good matches.
     */
    internal fun align(ocr: List<String>, tokens: List<String>): Map<Int, Int> {
        val n = ocr.size
        val m = tokens.size
        if (n == 0 || m == 0) return emptyMap()
        val gap = -0.6
        val score = Array(n + 1) { DoubleArray(m + 1) }
        val move = Array(n + 1) { IntArray(m + 1) } // 0 = diagonal, 1 = skip OCR word, 2 = skip token
        for (i in 1..n) { score[i][0] = score[i - 1][0] + gap; move[i][0] = 1 }
        // score[0][j] = 0: free to start anywhere in the tokens.
        val sims = Array(n) { i -> DoubleArray(m) { j -> similarity(ocr[i], tokens[j]) } }
        for (i in 1..n) for (j in 1..m) {
            val diag = score[i - 1][j - 1] + (sims[i - 1][j - 1] - MATCH_THRESHOLD) * 2
            val up = score[i - 1][j] + gap
            val left = score[i][j - 1] + gap
            when {
                diag >= up && diag >= left -> { score[i][j] = diag; move[i][j] = 0 }
                up >= left -> { score[i][j] = up; move[i][j] = 1 }
                else -> { score[i][j] = left; move[i][j] = 2 }
            }
        }
        // Free to end anywhere in the tokens.
        var j = (0..m).maxBy { score[n][it] }
        var i = n
        val out = HashMap<Int, Int>()
        while (i > 0 && j >= 0) {
            when (if (j == 0) 1 else move[i][j]) {
                0 -> { if (sims[i - 1][j - 1] >= MATCH_THRESHOLD) out[i - 1] = j - 1; i--; j-- }
                1 -> i--
                else -> j--
            }
        }
        return out
    }

    internal fun similarity(a: String, b: String): Double {
        val x = norm(a)
        val y = norm(b)
        if (x.isEmpty() && y.isEmpty()) return 1.0
        if (x.isEmpty() || y.isEmpty()) return 0.0
        return 1.0 - levenshtein(x, y).toDouble() / max(x.length, y.length)
    }

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    private fun tokens(s: String) = s.split(Regex("\\s+")).filter { it.isNotBlank() }

    private fun levenshtein(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = min(min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[b.length]
    }

    /** Top-to-bottom, left-to-right, treating words with close vertical centres as one line. */
    private fun readingOrder(words: List<TextNode>): List<TextNode> {
        val sorted = words.sortedBy { it.box.centerY }
        val lines = mutableListOf<MutableList<TextNode>>()
        for (w in sorted) {
            val ref = lines.lastOrNull()?.first()
            if (ref != null && kotlin.math.abs(w.box.centerY - ref.box.centerY) * 2 < min(ref.box.height, w.box.height)) {
                lines.last().add(w)
            } else {
                lines.add(mutableListOf(w))
            }
        }
        return lines.flatMap { l -> l.sortedBy { it.box.left } }
    }

    private fun union(boxes: List<Box>) = Box(boxes.minOf { it.left }, boxes.minOf { it.top }, boxes.maxOf { it.right }, boxes.maxOf { it.bottom })
}
