package org.dabula.vpn

import org.dabula.vpn.model.DomainRouteMerger
import org.dabula.vpn.model.DomainRouteRule
import org.dabula.vpn.model.DomainRouteValidator
import org.dabula.vpn.model.NetworkSyncConfig
import org.dabula.vpn.model.SyncConfigValidator
import org.dabula.vpn.model.SyncJsonParser
import org.dabula.vpn.model.SyncStatusFormatter
import org.dabula.vpn.model.SyncedExitGroupPreset
import org.dabula.vpn.vpn.SplitTunnelConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class SyncAndDomainRoutesTest {

    @Test
    fun buildTunAddressPlanUsesMeshDnsWhenEnabledAndLeavesDefaultUnchanged() {
        val defaultPlan = SplitTunnelConfig.buildTunAddressPlan("10.99.0.42", meshDnsEnabled = false)
        assertEquals(listOf("1.1.1.1", "8.8.8.8"), defaultPlan.dnsServers)
        assertEquals(listOf("0.0.0.0" to 0, "::" to 0), defaultPlan.routes)

        val meshPlan = SplitTunnelConfig.buildTunAddressPlan("10.99.0.42", meshDnsEnabled = true)
        assertEquals(listOf(SplitTunnelConfig.MESH_DNS_SERVER_IP), meshPlan.dnsServers)
        assertEquals("100.64.250.53", SplitTunnelConfig.MESH_DNS_SERVER_IP)
        assertEquals(listOf("0.0.0.0" to 0, "::" to 0), meshPlan.routes)
    }

    @Test
    fun domainRouteValidatorAcceptsWildcardsIpsAndRejectsInvalidInputs() {
        assertTrue(DomainRouteValidator.isValidPattern("example.org"))
        assertTrue(DomainRouteValidator.isValidPattern("*.example.org"))
        assertTrue(DomainRouteValidator.isValidPattern("app.mesh"))
        assertTrue(DomainRouteValidator.isValidPattern("*.mesh"))
        assertTrue(DomainRouteValidator.isValidPattern("  API.Example.ORG. "))

        assertFalse(DomainRouteValidator.isValidPattern(""))
        assertFalse(DomainRouteValidator.isValidPattern("   "))
        assertFalse(DomainRouteValidator.isValidPattern("https://example.org"))
        assertFalse(DomainRouteValidator.isValidPattern("example.org/path"))
        assertFalse(DomainRouteValidator.isValidPattern("example.org:443"))
        assertFalse(DomainRouteValidator.isValidPattern("foo.*.example.org"))
        assertFalse(DomainRouteValidator.isValidPattern("-bad.example.org"))

        assertTrue(DomainRouteValidator.isValidIpAddress("10.100.0.3"))
        assertTrue(DomainRouteValidator.isValidIpAddress("fd00::1"))
        assertFalse(DomainRouteValidator.isValidIpAddress("example.org"))
        assertFalse(DomainRouteValidator.isValidIpAddress("10.100.0.3/32"))
        assertFalse(DomainRouteValidator.isValidIpAddress(""))
    }

    @Test
    fun domainRouteMergerEmitsGoWireActionsNeverProxyAndLocalOverridesSynced() {
        val synced = listOf(
            DomainRouteRule(
                pattern = "Example.org",
                exitGroup = "eu_fast",
                action = "",
                synced = true
            ),
            DomainRouteRule(
                pattern = "*.internal.mesh",
                action = "direct",
                synced = true
            )
        )
        val local = listOf(
            DomainRouteRule(
                pattern = "example.org",
                exitIp = "10.100.0.5",
                action = "",
                synced = false
            ),
            DomainRouteRule(
                pattern = "*.cdn.example.net",
                action = "direct",
                synced = false
            )
        )

        val merged = DomainRouteMerger.mergeForCore(synced, local)
        assertEquals(3, merged.size)
        assertEquals("example.org", merged[0].pattern)
        assertEquals("10.100.0.5", merged[0].exitIp)
        assertEquals("", merged[0].exitGroup)
        assertFalse(merged[0].synced)

        val coreArr = JSONArray(DomainRouteMerger.toCoreJson(synced, local))
        assertEquals(3, coreArr.length())
        val first = coreArr.getJSONObject(0)
        assertEquals("example.org", first.getString("pattern"))
        assertEquals("10.100.0.5", first.getString("exit_ip"))
        assertEquals("", first.getString("exit_group"))
        assertEquals("", first.getString("action"))
        assertFalse(first.has("synced"))

        val second = coreArr.getJSONObject(1)
        assertEquals("direct", second.getString("action"))
    }

    @Test
    fun networkSyncConfigToConfigureJsonIncludesEnabledTrueAndExitGroupsCoreMapJson() {
        val validKey = Base64.getEncoder().encodeToString(ByteArray(32) { 7 })
        assertTrue(SyncConfigValidator.isValidControlPlaneUrl("https://cp.example.org"))
        assertFalse(SyncConfigValidator.isValidControlPlaneUrl("ftp://cp.example.org"))
        assertTrue(SyncConfigValidator.isValidEd25519PublicKeyBase64(validKey))
        assertFalse(SyncConfigValidator.isValidEd25519PublicKeyBase64("not-base64"))
        assertFalse(SyncConfigValidator.isValidEd25519PublicKeyBase64(Base64.getEncoder().encodeToString(ByteArray(16))))

        val cfg = NetworkSyncConfig(
            controlPlaneUrl = "https://cp.example.org",
            controlPlanePublicKey = validKey,
            cpNetworkId = "net-abc",
            cpNodeId = "node-1"
        )
        val obj = JSONObject(
            cfg.toConfigureJson(
                autoApply = true,
                stateDir = "/data/sync/net-1",
                qrPayload = "dabula1:test",
                binaryVersion = "0.2.1"
            )
        )
        assertTrue(obj.getBoolean("enabled"))
        assertEquals("https://cp.example.org", obj.getString("control_plane_url"))
        assertEquals(validKey, obj.getString("control_plane_public_key"))
        assertEquals("net-abc", obj.getString("network_id"))
        assertEquals("node-1", obj.getString("node_id"))
        assertTrue(obj.getBoolean("auto_apply"))

        val mapJson = SyncedExitGroupPreset.toCoreMapJson(
            listOf(
                SyncedExitGroupPreset("eu_fast", "EU Fast", listOf("10.100.0.3", "10.100.0.4")),
                SyncedExitGroupPreset("backup", "Backup", listOf("10.100.0.5"))
            )
        )
        val mapObj = JSONObject(mapJson)
        assertEquals(2, mapObj.length())
        assertEquals("10.100.0.3", mapObj.getJSONArray("eu_fast").getString(0))
        assertEquals("10.100.0.4", mapObj.getJSONArray("eu_fast").getString(1))
        assertEquals("10.100.0.5", mapObj.getJSONArray("backup").getString(0))
    }

    @Test
    fun syncJsonParserParsesExactGoSyncBridgeBundleSummaryAndSyncStatus() {
        val goBundleJson = """
            {
              "rev": 14,
              "default_exit_group": "eu_fast",
              "dns_host_count": 7,
              "restart_recommended": false,
              "exit_groups": {
                "eu_fast": {"label": "EU Fast", "exits": ["10.100.0.3", "10.100.0.4"]},
                "backup": {"label": "Backup", "exits": ["10.100.0.5"]}
              },
              "exits": ["10.100.0.3", "10.100.0.4", "10.100.0.5"],
              "domain_routes": [
                {"pattern": "*.example.org", "exit_group": "eu_fast", "action": ""},
                {"pattern": "direct.example.org", "action": "direct"}
              ]
            }
        """.trimIndent()

        val bundle = SyncJsonParser.parseBundleSummary(goBundleJson)
        assertNotNull(bundle)
        assertEquals(14L, bundle!!.rev)
        assertEquals("eu_fast", bundle.defaultExitGroup)
        assertEquals(7, bundle.dnsHostCount)
        assertEquals(2, bundle.exitGroups.size)
        val euFast = bundle.exitGroups.first { it.id == "eu_fast" }
        assertEquals("EU Fast", euFast.label)
        assertEquals(listOf("10.100.0.3", "10.100.0.4"), euFast.exits)
        assertEquals(listOf("10.100.0.3", "10.100.0.4", "10.100.0.5"), bundle.exits.map { it.ip })
        assertEquals(2, bundle.domainRoutes.size)
        assertTrue(bundle.domainRoutes[0].synced)

        val goStatusJson = """
            {
              "enabled": true,
              "running": true,
              "revoked": false,
              "current_rev": 14,
              "last_good_rev": 13,
              "pending_approval": true,
              "pending_rev": 15,
              "cert_not_after_epoch": 1798761600,
              "last_ack_epoch": 1767225600,
              "default_exit_group": "eu_fast",
              "last_rollback_reason": "probe_timeout",
              "last_error": ""
            }
        """.trimIndent()

        val status = SyncJsonParser.parseSyncStatus("net-1", goStatusJson)
        assertNotNull(status)
        assertTrue(status!!.enabled)
        assertTrue(status.running)
        assertFalse(status.revoked)
        assertEquals(14L, status.currentRev)
        assertEquals(13L, status.lastGoodRev)
        assertTrue(status.pendingApproval)
        assertEquals(15L, status.pendingRev)
        assertEquals(1798761600L, status.certNotAfterEpochSec)
        assertEquals(1767225600L, status.lastAckEpochSec)
        assertEquals("eu_fast", status.defaultExitGroup)
        assertEquals("probe_timeout", status.lastRollbackReason)

        assertNull(SyncJsonParser.parseBundleSummary("{bad json"))
        assertNull(SyncJsonParser.parseSyncStatus("net-1", "not-json"))
        assertNull(SyncJsonParser.parseSyncStatus("net-1", null))
    }

    @Test
    fun syncStatusFormatterFormatsUtcDateAndHandlesZero() {
        assertEquals("", SyncStatusFormatter.formatCertDate(0L))
        assertEquals("", SyncStatusFormatter.formatCertDate(-5L))
        assertEquals("2027-01-01", SyncStatusFormatter.formatCertDate(1798761600L))
    }
}
