package com.dpallesen.circle.text

/** Post-processing for PaddleOCR (DB text detection and CTC recognition). Pure Kotlin, unit tested. */
object OcrPost {

    /** A detected text line in detector-map pixels (before scaling back). */
    data class Region(val left: Float, val top: Float, val right: Float, val bottom: Float)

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
