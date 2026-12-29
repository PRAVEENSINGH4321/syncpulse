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
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * 100% offline QR code encoder and CameraX frame decoder backed by pure-Java ZXing core.
 * - Uses pure black-on-white high-contrast QR codes for fast outdoor & screen-to-screen scans.
 * - Properly compacts strided Y-planes row-by-row so Samsung/Xiaomi/OnePlus cameras never fail.
 * - Falls back from HybridBinarizer to GlobalHistogramBinarizer for backlit OLED screens.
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
        sizePx: Int = 640,
        darkColor: Int = Color.BLACK,
        lightColor: Int = Color.WHITE
    ): Bitmap {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 3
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
     * Caller must close imageProxy after this returns.
     */
    fun decodeQrFromImage(image: ImageProxy): String? {
        val reader = readerThreadLocal.get() ?: return null
        return try {
            val yPlane = image.planes.firstOrNull() ?: return null
            val width = image.width
            val height = image.height
            if (width <= 0 || height <= 0) return null

            val tightY = extractTightYPlane(
                buffer = yPlane.buffer,
                width = width,
                height = height,
                rowStride = yPlane.rowStride,
                pixelStride = yPlane.pixelStride
            ) ?: return null

            val source = PlanarYUVLuminanceSource(
                tightY,
                width,
                height,
                0,
                0,
                width,
                height,
                false
            )

            // 1) HybridBinarizer handles uneven lighting outdoors
            try {
                val res = reader.decodeWithState(BinaryBitmap(HybridBinarizer(source)))
                if (!res?.text.isNullOrBlank()) return res.text
            } catch (_: Exception) {
            } finally {
                reader.reset()
            }

            // 2) GlobalHistogramBinarizer handles bright OLED phone screens with glare much better
            try {
                val res = reader.decodeWithState(BinaryBitmap(GlobalHistogramBinarizer(source)))
                if (!res?.text.isNullOrBlank()) return res.text
            } catch (_: Exception) {
            } finally {
                reader.reset()
            }
            null
        } catch (_: Exception) {
            null
        } finally {
            reader.reset()
        }
    }

    private fun extractTightYPlane(
        buffer: java.nio.ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int
    ): ByteArray? {
        val ro = buffer.duplicate()
        ro.rewind()
        val remaining = ro.remaining()

        // Fast path: tightly packed single-byte Y-plane
        if (pixelStride == 1 && rowStride == width && remaining >= width * height) {
            val out = ByteArray(width * height)
            ro.get(out, 0, width * height)
            return out
        }

        // General path: copy row-by-row safely (handles missing trailing stride padding on final row)
        val out = ByteArray(width * height)
        for (row in 0 until height) {
            val rowStart = row * rowStride
            if (rowStart >= remaining) return null
            if (pixelStride == 1) {
                val available = minOf(width, remaining - rowStart)
                ro.position(rowStart)
                ro.get(out, row * width, available)
            } else {
                for (col in 0 until width) {
                    val idx = rowStart + col * pixelStride
                    if (idx >= remaining) break
                    out[row * width + col] = ro.get(idx)
                }
            }
        }
        return out
    }
}
