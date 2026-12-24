package org.dabula.vpn

import org.dabula.vpn.data.QrPayloadMatcher
import org.dabula.vpn.model.ExitEntry
import org.dabula.vpn.model.ProfileSummary
import org.dabula.vpn.model.StoredNetworkProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.zip.Deflater

class QrPayloadMatcherTest {

    private fun encodeVarint(out: ByteArrayOutputStream, value: Int) {
        var v = value
        while (true) {
            if ((v and 0x7F.inv()) == 0) {
                out.write(v)
                return
            }
            out.write((v and 0x7F) or 0x80)
            v = v ushr 7
        }
    }

    private fun encodeSyntheticQr(
        fields: List<Pair<Int, ByteArray>>,
        prefix: String = QrPayloadMatcher.QR_PREFIX
    ): String {
        val tlv = ByteArrayOutputStream()
        for ((tag, value) in fields) {
            tlv.write(tag and 0xFF)
            encodeVarint(tlv, value.size)
            tlv.write(value)
        }
        val rawBytes = tlv.toByteArray()
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        val compressed = try {
            deflater.setInput(rawBytes)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) out.write(buf, 0, n)
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
        val b64 = Base64.getUrlEncoder().withoutPadding().encodeToString(compressed)
        return prefix + b64
    }

    private fun utf8(s: String): ByteArray = s.toByteArray(StandardCharsets.UTF_8)

    @Test
    fun extractCaFingerprintMatchesWhenLeafCertAndKeyChangeOnReissue() {
        val rootCa = utf8("ROOT-CA-PEM-HOME-MESH")
        val issuerCa = utf8("ISSUER-CA-PEM-HOME-MESH")

        val qrV1 = encodeSyntheticQr(
            listOf(
                0x01 to byteArrayOf(1),
                0x02 to utf8("LEAF-CERT-V1"),
                0x03 to utf8("LEAF-KEY-V1"),
                QrPayloadMatcher.TAG_ROOT_CA_CERT to rootCa,
                QrPayloadMatcher.TAG_ISSUER_CERT to issuerCa
            )
        )
        val qrV2Reissued = encodeSyntheticQr(
            listOf(
                0x01 to byteArrayOf(1),
                0x02 to utf8("LEAF-CERT-V2-ROTATED"),
                0x03 to utf8("LEAF-KEY-V2-ROTATED"),
                QrPayloadMatcher.TAG_ROOT_CA_CERT to rootCa,
                QrPayloadMatcher.TAG_ISSUER_CERT to issuerCa
            )
        )

        val fp1 = QrPayloadMatcher.extractCaFingerprint(qrV1)
        val fp2 = QrPayloadMatcher.extractCaFingerprint(qrV2Reissued)
        assertNotNull(fp1)
        assertEquals(64, fp1!!.length)
        assertEquals(fp1, fp2)
    }

    @Test
    fun extractCaFingerprintDiffersWhenRootCaDiffers() {
        val issuerCa = utf8("SHARED-ISSUER-CA")
        val qrNetA = encodeSyntheticQr(
            listOf(
                0x02 to utf8("LEAF-CERT-1"),
                QrPayloadMatcher.TAG_ROOT_CA_CERT to utf8("ROOT-CA-ALPHA"),
                QrPayloadMatcher.TAG_ISSUER_CERT to issuerCa
            )
        )
        val qrNetB = encodeSyntheticQr(
            listOf(
                0x02 to utf8("LEAF-CERT-1"),
                QrPayloadMatcher.TAG_ROOT_CA_CERT to utf8("ROOT-CA-BETA"),
                QrPayloadMatcher.TAG_ISSUER_CERT to issuerCa
            )
        )

        val fpA = QrPayloadMatcher.extractCaFingerprint(qrNetA)
        val fpB = QrPayloadMatcher.extractCaFingerprint(qrNetB)
        assertNotNull(fpA)
        assertNotNull(fpB)
        assertNotEquals(fpA, fpB)
    }

