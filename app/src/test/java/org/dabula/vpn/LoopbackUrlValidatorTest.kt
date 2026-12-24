package org.dabula.vpn

import org.dabula.vpn.vpn.LoopbackUrlValidator
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoopbackUrlValidatorTest {

    @Test
    fun allowsLocalPanelAndMapUrlsOnly() {
        assertTrue(LoopbackUrlValidator.isAllowedUrl("http://127.0.0.1:4288"))
        assertTrue(LoopbackUrlValidator.isAllowedUrl("http://127.0.0.1:4288/exits"))
        assertTrue(LoopbackUrlValidator.isAllowedUrl("http://127.0.0.1:4280/map"))
        assertTrue(LoopbackUrlValidator.isAllowedUrl("http://127.0.0.1:4280/status.json"))
    }

    @Test
    fun blocksExternalHostsWrongPortsAndNonHttpSchemes() {
        assertFalse(LoopbackUrlValidator.isAllowedUrl(null))
        assertFalse(LoopbackUrlValidator.isAllowedUrl(""))
        assertFalse(LoopbackUrlValidator.isAllowedUrl("https://example.com/"))
        assertFalse(LoopbackUrlValidator.isAllowedUrl("http://example.com:4288/"))
        assertFalse(LoopbackUrlValidator.isAllowedUrl("http://localhost:4288/"))
        assertFalse(LoopbackUrlValidator.isAllowedUrl("http://127.0.0.1:8080/"))
        assertFalse(LoopbackUrlValidator.isAllowedUrl("https://127.0.0.1:4288/"))
        assertFalse(LoopbackUrlValidator.isAllowedUrl("file:///android_asset/index.html"))
        assertFalse(LoopbackUrlValidator.isAllowedUrl("javascript:alert(1)"))
        assertFalse(LoopbackUrlValidator.isAllowedUrl("http://user@127.0.0.1:4288/"))
        assertFalse(LoopbackUrlValidator.isAllowedUrl("http://user:pass@127.0.0.1:4280/map"))
        assertFalse(LoopbackUrlValidator.isAllowedUrl("http://@127.0.0.1:4288/"))
    }

    @Test
    fun allowsLoopbackAndInlineDataOrBlobSubresourcesOnly() {
        assertTrue(LoopbackUrlValidator.isAllowedSubresourceUrl("http://127.0.0.1:4288/app.js"))
        assertTrue(LoopbackUrlValidator.isAllowedSubresourceUrl("data:image/png;base64,AAAA"))
        assertTrue(LoopbackUrlValidator.isAllowedSubresourceUrl("blob:http://127.0.0.1:4288/1234-5678"))
        assertFalse(LoopbackUrlValidator.isAllowedSubresourceUrl("blob:https://evil.example/1234"))
        assertFalse(LoopbackUrlValidator.isAllowedSubresourceUrl("https://cdn.example.com/app.js"))
    }
}
