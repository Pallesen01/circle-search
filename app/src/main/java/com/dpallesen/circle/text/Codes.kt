package com.dpallesen.circle.text

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.GenericMultipleBarcodeReader
import kotlin.math.roundToInt

/** A QR code or barcode on screen, with its box in screen pixels. */
data class Code(val text: String, val box: Box)

/** Finds QR codes and barcodes with ZXing (Apache-2.0), on the phone. Call from a background thread. */
object Codes {
    private val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(
            BarcodeFormat.QR_CODE, BarcodeFormat.DATA_MATRIX, BarcodeFormat.AZTEC, BarcodeFormat.PDF_417,
            BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A, BarcodeFormat.UPC_E,
            BarcodeFormat.CODE_128, BarcodeFormat.CODE_39,
        ),
    )

    /** Every code in [image]; [toScreen] converts bitmap pixels to screen pixels. */
    fun find(image: Bitmap, toScreen: Float): List<Code> {
        val w = image.width
        val h = image.height
        val px = IntArray(w * h)
        image.getPixels(px, 0, w, 0, 0, w, h)
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, px)))
        val results = try {
            GenericMultipleBarcodeReader(MultiFormatReader()).decodeMultiple(bitmap, hints)
        } catch (_: NotFoundException) {
            return emptyList()
        }
        return results.mapNotNull { r ->
            val pts = r.resultPoints?.filterNotNull().orEmpty()
            if (pts.isEmpty() || r.text.isNullOrBlank()) return@mapNotNull null
            var l = pts.minOf { it.x }; var t = pts.minOf { it.y }
            var rt = pts.maxOf { it.x }; var b = pts.maxOf { it.y }
            // Barcodes report points on one scan line; give them some height.
            if (b - t < 20) { t -= 40; b += 40 }
            val pad = 12
            fun s(v: Float) = (v * toScreen).roundToInt()
            Code(r.text, Box(s(l - pad), s(t - pad), s(rt + pad), s(b + pad)))
        }.distinctBy { it.text }
    }
}
