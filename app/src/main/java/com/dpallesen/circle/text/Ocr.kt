package com.dpallesen.circle.text

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import org.json.JSONArray
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * On-device OCR with PaddleOCR PP-OCRv5 mobile models (Apache-2.0) run by ONNX Runtime.
 * No network, no Google. Call from a background thread.
 */
object Ocr {
    private const val DET_MAX = 960      // longest side for detection
    private const val DET_MIN = 640      // small crops are enlarged to at least this
    private const val REC_HEIGHT = 48
    private const val REC_MAX_WIDTH = 3200
    private const val MIN_CONFIDENCE = 0.5f

    /** A recognition model: the built-in English one, or a downloaded [ScriptPack]. */
    private class Model(val session: OrtSession, val labels: List<String>, val pack: ScriptPack?)

    private var env: OrtEnvironment? = null
    private var det: OrtSession? = null
    private var builtIn: Model? = null
    private var primary: Model? = null           // Latin pack if installed, else built-in English
    private var others: List<Model> = emptyList() // other installed scripts, tried on doubtful lines
    private var packModels: List<Model> = emptyList()
    private var packSignature = ""

    // Timing totals for the last screenWords() call, for the log.
    private var detectNs = 0L
    private var readNs = 0L
    private var lines = 0

    private fun options() = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(4)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }

    @Synchronized
    fun warmUp(context: Context) {
        if (det == null) {
            val e = OrtEnvironment.getEnvironment()
            fun bytes(name: String) = context.assets.open("ocr/$name").use { it.readBytes() }
            det = e.createSession(bytes("det.onnx"), options())
            val labels = JSONArray(String(bytes("labels.json"), Charsets.UTF_8)).let { a -> List(a.length()) { a.getString(it) } }
            builtIn = Model(e.createSession(bytes("rec.onnx"), options()), labels, null)
            primary = builtIn
            env = e
        }
        usePacks(context)
    }

    /** Loads the downloaded script packs (only when the installed set changed). */
    private fun usePacks(context: Context) {
        val installed = ScriptPack.installed(context)
        val sig = installed.joinToString(",") { it.id + ":" + it.recFile(context).lastModified() }
        if (sig == packSignature) return
        packModels.forEach { runCatching { it.session.close() } }
        val e = env!!
        packModels = installed.mapNotNull { p ->
            runCatching { Model(e.createSession(p.recFile(context).absolutePath, options()), p.labels(context), p) }
                .onFailure { android.util.Log.e("Ocr", "Could not load ${p.id}", it) }.getOrNull()
        }
        primary = packModels.firstOrNull { it.pack == ScriptPack.LATIN } ?: builtIn
        others = packModels.filter { it.pack != ScriptPack.LATIN }
        packSignature = sig
    }

    /**
     * Finds words in [image] (a crop of the screen) and returns them with boxes in screen
     * pixels. [offsetX]/[offsetY] are the crop's position on screen; [toScreen] converts
     * bitmap pixels to screen pixels. [full] reads each line with every installed model; otherwise
     * only the main one is used (much quicker; see [reread]).
     */
    @Synchronized
    fun words(
        context: Context, image: Bitmap, offsetX: Int, offsetY: Int, toScreen: Float = 1f,
        cancelled: () -> Boolean = { false }, full: Boolean = true,
    ): List<TextNode> {
        warmUp(context)
        val out = mutableListOf<TextNode>()
        if (cancelled()) return out
        val d0 = System.nanoTime()
        val found = detect(image)
        detectNs += System.nanoTime() - d0
        for (line in found) {
            if (cancelled()) break
            val l = line.left.toInt()
            val t = line.top.toInt()
            val w = (line.right - line.left).toInt()
            val h = (line.bottom - line.top).toInt()
            if (w < 4 || h < 4) continue
            val r0 = System.nanoTime()
            out += readLine(image, l, t, w, h, offsetX, offsetY, toScreen, full)
            readNs += System.nanoTime() - r0
            lines++
        }
        return out
    }

    /** Reads the line at [l],[t] ([w] x [h] pixels of [image]); returns its words in screen pixels. */
    private fun readLine(
        image: Bitmap, l: Int, t: Int, w: Int, h: Int, offsetX: Int, offsetY: Int, toScreen: Float, full: Boolean,
    ): List<TextNode> {
        val crop = Bitmap.createBitmap(image, l, t, w.coerceAtMost(image.width - l), h.coerceAtMost(image.height - t))
        try {
            val (words, frames, rtl) = if (full) read(crop) else recognize(primary!!, recInput(crop)).let { Triple(it.first, it.second, false) }
            if (frames == 0) return emptyList()
            fun sx(v: Float) = (offsetX + v * toScreen).roundToInt()
            fun sy(v: Float) = (offsetY + v * toScreen).roundToInt()
            val line = Box(sx(l.toFloat()), sy(t.toFloat()), sx((l + crop.width).toFloat()), sy((t + crop.height).toFloat()))
            val px = crop.width.toFloat() / frames // line pixels per output frame
            return words.filter { it.confidence >= MIN_CONFIDENCE }.map { word ->
                val x0 = l + (word.firstFrame - 0.5f).coerceAtLeast(0f) * px
                val x1 = l + (word.lastFrame + 1.5f).coerceAtMost(frames.toFloat()) * px
                // Right-to-left scripts come out of the model in visual order.
                TextNode(if (rtl) word.text.reversed() else word.text, Box(sx(x0), line.top, sx(x1), line.bottom), line)
            }
        } finally {
            if (crop !== image) crop.recycle()
        }
    }

    /** True when installed script packs make [reread] worth doing (more than one model). */
    @Synchronized
    fun hasMoreModels(context: Context): Boolean {
        warmUp(context)
        return primary !== builtIn || others.isNotEmpty()
    }

    /**
     * Reads [lines] (screen pixels, from [TextNode.line]) of the [screen] bitmap again with every
     * installed model: the screen pass only uses the main one. [toScreen] converts bitmap
     * pixels to screen pixels. Returns the new words of each line.
     */
    @Synchronized
    fun reread(context: Context, screen: Bitmap, lines: Collection<Box>, toScreen: Float): Map<Box, List<TextNode>> {
        warmUp(context)
        return lines.associateWith { b ->
            val l = (b.left / toScreen).roundToInt().coerceIn(0, screen.width - 1)
            val t = (b.top / toScreen).roundToInt().coerceIn(0, screen.height - 1)
            val w = (b.width / toScreen).roundToInt()
            val h = (b.height / toScreen).roundToInt()
            if (w < 4 || h < 4) emptyList()
            // Keep the line box as it was, so callers can match the words to it.
            else readLine(screen, l, t, w, h, 0, 0, toScreen, full = true).map { it.copy(line = b) }
        }
    }

    /**
     * Finds every word on the whole [screen] in overlapping strips (see [OcrPost.tiles]), with
     * the main model only; [reread] the lines that matter with the rest.
     * [toScreen] converts bitmap pixels to screen pixels. Returns null if [cancelled] turned true.
     */
    @Synchronized
    fun screenWords(context: Context, screen: Bitmap, toScreen: Float, cancelled: () -> Boolean): List<TextNode>? {
        val out = mutableListOf<TextNode>()
        detectNs = 0L; readNs = 0L; lines = 0
        val tiles = OcrPost.tiles(screen.width, screen.height)
        for (t in tiles) {
            if (cancelled()) return null
            val strip = Bitmap.createBitmap(screen, 0, t.top, screen.width, t.bottom - t.top)
            try {
                val found = words(context, strip, 0, (t.top * toScreen).roundToInt(), toScreen, cancelled, full = false)
                val ownTop = t.ownTop * toScreen
                val ownBottom = t.ownBottom * toScreen
                found.filterTo(out) { it.box.centerY >= ownTop && it.box.centerY < ownBottom }
            } finally {
                if (strip !== screen) strip.recycle()
            }
        }
        android.util.Log.i("Ocr", "Screen ${screen.width}x${screen.height}: ${tiles.size} tiles, $lines lines, " +
            "detect ${detectNs / 1_000_000} ms, read ${readNs / 1_000_000} ms (${primary?.pack?.id ?: "built-in"} only)")
        return if (cancelled()) null else out
    }

    /** Returns text-line boxes in [image] pixels. */
    private fun detect(image: Bitmap): List<OcrPost.Region> {
        val longest = max(image.width, image.height)
        var scale = minOf(1f, DET_MAX.toFloat() / longest)
        if (longest * scale < DET_MIN) scale = DET_MIN.toFloat() / longest
        val nw = max(32, (image.width * scale / 32).roundToInt() * 32)
        val nh = max(32, (image.height * scale / 32).roundToInt() * 32)
        val resized = Bitmap.createScaledBitmap(image, nw, nh, true)
        val input = FloatArray(3 * nw * nh)
        val px = IntArray(nw * nh)
        resized.getPixels(px, 0, nw, 0, 0, nw, nh)
        if (resized !== image) resized.recycle()
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        val plane = nw * nh
        for (i in 0 until plane) {
            val p = px[i]
            input[i] = (((p shr 16) and 0xFF) / 255f - mean[0]) / std[0]
            input[plane + i] = (((p shr 8) and 0xFF) / 255f - mean[1]) / std[1]
            input[2 * plane + i] = ((p and 0xFF) / 255f - mean[2]) / std[2]
        }
        val prob = run(det!!, input, longArrayOf(1, 3, nh.toLong(), nw.toLong()))
        val sx = image.width.toFloat() / nw
        val sy = image.height.toFloat() / nh
        return OcrPost.boxes(prob, nw, nh).map {
            OcrPost.Region(
                (it.left * sx).coerceIn(0f, image.width.toFloat()), (it.top * sy).coerceIn(0f, image.height.toFloat()),
                (it.right * sx).coerceIn(0f, image.width.toFloat()), (it.bottom * sy).coerceIn(0f, image.height.toFloat()),
            )
        }
    }

    /**
     * Reads one text line with the main model; if that looks wrong and other scripts are
     * installed, uses the most confident one whose output is actually in its own script.
     */
    private fun read(line: Bitmap): Triple<List<OcrPost.Word>, Int, Boolean> {
        val input = recInput(line)
        var main = recognize(primary!!, input)
        // The Latin model lacks a few letters (Māori ā, ē, ī) and drops them; the English model
        // keeps a plain letter there. Use whichever read more letters, Latin on a tie.
        val en = builtIn!!
        if (primary !== en) {
            val e = recognize(en, input)
            if (letters(e.first) > letters(main.first)) main = e
        }
        if (others.isEmpty() || !OcrPost.suspicious(main.first, line.width, line.height)) return Triple(main.first, main.second, false)
        var best: Pair<List<OcrPost.Word>, Int>? = null
        var bestPack: ScriptPack? = null
        var bestConf = 0.6f
        for (m in others) {
            val r = recognize(m, input)
            val text = r.first.joinToString("") { it.text }
            if (OcrPost.nativeShare(text, m.pack!!.scripts) < 0.5f) continue
            val c = OcrPost.confidence(r.first)
            if (c > bestConf) { best = r; bestConf = c; bestPack = m.pack }
        }
        val pick = best ?: main
        return Triple(pick.first, pick.second, bestPack?.rtl == true)
    }

    private fun letters(words: List<OcrPost.Word>) = words.sumOf { w -> w.text.count { it.isLetterOrDigit() } }

    private class RecInput(val data: FloatArray, val width: Int)

    /** Scales a line to the recogniser's height and normalises it (the same for every model). */
    private fun recInput(line: Bitmap): RecInput {
        val w = ceil(REC_HEIGHT.toFloat() * line.width / line.height).toInt().coerceIn(16, REC_MAX_WIDTH)
        val resized = Bitmap.createScaledBitmap(line, w, REC_HEIGHT, true)
        val px = IntArray(w * REC_HEIGHT)
        resized.getPixels(px, 0, w, 0, 0, w, REC_HEIGHT)
        if (resized !== line) resized.recycle()
        val plane = w * REC_HEIGHT
        val input = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val p = px[i]
            input[i] = ((p shr 16) and 0xFF) / 127.5f - 1f
            input[plane + i] = ((p shr 8) and 0xFF) / 127.5f - 1f
            input[2 * plane + i] = (p and 0xFF) / 127.5f - 1f
        }
        return RecInput(input, w)
    }

    /** Recognises one prepared line; returns its words and the number of output frames. */
    private fun recognize(model: Model, input: RecInput): Pair<List<OcrPost.Word>, Int> {
        val shape = LongArray(3)
        val logits = run(model.session, input.data, longArrayOf(1, 3, REC_HEIGHT.toLong(), input.width.toLong()), shape)
        val frames = shape[1].toInt()
        val classes = shape[2].toInt()
        return OcrPost.decode(logits, frames, classes, model.labels) to frames
    }

    /** Runs a single-input, single-output model; [outShape] receives the output's last dimensions. */
    private fun run(session: OrtSession, input: FloatArray, shape: LongArray, outShape: LongArray? = null): FloatArray {
        val e = env!!
        OnnxTensor.createTensor(e, FloatBuffer.wrap(input), shape).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                val t = result.get(0) as OnnxTensor
                val s = t.info.shape
                if (outShape != null) for (i in outShape.indices) outShape[outShape.size - 1 - i] = s[s.size - 1 - i]
                val buf = t.floatBuffer
                return FloatArray(buf.remaining()).also { buf.get(it) }
            }
        }
    }
}
