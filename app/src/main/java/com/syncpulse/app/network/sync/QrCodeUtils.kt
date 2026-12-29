package com.syncpulse.app.network.sync

import android.graphics.Bitmap
import android.graphics.Color
import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * 100% offline QR code encoder and CameraX frame decoder backed by pure-Java ZXing core.
 * No Google Play Services dependency—works reliably outdoors without internet.
 */
object QrCodeUtils {

    private val readerThreadLocal = object : ThreadLocal<MultiFormatReader>() {
        override fun initialValue(): MultiFormatReader = MultiFormatReader().apply {
            setHints(
                mapOf(
                    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                    DecodeHintType.TRY_HARDER to true
                )
            )
        }
    }

    fun generateQrBitmap(
        content: String,
        sizePx: Int = 512,
        darkColor: Int = Color.parseColor("#140B24"),
        lightColor: Int = Color.parseColor("#F5F0FF")
    ): Bitmap {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 2
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val pixels = IntArray(sizePx * sizePx)
        for (y in 0 until sizePx) {
            val offset = y * sizePx
            for (x in 0 until sizePx) {
                pixels[offset + x] = if (matrix.get(x, y)) darkColor else lightColor
            }
        }
        return Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
        }
    }

    /**
     * Decodes a QR code directly from a CameraX YUV_420_888 ImageProxy Y-plane.
     * Caller is responsible for closing imageProxy after this returns (or let Analyzer close it).
     */
    fun decodeQrFromImage(image: ImageProxy): String? {
        val reader = readerThreadLocal.get() ?: return null
        return try {
            val yPlane = image.planes.firstOrNull() ?: return null
            val buffer = yPlane.buffer
            val data = ByteArray(buffer.remaining())
            buffer.get(data)

            val width = image.width
            val height = image.height
            val rowStride = yPlane.rowStride

            val source = PlanarYUVLuminanceSource(
                data,
                rowStride,
                height,
                0,
                0,
                minOf(width, rowStride),
                height,
                false
            )
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            reader.decodeWithState(bitmap)?.text
        } catch (_: Exception) {
            null
        } finally {
            reader.reset()
        }
    }
}