    @Test
    fun extractCaFingerprintRejectsMalformedAndOversizedPayloadsSafely() {
        assertNull(QrPayloadMatcher.extractCaFingerprint(""))
        assertNull(QrPayloadMatcher.extractCaFingerprint("dabula2:abc"))
        assertNull(QrPayloadMatcher.extractCaFingerprint("dabula1:"))
        assertNull(QrPayloadMatcher.extractCaFingerprint("dabula1:!!!not-base64!!!"))

        // Corrupt deflate stream
        val badDeflate = "dabula1:" + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(byteArrayOf(0x01, 0x02, 0x03, 0x04))
        assertNull(QrPayloadMatcher.extractCaFingerprint(badDeflate))

        // Truncated varint inside valid raw-deflate stream
        val truncatedVarintBytes = byteArrayOf(QrPayloadMatcher.TAG_ROOT_CA_CERT.toByte(), 0x80.toByte())
        val truncatedDeflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        val truncatedCompressed = try {
            truncatedDeflater.setInput(truncatedVarintBytes)
            truncatedDeflater.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(128)
            while (!truncatedDeflater.finished()) {
                val n = truncatedDeflater.deflate(buf)
                if (n > 0) out.write(buf, 0, n)
            }
            out.toByteArray()
        } finally {
            truncatedDeflater.end()
        }
        val truncatedQr = "dabula1:" + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(truncatedCompressed)
        assertNull(QrPayloadMatcher.extractCaFingerprint(truncatedQr))

        // Missing CA tags
        val noCaQr = encodeSyntheticQr(listOf(0x01 to byteArrayOf(1), 0x02 to utf8("LEAF-ONLY")))
        assertNull(QrPayloadMatcher.extractCaFingerprint(noCaQr))

        // Oversized compressed string (> MAX_QR_LEN)
        val hugeString = QrPayloadMatcher.QR_PREFIX + "A".repeat(QrPayloadMatcher.MAX_QR_LEN + 10)
        assertNull(QrPayloadMatcher.extractCaFingerprint(hugeString))

        // Oversized decompressed payload (> MAX_DECOMPRESSED_BYTES)
        val hugeLeaf = ByteArray(QrPayloadMatcher.MAX_DECOMPRESSED_BYTES + 1024) { 0x41 }
        val oversizedDecompressedQr = encodeSyntheticQr(
            listOf(
                0x02 to hugeLeaf,
                QrPayloadMatcher.TAG_ROOT_CA_CERT to utf8("ROOT-CA")
            )
        )
        assertNull(QrPayloadMatcher.extractCaFingerprint(oversizedDecompressedQr))
    }

    @Test
    fun findMatchingProfileMatchesReissueTieBreaksByVpnIpAndRejectsDifferentCa() {
        val caMesh = utf8("ROOT-CA-HOME-MESH")
        val caWork = utf8("ROOT-CA-WORK-MESH")
        val qrMeshPhone1V1 = encodeSyntheticQr(
            listOf(
                0x02 to utf8("PHONE1-LEAF-V1"),
                QrPayloadMatcher.TAG_ROOT_CA_CERT to caMesh
            )
        )
        val qrMeshPhone2V1 = encodeSyntheticQr(
            listOf(
                0x02 to utf8("PHONE2-LEAF-V1"),
                QrPayloadMatcher.TAG_ROOT_CA_CERT to caMesh
            )
        )
        val qrMeshPhone2Reissued = encodeSyntheticQr(
            listOf(
                0x02 to utf8("PHONE2-LEAF-V2"),
                QrPayloadMatcher.TAG_ROOT_CA_CERT to caMesh
            )
        )
        val qrDifferentCa = encodeSyntheticQr(
            listOf(
                0x02 to utf8("WORK-LEAF-V1"),
                QrPayloadMatcher.TAG_ROOT_CA_CERT to caWork
            )
        )

        val existing = listOf(
            StoredNetworkProfile(
                id = "net-1",
                name = "Home Mesh",
                qr = qrMeshPhone1V1,
                vpnIp = "10.100.0.2",
                certName = "phone-1"
            ),
            StoredNetworkProfile(
                id = "net-2",
                name = "Home Mesh Tablet",
                qr = qrMeshPhone2V1,
                vpnIp = "10.100.0.3",
                certName = "phone-2"
            )
        )

        val summaryPhone2 = ProfileSummary(
            version = 1,
            name = "phone-2",
            vpnIp = "10.100.0.3",
            issuer = "gateway-1",
            notBefore = 1700000000L,
            notAfter = 1760000000L,
            lighthouses = listOf("10.100.0.1"),
            exits = listOf(ExitEntry(ip = "10.100.0.10", name = "Exit-DE-1"))
        )

        val matched = QrPayloadMatcher.findMatchingProfile(
            existing = existing,
            newQr = qrMeshPhone2Reissued,
            newSummary = summaryPhone2,
            defaultNetworkId = "net-1"
        )
        assertNotNull(matched)
        assertEquals("net-2", matched!!.id)

        val differentSummary = ProfileSummary(
            version = 1,
            name = "phone-2",
            vpnIp = "10.100.0.3",
            issuer = "gateway-2",
            notBefore = 1700000000L,
            notAfter = 1760000000L,
            lighthouses = listOf("10.100.0.1"),
            exits = emptyList()
        )
        val noMatch = QrPayloadMatcher.findMatchingProfile(
            existing = existing,
            newQr = qrDifferentCa,
            newSummary = differentSummary,
            defaultNetworkId = "net-1"
        )
        assertNull(noMatch)
    }
}
