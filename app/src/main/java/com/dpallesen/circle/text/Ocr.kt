package com.dpallesen.circle.text

import android.content.Context
import android.graphics.Bitmap
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File

/** On-device OCR with Tesseract (no network, no Google). Call from a background thread. */
object Ocr {
    private const val LANG = "eng"
    private var api: TessBaseAPI? = null

    @Synchronized
    fun recognize(context: Context, image: Bitmap): String {
        val tess = api ?: open(context).also { api = it }
        // Tesseract reads small UI text better when it is enlarged.
        val scale = if (image.height < 300) 2 else 1
        val input = if (scale > 1) Bitmap.createScaledBitmap(image, image.width * scale, image.height * scale, true) else image
        return try {
            tess.setImage(input)
            tess.getUTF8Text().orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        } finally {
            tess.clear()
            if (input !== image) input.recycle()
        }
    }

    private fun open(context: Context): TessBaseAPI {
        val root = File(context.filesDir, "ocr")
        val data = File(root, "tessdata/$LANG.traineddata")
        if (!data.exists() || data.length() == 0L) {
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
