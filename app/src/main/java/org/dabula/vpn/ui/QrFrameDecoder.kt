package org.dabula.vpn.ui

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/**
 * Pure-JVM ZXing QR frame decoder tuned for dense high-version provisioning QR codes.
 *
 * Uses [QRCodeReader] directly with multi-pass center-crop + alternating full-frame decoding,
 * pairing [HybridBinarizer] (sharp contrast / uneven lighting) with [GlobalHistogramBinarizer]
 * (backlit monitors / LCD moire) and explicit inverted luminance fallback.
 */
object QrFrameDecoder {

    private val DECODE_HINTS: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.ALSO_INVERTED to true,
        DecodeHintType.CHARACTER_SET to "UTF-8"
    )

    private val readerThreadLocal: ThreadLocal<QRCodeReader> = ThreadLocal.withInitial {
        QRCodeReader()
    }

    /**
     * Decodes a QR code from an 8-bit Y-plane luminance buffer.
     *
     * Pass ordering (short-circuits on first match):
     * 1. Center square crop (~75% of min(width, height)) with [HybridBinarizer]
     * 2. Center square crop with [GlobalHistogramBinarizer]
     * 3. On alternating frames (`frameIndex % 2 == 0`): full frame with [HybridBinarizer],
     *    then full frame with [GlobalHistogramBinarizer]
     * 4. Inverted fallback on center crop (and full frame on alternating frames)
     */
    fun decodeYuvLuminance(
        yData: ByteArray,
        rowStride: Int,
        width: Int,
        height: Int,
        frameIndex: Int = 0
    ): String? {
        if (width <= 0 || height <= 0 || rowStride < width) return null
        val minRequiredBytes = (height.toLong() - 1L) * rowStride.toLong() + width.toLong()
        if (yData.size.toLong() < minRequiredBytes) return null

        val fullSource = PlanarYUVLuminanceSource(
            yData,
            rowStride,
            height,
            0,
            0,
            width,
            height,
            false
        )
        val reader = readerThreadLocal.get() ?: QRCodeReader()

        val cropSize = ((minOf(width, height) * 3) / 4).coerceAtLeast(1)
        val centerSource = if (cropSize < width || cropSize < height) {
            val cropLeft = (width - cropSize) / 2
            val cropTop = (height - cropSize) / 2
            fullSource.crop(cropLeft, cropTop, cropSize, cropSize)
        } else {
            fullSource
        }

        tryDecode(reader, centerSource, useGlobalHistogram = false)?.let { return it }
        tryDecode(reader, centerSource, useGlobalHistogram = true)?.let { return it }

        val fullFramePass = (frameIndex and 1) == 0
        if (fullFramePass && centerSource !== fullSource) {
            tryDecode(reader, fullSource, useGlobalHistogram = false)?.let { return it }
            tryDecode(reader, fullSource, useGlobalHistogram = true)?.let { return it }
        }

        val invertedCenter = centerSource.invert()
        tryDecode(reader, invertedCenter, useGlobalHistogram = false)?.let { return it }
        tryDecode(reader, invertedCenter, useGlobalHistogram = true)?.let { return it }

        if (fullFramePass && centerSource !== fullSource) {
            val invertedFull = fullSource.invert()
            tryDecode(reader, invertedFull, useGlobalHistogram = false)?.let { return it }
            tryDecode(reader, invertedFull, useGlobalHistogram = true)?.let { return it }
        }

        return null
    }

    /**
     * Decodes a QR code from ARGB/RGBA `IntArray` pixel data (e.g. gallery image or screenshot).
     */
    fun decodeRgbaPixels(pixels: IntArray, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0) return null
        val requiredPixels = width.toLong() * height.toLong()
        if (pixels.size.toLong() < requiredPixels) return null

        val fullSource = RGBLuminanceSource(width, height, pixels)
        val reader = readerThreadLocal.get() ?: QRCodeReader()

        tryDecode(reader, fullSource, useGlobalHistogram = false)?.let { return it }
        tryDecode(reader, fullSource, useGlobalHistogram = true)?.let { return it }

        val invertedFull = fullSource.invert()
        tryDecode(reader, invertedFull, useGlobalHistogram = false)?.let { return it }
        tryDecode(reader, invertedFull, useGlobalHistogram = true)?.let { return it }

        val cropSize = ((minOf(width, height) * 3) / 4).coerceAtLeast(1)
        if (cropSize < width || cropSize < height) {
            val cropLeft = (width - cropSize) / 2
            val cropTop = (height - cropSize) / 2
            val centerSource = fullSource.crop(cropLeft, cropTop, cropSize, cropSize)
            tryDecode(reader, centerSource, useGlobalHistogram = false)?.let { return it }
            tryDecode(reader, centerSource, useGlobalHistogram = true)?.let { return it }

            val invertedCenter = centerSource.invert()
            tryDecode(reader, invertedCenter, useGlobalHistogram = false)?.let { return it }
            tryDecode(reader, invertedCenter, useGlobalHistogram = true)?.let { return it }
        }

        return null
    }

    private fun tryDecode(
        reader: QRCodeReader,
        source: LuminanceSource,
        useGlobalHistogram: Boolean
    ): String? {
        val binarizer = if (useGlobalHistogram) {
            GlobalHistogramBinarizer(source)
        } else {
            HybridBinarizer(source)
        }
        return try {
            reader.decode(BinaryBitmap(binarizer), DECODE_HINTS).text
        } catch (_: ReaderException) {
            null
        } finally {
            reader.reset()
        }
    }
}
