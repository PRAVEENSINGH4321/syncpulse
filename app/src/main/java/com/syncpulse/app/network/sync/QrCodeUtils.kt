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
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lightweight 100% offline QR code encoder and CameraX frame decoder backed by pure-Java ZXing core.
 * - Reuses a scratch Y-plane buffer per thread to avoid GC lag on phones.
 * - Runs fast decode on normal frames and enables TRY_HARDER only every 3rd frame to keep CPU cool.
 * - Falls back from HybridBinarizer to GlobalHistogramBinarizer for glowing OLED screens.
 */
object QrCodeUtils {

    private val frameCounter = AtomicInteger(0)

    private val fastReaderLocal = object : ThreadLocal<MultiFormatReader>() {
        override fun initialValue(): MultiFormatReader = MultiFormatReader().apply {
            setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))
        }
    }

    private val hardReaderLocal = object : ThreadLocal<MultiFormatReader>() {
        override fun initialValue(): MultiFormatReader = MultiFormatReader().apply {
            setHints(
                mapOf(
                    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                    DecodeHintType.TRY_HARDER to true
                )
            )
        }
    }

    private val yBufferLocal = ThreadLocal<ByteArray>()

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

    fun decodeQrFromImage(image: ImageProxy): String? {
        val useHard = (frameCounter.incrementAndGet() % 3 == 0)
        val reader = (if (useHard) hardReaderLocal.get() else fastReaderLocal.get()) ?: return null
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

            try {
                val res = reader.decodeWithState(BinaryBitmap(HybridBinarizer(source)))
                if (!res.text.isNullOrBlank()) return res.text
            } catch (_: Exception) {
            } finally {
                reader.reset()
            }

            if (useHard) {
                try {
                    val res = reader.decodeWithState(BinaryBitmap(GlobalHistogramBinarizer(source)))
                    if (!res.text.isNullOrBlank()) return res.text
                } catch (_: Exception) {
                } finally {
                    reader.reset()
                }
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
        val needed = width * height
        var out = yBufferLocal.get()
        if (out == null || out.size != needed) {
            out = ByteArray(needed)
            yBufferLocal.set(out)
        }

        val ro = buffer.duplicate()
        ro.rewind()
        val remaining = ro.remaining()

        if (pixelStride == 1 && rowStride == width && remaining >= needed) {
            ro.get(out, 0, needed)
            return out
        }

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
