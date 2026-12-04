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

    private var env: OrtEnvironment? = null
    private var det: OrtSession? = null
    private var rec: OrtSession? = null
    private var labels: List<String> = emptyList()

    @Synchronized
    fun warmUp(context: Context) {
        if (det != null) return
        val e = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(4)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        fun bytes(name: String) = context.assets.open("ocr/$name").use { it.readBytes() }
        det = e.createSession(bytes("det.onnx"), opts)
        rec = e.createSession(bytes("rec.onnx"), opts)
        labels = JSONArray(String(bytes("labels.json"), Charsets.UTF_8)).let { a -> List(a.length()) { a.getString(it) } }
        env = e
    }

    /**
     * Finds words in [image] (a crop of the screen) and returns them with boxes in screen
     * pixels. [offsetX]/[offsetY] are the crop's position on screen; [toScreen] converts
     * bitmap pixels to screen pixels.
     */
    @Synchronized
    fun words(
        context: Context, image: Bitmap, offsetX: Int, offsetY: Int, toScreen: Float = 1f,
        cancelled: () -> Boolean = { false },
    ): List<TextNode> {
        warmUp(context)
        val out = mutableListOf<TextNode>()
        if (cancelled()) return out
        for (line in detect(image)) {
            if (cancelled()) break
            val l = line.left.toInt()
            val t = line.top.toInt()
            val w = (line.right - line.left).toInt()
            val h = (line.bottom - line.top).toInt()
            if (w < 4 || h < 4) continue
            val crop = Bitmap.createBitmap(image, l, t, w.coerceAtMost(image.width - l), h.coerceAtMost(image.height - t))
            try {
                val (words, frames) = recognize(crop)
                if (frames == 0) continue
                val px = crop.width.toFloat() / frames // line pixels per output frame
                for (word in words) {
                    if (word.confidence < MIN_CONFIDENCE) continue
                    val x0 = l + (word.firstFrame - 0.5f).coerceAtLeast(0f) * px
                    val x1 = l + (word.lastFrame + 1.5f).coerceAtMost(frames.toFloat()) * px
                    fun sx(v: Float) = (offsetX + v * toScreen).roundToInt()
                    fun sy(v: Float) = (offsetY + v * toScreen).roundToInt()
                    out += TextNode(word.text, Box(sx(x0), sy(t.toFloat()), sx(x1), sy((t + crop.height).toFloat())))
                }
            } finally {
                if (crop !== image) crop.recycle()
            }
        }
        return out
    }

    /**
     * Finds every word on the whole [screen] in overlapping strips (see [OcrPost.tiles]).
     * [toScreen] converts bitmap pixels to screen pixels. Returns null if [cancelled] turned true.
     */
    @Synchronized
    fun screenWords(context: Context, screen: Bitmap, toScreen: Float, cancelled: () -> Boolean): List<TextNode>? {
        val out = mutableListOf<TextNode>()
        for (t in OcrPost.tiles(screen.width, screen.height)) {
            if (cancelled()) return null
            val strip = Bitmap.createBitmap(screen, 0, t.top, screen.width, t.bottom - t.top)
            try {
                val found = words(context, strip, 0, (t.top * toScreen).roundToInt(), toScreen, cancelled)
                val ownTop = t.ownTop * toScreen
                val ownBottom = t.ownBottom * toScreen
                found.filterTo(out) { it.box.centerY >= ownTop && it.box.centerY < ownBottom }
            } finally {
                if (strip !== screen) strip.recycle()
            }
        }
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

    /** Recognises one text line; returns its words and the number of output frames. */
    private fun recognize(line: Bitmap): Pair<List<OcrPost.Word>, Int> {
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
        val shape = LongArray(3)
        val logits = run(rec!!, input, longArrayOf(1, 3, REC_HEIGHT.toLong(), w.toLong()), shape)
        val frames = shape[1].toInt()
        val classes = shape[2].toInt()
        return OcrPost.decode(logits, frames, classes, labels) to frames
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
