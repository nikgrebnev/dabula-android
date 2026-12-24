package org.dabula.vpn

import android.content.Intent
import org.dabula.vpn.data.DeepLinkParser
import org.dabula.vpn.data.QrPayloadMatcher
import org.dabula.vpn.ui.ProfileImportCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepLinkParserTest {

    private val samplePayload = "dabula1:SGVsbG9Xb3JsZF8xMjM0NTY3ODkwLWFiY194eXo"

    @Test
    fun parsesImportAndEnrollDeepLinks() {
        assertEquals(
            samplePayload,
            DeepLinkParser.parseUri("dabula://import?p=$samplePayload")
        )
        assertEquals(
            samplePayload,
            DeepLinkParser.parseUri("dabula://enroll?p=$samplePayload")
        )
        assertEquals(
            samplePayload,
            DeepLinkParser.parseUri("dabula://import?foo=bar&payload=$samplePayload")
        )
        assertEquals(
            samplePayload,
            DeepLinkParser.parseUri("DABULA://IMPORT?p=$samplePayload")
        )
        assertEquals(
            samplePayload,
            DeepLinkParser.parseUri("dabula:$samplePayload")
        )
    }

    @Test
    fun parsesUrlEncodedPayloadsWithPlusAndPercent20AndPercent3A() {
        val encodedColon = "dabula1%3ASGVsbG9Xb3JsZF8xMjM0NTY3ODkwLWFiY194eXo"
        assertEquals(
            samplePayload,
            DeepLinkParser.parseUri("dabula://import?p=$encodedColon")
        )
        assertEquals(
            samplePayload,
            DeepLinkParser.parseUri("dabula://enroll?p=+$encodedColon%20")
        )
        assertEquals(
            samplePayload,
            DeepLinkParser.parseUri("dabula://import?p=%20$encodedColon+")
        )
    }

    @Test
    fun parsesActionSendTextWithSurroundingWordsAndLinks() {
        val sharedWithToken =
            "Here is your VPN access profile:\n$samplePayload\nTap to import in Dabula."
        assertEquals(samplePayload, DeepLinkParser.parseSharedText(sharedWithToken))

        val sharedWithPunctuation = "Import this profile ($samplePayload)."
        assertEquals(samplePayload, DeepLinkParser.parseSharedText(sharedWithPunctuation))

        val sharedWithDeepLink =
            "Connect to our mesh: dabula://import?p=dabula1%3ASGVsbG9Xb3JsZF8xMjM0NTY3ODkwLWFiY194eXo!"
        assertEquals(samplePayload, DeepLinkParser.parseSharedText(sharedWithDeepLink))
    }

    @Test
    fun parsesBarePayload() {
        assertEquals(samplePayload, DeepLinkParser.parse(samplePayload))
        assertEquals(samplePayload, DeepLinkParser.parse("  $samplePayload\n"))
    }

    @Test
    fun rejectsInvalidSchemesHostsGarbageAndOversizedInputs() {
        assertNull(DeepLinkParser.parse(null))
        assertNull(DeepLinkParser.parse(""))
        assertNull(DeepLinkParser.parse("   "))
        assertNull(DeepLinkParser.parse("random text without token"))
        assertNull(DeepLinkParser.parse("dabula1:"))
        assertNull(DeepLinkParser.parse("dabula1:bad+char/here"))

        // Invalid schemes (including when carrying a dabula1: token in query)
        assertNull(DeepLinkParser.parseUri("https://example.com/import?p=$samplePayload"))
        assertNull(DeepLinkParser.parseUri("http://import?p=$samplePayload"))
        assertNull(DeepLinkParser.parse("https://example.com/?p=$samplePayload"))
        assertNull(DeepLinkParser.parse("Check https://example.com/?p=$samplePayload please"))
        assertNull(DeepLinkParser.parse("ftp://import?p=$samplePayload"))

        // Unsupported host
        assertNull(DeepLinkParser.parseUri("dabula://settings?p=$samplePayload"))

        // Malformed percent encoding
        assertNull(DeepLinkParser.parseUri("dabula://import?p=dabula1%ZZabc"))

        // Token corrupted by inline unsupported char
        assertNull(DeepLinkParser.parseSharedText("Key: dabula1:abc\$def"))

        // Oversized input & oversized token
        val oversizedRaw = "a".repeat(DeepLinkParser.MAX_RAW_INPUT_LENGTH + 1)
        assertNull(DeepLinkParser.parse(oversizedRaw))

        val oversizedToken = "dabula1:" + "A".repeat(QrPayloadMatcher.MAX_QR_LEN)
        assertNull(DeepLinkParser.parse(oversizedToken))
        assertNull(DeepLinkParser.parseUri("dabula://import?p=$oversizedToken"))
    }

    @Test
    fun ignoresIntentsLaunchedFromHistory() {
        assertTrue(
            ProfileImportCoordinator.shouldIgnoreIntentFlags(
                Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
            )
        )
        assertTrue(
            ProfileImportCoordinator.shouldIgnoreIntentFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
            )
        )
        assertFalse(ProfileImportCoordinator.shouldIgnoreIntentFlags(0))
        assertFalse(ProfileImportCoordinator.shouldIgnoreIntentFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
