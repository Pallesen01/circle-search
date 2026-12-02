package com.dpallesen.circle.text

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File

/** On-device OCR with Tesseract (no network, no Google). Call from a background thread. */
object Ocr {
    private const val LANG = "eng"
    private const val MIN_CONFIDENCE = 25f
    private var api: TessBaseAPI? = null

    /** Opens Tesseract ahead of time so the first circle is quick. */
    @Synchronized
    fun warmUp(context: Context) {
        if (api == null) api = open(context)
    }

    /**
     * Finds words in [image] (a crop of the screen) and returns them with boxes in screen
     * pixels. [offsetX]/[offsetY] are the crop's position on screen; [toScreen] converts
     * bitmap pixels to screen pixels.
     */
    @Synchronized
    fun words(context: Context, image: Bitmap, offsetX: Int, offsetY: Int, toScreen: Float = 1f): List<TextNode> {
        val tess = api ?: open(context).also { api = it }
        // Small UI text reads better enlarged; light-on-dark text reads better inverted.
        val scale = if (image.height < 400) 2f else 1f
        val input = prepare(image, scale)
        val out = mutableListOf<TextNode>()
        try {
            tess.setImage(input)
            tess.getUTF8Text() // runs recognition
            val it = tess.resultIterator ?: return out
            try {
                it.begin()
                do {
                    val w = it.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_WORD)?.trim().orEmpty()
                    if (w.isEmpty() || it.confidence(TessBaseAPI.PageIteratorLevel.RIL_WORD) < MIN_CONFIDENCE) continue
                    val r = it.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                    fun sx(v: Int) = (offsetX + v / scale * toScreen).toInt()
                    fun sy(v: Int) = (offsetY + v / scale * toScreen).toInt()
                    out.add(TextNode(w, Box(sx(r.left), sy(r.top), sx(r.right), sy(r.bottom))))
                } while (it.next(TessBaseAPI.PageIteratorLevel.RIL_WORD))
            } finally {
                it.delete()
            }
        } finally {
            tess.clear()
            if (input !== image) input.recycle()
        }
        return out
    }

    private fun prepare(image: Bitmap, scale: Float): Bitmap {
        val dark = meanLuminance(image) < 110
        if (!dark && scale == 1f) return image
        val w = (image.width * scale).toInt()
        val h = (image.height * scale).toInt()
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        if (dark) {
            paint.colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f,
            )))
        }
        Canvas(out).apply { scale(scale, scale); drawBitmap(image, 0f, 0f, paint) }
        return out
    }

    private fun meanLuminance(b: Bitmap): Int {
        var sum = 0L
        var n = 0
        val stepX = maxOf(1, b.width / 24)
        val stepY = maxOf(1, b.height / 24)
        var y = 0
        while (y < b.height) {
            var x = 0
            while (x < b.width) {
                val p = b.getPixel(x, y)
                sum += (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
                n++
                x += stepX
            }
            y += stepY
        }
        return if (n == 0) 255 else (sum / n).toInt()
    }

    private fun open(context: Context): TessBaseAPI {
        val root = File(context.filesDir, "ocr")
        val data = File(root, "tessdata/$LANG.traineddata")
        // The asset is stored uncompressed, so its length is known; a different length means the model changed.
        val bundled = context.assets.openFd("tessdata/$LANG.traineddata").use { it.length }
        if (!data.exists() || data.length() != bundled) {
            data.parentFile?.mkdirs()
            val tmp = File(data.path + ".tmp")
            context.assets.open("tessdata/$LANG.traineddata").use { i -> tmp.outputStream().use { i.copyTo(it) } }
            tmp.renameTo(data)
        }
        val tess = TessBaseAPI()
        check(tess.init(root.absolutePath, LANG)) { "Could not start OCR" }
        tess.pageSegMode = TessBaseAPI.PageSegMode.PSM_AUTO
        return tess
    }
}
