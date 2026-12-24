package org.dabula.vpn.data

import org.dabula.vpn.model.ProfileSummary
import org.dabula.vpn.model.StoredNetworkProfile
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.DataFormatException
import java.util.zip.Inflater

object QrPayloadMatcher {
    const val QR_PREFIX = "dabula1:"
    const val MAX_QR_LEN = 128 * 1024
    const val MAX_DECOMPRESSED_BYTES = 64 * 1024
    const val TAG_ROOT_CA_CERT = 0x04
    const val TAG_ISSUER_CERT = 0x05

    private const val MAX_VARINT_BYTES = 10

    fun extractCaFingerprint(rawQr: String): String? {
        val trimmed = rawQr.trim()
        if (!trimmed.startsWith(QR_PREFIX) || trimmed.length > MAX_QR_LEN) {
            return null
        }
        val encoded = trimmed.substring(QR_PREFIX.length)
        if (encoded.isEmpty()) {
            return null
        }

        val compressed = try {
            Base64.getUrlDecoder().decode(encoded)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (compressed.isEmpty()) {
            return null
        }

        val payload = inflateBounded(compressed) ?: return null
        return parseAndHashCaCerts(payload)
    }

    fun findMatchingProfile(
        existing: List<StoredNetworkProfile>,
        newQr: String,
        newSummary: ProfileSummary?,
        defaultNetworkId: String = ""
    ): StoredNetworkProfile? {
        if (existing.isEmpty()) return null

        val cleanDefaultId = defaultNetworkId.trim()
        val summaryVpnIp = newSummary?.vpnIp?.trim().orEmpty()
        val summaryName = newSummary?.name?.trim().orEmpty()

        val newFp = extractCaFingerprint(newQr)
        if (newFp != null) {
            val matches = existing.filter { extractCaFingerprint(it.qr) == newFp }
            if (matches.isEmpty()) return null
            if (matches.size == 1) return matches.first()

            return matches.maxWithOrNull(
                compareBy<StoredNetworkProfile>(
                    { summaryVpnIp.isNotEmpty() && it.vpnIp.trim() == summaryVpnIp },
                    { summaryName.isNotEmpty() && it.certName.trim() == summaryName },
                    { cleanDefaultId.isNotEmpty() && it.id == cleanDefaultId }
                )
            )
        }

        if (newSummary == null || summaryVpnIp.isEmpty()) {
            return null
        }

        val fallbackMatches = existing.filter { profile ->
            profile.vpnIp.trim() == summaryVpnIp && (
                summaryName.isEmpty() ||
                    profile.certName.trim().equals(summaryName, ignoreCase = true) ||
                    profile.name.trim().equals(summaryName, ignoreCase = true)
                )
        }
        if (fallbackMatches.isEmpty()) return null
        return fallbackMatches.firstOrNull { cleanDefaultId.isNotEmpty() && it.id == cleanDefaultId }
            ?: fallbackMatches.first()
    }

    private fun inflateBounded(compressed: ByteArray): ByteArray? {
        val inflater = Inflater(true)
        try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            var total = 0
            while (!inflater.finished()) {
                val read = inflater.inflate(buffer)
                if (read == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) {
                        return null
                    }
                    return null
                }
                total += read
                if (total > MAX_DECOMPRESSED_BYTES) {
                    return null
                }
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        } catch (_: DataFormatException) {
            return null
        } finally {
            inflater.end()
        }
    }

    private fun parseAndHashCaCerts(payload: ByteArray): String? {
        var offset = 0
        var rootBytes: ByteArray? = null
        var issuerBytes: ByteArray? = null

        while (offset < payload.size) {
            val tag = payload[offset].toInt() and 0xFF
            offset++

            var length = 0L
            var shift = 0
            var varintBytes = 0
            var terminated = false
            while (offset < payload.size) {
                val b = payload[offset].toInt() and 0xFF
                offset++
                varintBytes++
                if (varintBytes > MAX_VARINT_BYTES) {
                    return null
                }
                if (shift < 63) {
                    length = length or ((b and 0x7F).toLong() shl shift)
                } else if ((b and 0x7F) != 0) {
                    return null
                }
                if ((b and 0x80) == 0) {
                    terminated = true
                    break
                }
                shift += 7
            }
            if (!terminated) {
                return null
            }

            val remaining = (payload.size - offset).toLong()
            if (length < 0L || length > remaining) {
                return null
            }
            val valueLen = length.toInt()
            if (tag == TAG_ROOT_CA_CERT) {
                rootBytes = payload.copyOfRange(offset, offset + valueLen)
            } else if (tag == TAG_ISSUER_CERT) {
                issuerBytes = payload.copyOfRange(offset, offset + valueLen)
            }
            offset += valueLen
        }

        val root = rootBytes ?: ByteArray(0)
        val issuer = issuerBytes ?: ByteArray(0)
        if (root.isEmpty() && issuer.isEmpty()) {
            return null
        }

        val digest = MessageDigest.getInstance("SHA-256")
        updateIntBigEndian(digest, root.size)
        digest.update(root)
        updateIntBigEndian(digest, issuer.size)
        digest.update(issuer)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun updateIntBigEndian(digest: MessageDigest, value: Int) {
        digest.update((value ushr 24).toByte())
        digest.update((value ushr 16).toByte())
        digest.update((value ushr 8).toByte())
        digest.update(value.toByte())
    }
}
