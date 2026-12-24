package org.dabula.vpn

import org.dabula.vpn.model.NodeStatusSnapshot
import org.dabula.vpn.model.ProfileSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileSummaryTest {

    @Test
    fun parsesInspectQrMetadataJson() {
        val rawJson = """
            {
              "version": 1,
              "name": "pixel-phone-1",
              "vpn_ip": "10.99.0.42",
              "issuer": "gateway-01",
              "not_before": 1700000000,
              "not_after": 1731536000,
              "lighthouses": ["10.99.0.1", "10.99.0.2"],
              "exits": [
                {"ip": "10.99.0.10", "name": "exit-eu-1"},
                {"ip": "10.99.0.11", "name": "exit-us-1"}
              ]
            }
        """.trimIndent()

        val summary = ProfileSummary.fromJson(rawJson)

        assertEquals(1, summary.version)
        assertEquals("pixel-phone-1", summary.name)
        assertEquals("10.99.0.42", summary.vpnIp)
        assertEquals("gateway-01", summary.issuer)
        assertEquals(1700000000L, summary.notBefore)
        assertEquals(1731536000L, summary.notAfter)
        assertEquals(listOf("10.99.0.1", "10.99.0.2"), summary.lighthouses)
        assertEquals(2, summary.exits.size)
        assertEquals("exit-eu-1 (10.99.0.10)", summary.exits[0].displayLabel())
        assertEquals("exit-us-1 (10.99.0.11)", summary.exits[1].displayLabel())
    }

    @Test
    fun parsesLiveNodeStatusSnapshot() {
        val rawJson = """
            {
              "running": true,
              "vpn_ip": "10.99.0.42",
              "active_exit": "10.99.0.10",
              "panel_listen": "127.0.0.1:4288",
              "status_listen": "127.0.0.1:4280",
              "exits": [
                {"ip": "10.99.0.10", "name": "exit-eu-1", "healthy": true, "rtt_ms": 18.5, "selected": true},
                {"ip": "10.99.0.11", "name": "exit-us-1", "healthy": false, "rtt_ms": 0.0, "selected": false}
              ]
            }
        """.trimIndent()

        val snap = NodeStatusSnapshot.fromJson(rawJson)

        assertTrue(snap.running)
        assertEquals("10.99.0.42", snap.vpnIp)
        assertEquals("10.99.0.10", snap.activeExit)
        assertEquals("http://127.0.0.1:4288", snap.panelUrl)
        assertEquals("http://127.0.0.1:4280/map", snap.mapUrl)
        assertEquals(2, snap.exits.size)
        assertTrue(snap.exits[0].healthy)
        assertTrue(snap.exits[0].selected)
        assertFalse(snap.exits[1].healthy)
        assertFalse(snap.exits[1].selected)
    }
}
