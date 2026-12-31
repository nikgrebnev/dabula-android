package org.dabula.vpn

import android.content.SharedPreferences
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.model.AppNetworkRoute
import org.dabula.vpn.model.DomainRouteMerger
import org.dabula.vpn.model.DomainRouteRule
import org.dabula.vpn.model.DomainRouteValidator
import org.dabula.vpn.model.NetworkSyncConfig
import org.dabula.vpn.model.RouteSetPayloadEncoder
import org.dabula.vpn.model.StoredNetworkProfile
import org.dabula.vpn.model.SyncConfigValidator
import org.dabula.vpn.model.SyncJsonParser
import org.dabula.vpn.model.SyncStatusFormatter
import org.dabula.vpn.model.SyncedExitGroupPreset
import org.dabula.vpn.model.SyncedRouteSetRef
import org.dabula.vpn.vpn.SplitTunnelConfig
import org.dabula.vpn.vpn.VpnStateBus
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

    @Test
    fun parseRouteSetBundleSummaryStatusAndPayloadEncoders() {
        val bundleJson = """
            {
              "rev": 21,
              "default_exit_group": "",
              "default_action": "direct",
              "exit_groups": {
                "empty_grp": {"label": "Empty", "exits": []}
              },
              "exits": [],
              "domain_routes": [],
              "route_sets": [
                {
                  "name": "ru-geo",
                  "type": "geosite",
                  "action": "exit",
                  "asset": "geosite-ru",
                  "exit_group": "eu",
                  "optional": true
                }
              ]
            }
        """.trimIndent()
        val bundle = SyncJsonParser.parseBundleSummary(bundleJson)
        assertNotNull(bundle)
        assertEquals("direct", bundle!!.defaultAction)
        assertEquals(1, bundle.exitGroups.size)
        assertTrue(bundle.exitGroups[0].exits.isEmpty())
        assertEquals(1, bundle.routeSets.size)
        assertEquals("ru-geo", bundle.routeSets[0].name)
        assertEquals("geosite-ru", bundle.routeSets[0].asset)
        assertTrue(bundle.routeSets[0].optional)

        val rsStatusJson = """
            {
              "network_id": "net-1",
              "pending_sync": true,
              "direct_suppressed": true,
              "blocking_route_sets": ["ru-geo"],
              "default_action": "direct",
              "route_sets": [{"name": "ru-geo", "type": "geosite", "action": "exit", "exit_group": "eu"}],
              "manifest_rev": 9,
              "stale": true,
              "last_error": "timeout",
              "verified_assets": ["geosite-ru"]
            }
        """.trimIndent()
        val rsStatus = SyncJsonParser.parseRouteSetStatus("net-1", rsStatusJson)
        assertNotNull(rsStatus)
        assertTrue(rsStatus!!.pendingSync)
        assertTrue(rsStatus.directSuppressed)
        assertEquals(listOf("ru-geo"), rsStatus.blockingRouteSets)
        assertEquals(9L, rsStatus.manifestRev)
        assertTrue(rsStatus.stale)
        assertEquals("timeout", rsStatus.lastError)
        assertEquals(listOf("geosite-ru"), rsStatus.verifiedAssets)

        val seedWithEmptyGroups = JSONObject(
            RouteSetPayloadEncoder.toSeedJson(
                routeSets = bundle.routeSets,
                defaultAction = "direct",
                exitGroups = emptyList()
            )
        )
        assertTrue(seedWithEmptyGroups.has("exit_groups"))
        assertEquals(0, seedWithEmptyGroups.getJSONObject("exit_groups").length())

        val seedWithoutGroups = JSONObject(
            RouteSetPayloadEncoder.toSeedJson(
                routeSets = emptyList(),
                defaultAction = "",
                exitGroups = null
            )
        )
        assertFalse(seedWithoutGroups.has("exit_groups"))

        val localOverrides = JSONObject(
            RouteSetPayloadEncoder.toLocalOverridesJson(
                routeSets = listOf(SyncedRouteSetRef(name = "custom", type = "cidr", action = "direct")),
                defaultAction = "exit"
            )
        )
        assertFalse(localOverrides.has("exit_groups"))
        assertEquals("exit", localOverrides.getString("default_action"))
        assertEquals(1, localOverrides.getJSONArray("route_sets").length())
    }

    @Test
    fun profileStoreSeparatesSyncedAndLocalRouteSetsAndPreservesEmptyExitGroups() {
        val prefs = InMemorySharedPreferences()
        val store = ProfileStore(prefs)
        store.addOrUpdateNetwork(
            StoredNetworkProfile(
                id = "net-1",
                name = "Work",
                qr = "dabula1:test-qr",
                enabled = true
            )
        )

        val localRouteSets = listOf(
            SyncedRouteSetRef(name = "local-override", type = "domain", action = "direct")
        )
        store.saveLocalRouteSets("net-1", localRouteSets)
        store.saveLocalDefaultAction("net-1", "direct")
        store.saveAppNetworkRoutes(
            mapOf("org.example.app" to AppNetworkRoute(networkId = "net-1", exits = emptyList()))
        )

        // Incoming synced bundle with empty exit_groups and synced route_sets must NOT clobber local overrides.
        store.saveSyncedBundleState(
            networkId = "net-1",
            rev = 42L,
            presets = listOf(SyncedExitGroupPreset(id = "empty_group", label = "Empty", exits = emptyList())),
            domainRoutes = emptyList(),
            defaultAction = "exit",
            routeSets = listOf(SyncedRouteSetRef(name = "synced-set", type = "geosite", action = "exit", asset = "geo"))
        )

        assertTrue(store.hasSyncedPresets("net-1"))
        val loadedPresets = store.loadSyncedPresets("net-1")
        assertEquals(1, loadedPresets.size)
        assertEquals("empty_group", loadedPresets[0].id)
        assertTrue(loadedPresets[0].exits.isEmpty())

        assertEquals("exit", store.loadSyncedDefaultAction("net-1"))
        assertEquals(listOf("synced-set"), store.loadSyncedRouteSets("net-1").map { it.name })
        assertEquals("direct", store.loadLocalDefaultAction("net-1"))
        assertEquals(listOf("local-override"), store.loadLocalRouteSets("net-1").map { it.name })
        assertTrue(store.getPerAppExits().containsKey("org.example.app"))

        // Clearing synced state preserves local overrides.
        store.clearSyncedBundleState("net-1")
        assertFalse(store.hasSyncedPresets("net-1"))
        assertTrue(store.loadSyncedRouteSets("net-1").isEmpty())
        assertEquals("", store.loadSyncedDefaultAction("net-1"))
        assertEquals(listOf("local-override"), store.loadLocalRouteSets("net-1").map { it.name })
        assertEquals("direct", store.loadLocalDefaultAction("net-1"))

        // Empty syncStatusMap entry does NOT fall back to stored non-empty lists (no resurrection).
        VpnStateBus.clearSyncStatus()
        store.saveSyncedBundleState(
            networkId = "net-1",
            rev = 43L,
            presets = listOf(SyncedExitGroupPreset(id = "stale", label = "Stale", exits = listOf("10.0.0.2"))),
            domainRoutes = listOf(DomainRouteRule(pattern = "stale.example.org", action = "direct", synced = true)),
            defaultAction = "",
            routeSets = emptyList()
        )
        assertNull(VpnStateBus.syncStatusMap.value["net-1"])
        val emptyLive = store.buildStoredSyncStatus("net-1").copy(
            syncedPresets = emptyList(),
            syncedDomainRoutes = emptyList()
        )
        VpnStateBus.updateSyncStatus("net-1", emptyLive)
        val liveEntry = VpnStateBus.syncStatusMap.value["net-1"]
        assertNotNull(liveEntry)
        assertTrue(liveEntry!!.syncedPresets.isEmpty())
        assertTrue(liveEntry.syncedDomainRoutes.isEmpty())

        store.removeNetwork("net-1")
        assertTrue(store.loadLocalRouteSets("net-1").isEmpty())
        assertEquals("", store.loadLocalDefaultAction("net-1"))
        VpnStateBus.clearSyncStatus()
    }

    @Test
    fun clearSyncedBundleStateClearsSyncedDataAndPreservesAllLocalOverrides() {
        val prefs = InMemorySharedPreferences()
        val store = ProfileStore(prefs)
        store.addOrUpdateNetwork(
            StoredNetworkProfile(
                id = "net-clear",
                name = "Office",
                qr = "dabula1:test-qr",
                enabled = true
            )
        )

        store.saveLocalRouteSets(
            "net-clear",
            listOf(SyncedRouteSetRef(name = "local-cidr", type = "cidr", action = "direct"))
        )
        store.saveLocalDefaultAction("net-clear", "direct")
        store.saveLocalDomainRoutes(
            "net-clear",
            listOf(DomainRouteRule(pattern = "local.example.org", action = "direct", synced = false))
        )
        store.saveAppNetworkRoutes(
            mapOf("org.example.local" to AppNetworkRoute(networkId = "net-clear", exits = listOf("10.0.0.9")))
        )

        store.saveSyncedBundleState(
            networkId = "net-clear",
            rev = 55L,
            presets = listOf(SyncedExitGroupPreset(id = "eu", label = "EU", exits = listOf("10.0.0.2"))),
            domainRoutes = listOf(DomainRouteRule(pattern = "synced.example.org", exitGroup = "eu", synced = true)),
            pendingApproval = true,
            pendingRev = 56L,
            pendingSummaryJson = """{"rev":56}""",
            defaultAction = "exit",
            routeSets = listOf(SyncedRouteSetRef(name = "geosite-ru", type = "geosite", action = "exit", asset = "geosite-ru"))
        )

        store.clearSyncedBundleState("net-clear")

        assertEquals(0L, store.loadSyncedRev("net-clear"))
        assertFalse(store.hasSyncedPresets("net-clear"))
        assertTrue(store.loadSyncedPresets("net-clear").isEmpty())
        assertTrue(store.loadSyncedDomainRoutes("net-clear").isEmpty())
        assertEquals("", store.loadSyncedDefaultAction("net-clear"))
        assertTrue(store.loadSyncedRouteSets("net-clear").isEmpty())

        val clearedStatus = store.buildStoredSyncStatus("net-clear")
        assertEquals(0L, clearedStatus.currentRev)
        assertFalse(clearedStatus.pendingApproval)
        assertEquals(0L, clearedStatus.pendingRev)
        assertTrue(clearedStatus.syncedPresets.isEmpty())
        assertTrue(clearedStatus.syncedDomainRoutes.isEmpty())
        assertTrue(clearedStatus.syncedRouteSets.isEmpty())
        assertEquals("", clearedStatus.syncedDefaultAction)

        assertEquals(listOf("local-cidr"), store.loadLocalRouteSets("net-clear").map { it.name })
        assertEquals("direct", store.loadLocalDefaultAction("net-clear"))
        assertEquals(listOf("local.example.org"), store.loadLocalDomainRoutes("net-clear").map { it.pattern })
        assertTrue(store.getPerAppExits().containsKey("org.example.local"))
    }
}

private class InMemorySharedPreferences : SharedPreferences {
    private val data = linkedMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = data.toMutableMap()
    override fun getString(key: String?, defValue: String?): String? =
        (data[key] as? String) ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (data[key] as? Set<String>)?.toMutableSet() ?: defValues
    override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
    override fun contains(key: String?): Boolean = data.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val pending = linkedMapOf<String, Any?>()
        private val removals = linkedSetOf<String>()
        private var clearAll = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
            if (key != null) {
                if (value == null) removals.add(key) else pending[key] = value
            }
        }
        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            if (key != null) {
                if (values == null) removals.add(key) else pending[key] = values.toSet()
            }
        }
        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }
        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }
        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }
        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }
        override fun remove(key: String?): SharedPreferences.Editor = apply {
            if (key != null) {
                pending.remove(key)
                removals.add(key)
            }
        }
        override fun clear(): SharedPreferences.Editor = apply {
            clearAll = true
            pending.clear()
            removals.clear()
        }
        override fun commit(): Boolean {
            apply()
            return true
        }
        override fun apply() {
            if (clearAll) data.clear()
            for (key in removals) data.remove(key)
            for ((k, v) in pending) data[k] = v
        }
    }
}
