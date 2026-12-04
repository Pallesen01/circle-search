package com.dpallesen.circle.text

/** Post-processing for PaddleOCR (DB text detection and CTC recognition). Pure Kotlin, unit tested. */
object OcrPost {

    /** A detected text line in detector-map pixels (before scaling back). */
    data class Region(val left: Float, val top: Float, val right: Float, val bottom: Float)

    /** Mean character confidence of a recognised line (weighted by word length). */
    fun confidence(words: List<Word>): Float {
        val n = words.sumOf { it.text.length }
        return if (n == 0) 0f else words.sumOf { (it.confidence * it.text.length).toDouble() }.toFloat() / n
    }

    /**
     * True when the main model's reading of a [width] x [height] line looks wrong: low
     * confidence, or far fewer characters than a line that long should hold (letters the
     * model doesn't know come out as nothing).
     */
    fun suspicious(words: List<Word>, width: Int, height: Int): Boolean {
        if (words.isEmpty()) return true
        val chars = words.sumOf { it.text.length }
        val expected = width.toFloat() / height.coerceAtLeast(1)
        return confidence(words) < 0.93f || chars < expected * 0.8f
    }

    /** Share of the letters in [text] written in one of [scripts]. */
    fun nativeShare(text: String, scripts: Set<Character.UnicodeScript>): Float {
        var letters = 0
        var native = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (!Character.isLetter(cp)) continue
            letters++
            if (Character.UnicodeScript.of(cp) in scripts) native++
        }
        return if (letters == 0) 0f else native.toFloat() / letters
    }

    /**
     * A horizontal strip of the screen for full-screen OCR: [top] until [bottom] is read, and
     * words whose centre falls in [ownTop] until [ownBottom] are kept, so the overlap between
     * strips doesn't produce duplicates.
     */
    data class Tile(val top: Int, val bottom: Int, val ownTop: Int, val ownBottom: Int)

    /**
     * Splits a [width] x [height] image into full-width strips about as tall as it is wide,
     * overlapping by [overlap] pixels (more than a text line), so detection isn't scaled
     * down as far as it would be for the whole screen at once.
     */
    fun tiles(width: Int, height: Int, overlap: Int = 160): List<Tile> {
        val size = maxOf(width, overlap * 3)
        if (height <= size + size / 5) return listOf(Tile(0, height, 0, height))
        val step = size - overlap
        val tops = mutableListOf(0)
        while (tops.last() + size < height) tops += minOf(tops.last() + step, height - size)
        return tops.mapIndexed { i, top ->
            val ownTop = if (i == 0) 0 else (top + tops[i - 1] + size) / 2
            val ownBottom = if (i == tops.lastIndex) height else (tops[i + 1] + top + size) / 2
            Tile(top, minOf(top + size, height), ownTop, ownBottom)
        }
    }

    /**
     * DB detection post-processing for horizontal screen text: threshold the probability map,
     * find connected regions, drop weak or tiny ones, and expand each box ("unclip").
     */
    fun boxes(
        prob: FloatArray, w: Int, h: Int,
        thresh: Float = 0.3f, boxThresh: Float = 0.6f, unclip: Float = 1.5f, minSide: Int = 3,
    ): List<Region> {
        val seen = BooleanArray(w * h)
        val queue = IntArray(w * h)
        val out = mutableListOf<Region>()
        for (start in 0 until w * h) {
            if (seen[start] || prob[start] <= thresh) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            seen[start] = true
            var l = w; var t = h; var r = -1; var b = -1
            var sum = 0.0
            while (head < tail) {
                val p = queue[head++]
                val x = p % w
                val y = p / w
                sum += prob[p]
                if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
                if (x > 0) visit(p - 1, prob, thresh, seen, queue, tail).also { if (it) tail++ }
                if (x < w - 1) visit(p + 1, prob, thresh, seen, queue, tail).also { if (it) tail++ }
                if (y > 0) visit(p - w, prob, thresh, seen, queue, tail).also { if (it) tail++ }
                if (y < h - 1) visit(p + w, prob, thresh, seen, queue, tail).also { if (it) tail++ }
            }
            val bw = r - l + 1
            val bh = b - t + 1
            if (bw < minSide || bh < minSide) continue
            if (sum / tail < boxThresh) continue
            val d = bw.toFloat() * bh * unclip / (2f * (bw + bh))
            out += Region(
                (l - d).coerceAtLeast(0f), (t - d).coerceAtLeast(0f),
                (r + 1 + d).coerceAtMost(w.toFloat()), (b + 1 + d).coerceAtMost(h.toFloat()),
            )
        }
        return out
    }

    private fun visit(p: Int, prob: FloatArray, thresh: Float, seen: BooleanArray, queue: IntArray, tail: Int): Boolean {
        if (seen[p] || prob[p] <= thresh) return false
        seen[p] = true
        queue[tail] = p
        return true
    }

    /** A recognised word: text, its span in output frames, and mean confidence. */
    data class Word(val text: String, val firstFrame: Int, val lastFrame: Int, val confidence: Float)

    /**
     * Greedy CTC decoding of recognition output [logits] ([frames] x [classes], row-major).
     * Label 0 is the blank; [labels] maps class index to text (the last one is a space).
     * Splits the result into words, keeping which frames each word came from.
     */
    fun decode(logits: FloatArray, frames: Int, classes: Int, labels: List<String>): List<Word> {
        val words = mutableListOf<Word>()
        val sb = StringBuilder()
        var first = -1
        var last = -1
        var confSum = 0f
        var confN = 0
        var prev = 0
        fun flush() {
            val t = sb.toString().trim()
            if (t.isNotEmpty()) words += Word(t, first, last, confSum / confN.coerceAtLeast(1))
            sb.clear(); first = -1; last = -1; confSum = 0f; confN = 0
        }
        for (f in 0 until frames) {
            var best = 0
            var bestV = Float.NEGATIVE_INFINITY
            val base = f * classes
            for (c in 0 until classes) {
                val v = logits[base + c]
                if (v > bestV) { bestV = v; best = c }
            }
            if (best != 0 && best != prev) {
                val ch = labels.getOrElse(best) { "" }
                if (ch == " ") {
                    flush()
                } else {
                    if (first < 0) first = f
                    last = f
                    sb.append(ch)
                    confSum += bestV
                    confN++
                }
            }
            prev = best
        }
        flush()
        return words
    }
}
