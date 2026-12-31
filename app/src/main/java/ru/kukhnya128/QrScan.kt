package ru.kukhnya128

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import ru.kukhnya128.core.KeyParser

// QRSCAN_S01_GUARD
/** Картинка или файл -> ключ sing-box (текст читаем как есть, иначе ищем QR). */
object QrScan {

    fun extractKey(text: String): String? {
        KeyParser.extractFirst(text)?.let { return it }
        for (prefix in listOf("vpn://", "https://", "http://")) {
            val i = text.indexOf(prefix, ignoreCase = true)
            if (i >= 0) {
                return text.substring(i).lineSequence().firstOrNull { it.isNotBlank() }?.trim()
            }
        }
        return null
    }

    fun fromBytes(b: ByteArray): String? {
        if (b.isEmpty() || b.size > 20_000_000) return null
        val bmp = BitmapFactory.decodeByteArray(b, 0, b.size)
        if (bmp != null) return fromBitmap(bmp)
        val text = String(b, Charsets.UTF_8)
        return extractKey(text)
    }

    fun fromBitmap(src: Bitmap): String? {
        var bmp = src
        val maxSide = maxOf(bmp.width, bmp.height)
        if (maxSide > 1400) {
            val k = 1400f / maxSide
            bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt(), (bmp.height * k).toInt(), true)
        }
        val minSide = minOf(bmp.width, bmp.height)
        if (minSide < 320) {
            val k = 320f / minSide
            bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt(), (bmp.height * k).toInt(), true)
        }
        repeat(4) { i ->
            val cur = if (i == 0) bmp else {
                val m = Matrix()
                m.postRotate(90f * i)
                Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            }
            decode(cur)?.let { t -> extractKey(t)?.let { return it } }
        }
        return null
    }

    private fun decode(bmp: Bitmap): String? {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val lum = RGBLuminanceSource(w, h, px)
        val hints = hashMapOf(
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)
        )
        for (bin in listOf(HybridBinarizer(lum), GlobalHistogramBinarizer(lum))) {
            try {
                return MultiFormatReader().decode(BinaryBitmap(bin), hints).text
            } catch (_: Exception) {
            }
        }
        return null
    }
}
