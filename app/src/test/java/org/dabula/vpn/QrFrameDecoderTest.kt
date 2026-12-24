package org.dabula.vpn

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.dabula.vpn.ui.QrFrameDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrFrameDecoderTest {

    private fun buildDensePayload(length: Int = 1420): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val sb = StringBuilder(length)
        sb.append("dabula1:")
        var i = 0
        while (sb.length < length) {
            sb.append(alphabet[(i * 17 + 5) % alphabet.length])
            i++
        }
        return sb.toString()
    }

    private fun encodeDenseQrMatrix(payload: String): BitMatrix {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 4
        )
        return QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 0, 0, hints)
    }

    private fun renderYuvFrame(
        matrix: BitMatrix,
        frameWidth: Int,
        frameHeight: Int,
        rowStride: Int = frameWidth,
        offsetX: Int? = null,
        offsetY: Int? = null,
        moduleScale: Int = 5,
        darkLuma: Int = 16,
        lightLuma: Int = 240,
        truncateLastRowPadding: Boolean = false
    ): ByteArray {
        val qrSize = matrix.width * moduleScale
        val startX = offsetX ?: ((frameWidth - qrSize) / 2)
        val startY = offsetY ?: ((frameHeight - qrSize) / 2)

        val totalSize = if (truncateLastRowPadding) {
            (frameHeight - 1) * rowStride + frameWidth
        } else {
            frameHeight * rowStride
        }
        val yData = ByteArray(totalSize) { lightLuma.toByte() }

        // Fill stride padding gaps with noisy non-uniform bytes to ensure rowStride is respected.
        if (rowStride > frameWidth) {
            for (y in 0 until frameHeight - 1) {
                val padStart = y * rowStride + frameWidth
                for (p in frameWidth until rowStride) {
                    yData[padStart + (p - frameWidth)] = ((y + p) and 0xFF).toByte()
                }
            }
        }

        for (my in 0 until matrix.height) {
            for (mx in 0 until matrix.width) {
                val luma = if (matrix.get(mx, my)) darkLuma.toByte() else lightLuma.toByte()
                val basePy = startY + my * moduleScale
                val basePx = startX + mx * moduleScale
                for (dy in 0 until moduleScale) {
                    val py = basePy + dy
                    if (py !in 0 until frameHeight) continue
                    val rowBase = py * rowStride
                    for (dx in 0 until moduleScale) {
                        val px = basePx + dx
                        if (px in 0 until frameWidth) {
                            yData[rowBase + px] = luma
                        }
                    }
                }
            }
        }
        return yData
    }

    private fun renderRgbaFrame(
        matrix: BitMatrix,
        frameWidth: Int,
        frameHeight: Int,
        offsetX: Int? = null,
        offsetY: Int? = null,
        moduleScale: Int = 5,
        darkLuma: Int = 16,
        lightLuma: Int = 240,
        addUiBorders: Boolean = false
    ): IntArray {
        val bgRgb = (0xFF shl 24) or (lightLuma shl 16) or (lightLuma shl 8) or lightLuma
        val fgRgb = (0xFF shl 24) or (darkLuma shl 16) or (darkLuma shl 8) or darkLuma
        val pixels = IntArray(frameWidth * frameHeight) { bgRgb }

        if (addUiBorders) {
            val barColor = 0xFF1E293B.toInt()
            for (y in 0 until 80) {
                val rowBase = y * frameWidth
                for (x in 0 until frameWidth) {
                    pixels[rowBase + x] = barColor
                }
            }
            for (y in (frameHeight - 100) until frameHeight) {
                val rowBase = y * frameWidth
                for (x in 0 until frameWidth) {
                    pixels[rowBase + x] = barColor
                }
            }
        }

        val qrSize = matrix.width * moduleScale
        val startX = offsetX ?: ((frameWidth - qrSize) / 2)
        val startY = offsetY ?: ((frameHeight - qrSize) / 2)

        for (my in 0 until matrix.height) {
            for (mx in 0 until matrix.width) {
                val color = if (matrix.get(mx, my)) fgRgb else bgRgb
                val basePy = startY + my * moduleScale
                val basePx = startX + mx * moduleScale
                for (dy in 0 until moduleScale) {
                    val py = basePy + dy
                    if (py !in 0 until frameHeight) continue
                    val rowBase = py * frameWidth
                    for (dx in 0 until moduleScale) {
                        val px = basePx + dx
                        if (px in 0 until frameWidth) {
                            pixels[rowBase + px] = color
                        }
                    }
                }
            }
        }
        return pixels
    }

    @Test
    fun densePayloadProducesHighVersionMatrix() {
        val payload = buildDensePayload(1420)
        val matrix = encodeDenseQrMatrix(payload)
        // Version 25 is 117x117 modules; with 2-module quiet zone => >= 121px wide.
        assertTrue("Expected high-version dense QR, got width=${matrix.width}", matrix.width >= 121)
    }

    @Test
    fun decodesDenseCleanCenteredYuvFrame() {
        val payload = buildDensePayload(1420)
        val matrix = encodeDenseQrMatrix(payload)
        val yData = renderYuvFrame(matrix, frameWidth = 1920, frameHeight = 1080, moduleScale = 5)

        val decoded = QrFrameDecoder.decodeYuvLuminance(
            yData = yData,
            rowStride = 1920,
            width = 1920,
            height = 1080,
            frameIndex = 1
        )
        assertEquals(payload, decoded)
    }

    @Test
    fun decodesDenseLowContrastYuvFrame() {
        val payload = buildDensePayload(1350)
        val matrix = encodeDenseQrMatrix(payload)
        val yData = renderYuvFrame(
            matrix = matrix,
            frameWidth = 1920,
            frameHeight = 1080,
            moduleScale = 5,
            darkLuma = 85,
            lightLuma = 165
        )

        val decoded = QrFrameDecoder.decodeYuvLuminance(
            yData = yData,
            rowStride = 1920,
            width = 1920,
            height = 1080,
            frameIndex = 1
        )
        assertEquals(payload, decoded)
    }

    @Test
    fun decodesDenseInvertedYuvFrame() {
        val payload = buildDensePayload(1500)
        val matrix = encodeDenseQrMatrix(payload)
        val yData = renderYuvFrame(
            matrix = matrix,
            frameWidth = 1920,
            frameHeight = 1080,
            moduleScale = 5,
            darkLuma = 238,
            lightLuma = 18
        )

        val decodedOdd = QrFrameDecoder.decodeYuvLuminance(
            yData = yData,
            rowStride = 1920,
            width = 1920,
            height = 1080,
            frameIndex = 1
        )
        assertEquals(payload, decodedOdd)
    }

    @Test
    fun decodesDenseOffCenterYuvFrameOnAlternatingFullFramePass() {
        val payload = buildDensePayload(1280)
        val matrix = encodeDenseQrMatrix(payload)
        // Place completely outside the center 75% square (which starts at x=555 for 1920x1080).
        val yData = renderYuvFrame(
            matrix = matrix,
            frameWidth = 1920,
            frameHeight = 1080,
            offsetX = 40,
            offsetY = 40,
            moduleScale = 4
        )

        val skippedOnOddFrame = QrFrameDecoder.decodeYuvLuminance(
            yData = yData,
            rowStride = 1920,
            width = 1920,
            height = 1080,
            frameIndex = 1
        )
        assertNull(skippedOnOddFrame)

        val decodedOnEvenFrame = QrFrameDecoder.decodeYuvLuminance(
            yData = yData,
            rowStride = 1920,
            width = 1920,
            height = 1080,
            frameIndex = 0
        )
        assertEquals(payload, decodedOnEvenFrame)
    }

    @Test
    fun decodesDensePaddedRowStrideYuvFrameWithTruncatedLastRow() {
        val payload = buildDensePayload(1480)
        val matrix = encodeDenseQrMatrix(payload)
        val yData = renderYuvFrame(
            matrix = matrix,
            frameWidth = 1920,
            frameHeight = 1080,
            rowStride = 2048,
            moduleScale = 5,
            truncateLastRowPadding = true
        )

        val decoded = QrFrameDecoder.decodeYuvLuminance(
            yData = yData,
            rowStride = 2048,
            width = 1920,
            height = 1080,
            frameIndex = 0
        )
        assertEquals(payload, decoded)
    }

    @Test
    fun decodesDenseRgbaCleanLowContrastInvertedAndScreenshot() {
        val payload = buildDensePayload(1550)
        val matrix = encodeDenseQrMatrix(payload)

        val cleanPixels = renderRgbaFrame(matrix, 1080, 1080, moduleScale = 5)
        assertEquals(payload, QrFrameDecoder.decodeRgbaPixels(cleanPixels, 1080, 1080))

        val lowContrastPixels = renderRgbaFrame(
            matrix,
            1080,
            1080,
            moduleScale = 5,
            darkLuma = 90,
            lightLuma = 160
        )
        assertEquals(payload, QrFrameDecoder.decodeRgbaPixels(lowContrastPixels, 1080, 1080))

        val invertedPixels = renderRgbaFrame(
            matrix,
            1080,
            1080,
            moduleScale = 5,
            darkLuma = 242,
            lightLuma = 16
        )
        assertEquals(payload, QrFrameDecoder.decodeRgbaPixels(invertedPixels, 1080, 1080))

        val screenshotPixels = renderRgbaFrame(
            matrix,
            1080,
            1920,
            offsetX = 180,
            offsetY = 520,
            moduleScale = 5,
            addUiBorders = true
        )
        assertEquals(payload, QrFrameDecoder.decodeRgbaPixels(screenshotPixels, 1080, 1920))
    }
}
