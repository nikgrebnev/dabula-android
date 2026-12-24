package org.dabula.vpn

import org.dabula.vpn.data.MultiNetworkState
import org.dabula.vpn.data.MultiNetworkStorage
import org.dabula.vpn.model.AppNetworkRoute
import org.dabula.vpn.model.ExitEntry
import org.dabula.vpn.model.LiveStatsSnapshot
import org.dabula.vpn.model.MultiNodeConfigBuilder
import org.dabula.vpn.model.MultiNodeStatus
import org.dabula.vpn.model.NetworkIdGenerator
import org.dabula.vpn.model.NetworkRuntimeStatus
import org.dabula.vpn.model.ProfileSummary
import org.dabula.vpn.model.ResolvedAppRoute
import org.dabula.vpn.model.StoredNetworkProfile
import org.dabula.vpn.vpn.VpnStateBus
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiNetworkModelsTest {

    @Test
    fun storedNetworkProfileRoundTripsJsonAndList() {
        val profiles = listOf(
            StoredNetworkProfile(
                id = "net-1",
                name = "Main",
                qr = "dabula1:sample-payload-1",
                enabled = true,
                vpnIp = "10.99.0.10",
                certName = "phone-main",
                expiresAtEpochSec = 1760000000L,
                addedAtEpochMs = 1700000000000L
            ),
            StoredNetworkProfile(
                id = "net-2",
                name = "Secondary",
                qr = "dabula1:sample-payload-2",
                enabled = false,
                vpnIp = "10.77.0.20",
                certName = "phone-secondary",
                expiresAtEpochSec = 1765000000L,
                addedAtEpochMs = 1700000005000L
            )
        )

        val singleRoundTrip = StoredNetworkProfile.fromJson(profiles[0].toJson())
        assertEquals(profiles[0], singleRoundTrip)

        val listJson = StoredNetworkProfile.listToJson(profiles)
        val listRoundTrip = StoredNetworkProfile.listFromJson(listJson)
        assertEquals(profiles, listRoundTrip)
        assertTrue(StoredNetworkProfile.listFromJson("").isEmpty())
        assertTrue(StoredNetworkProfile.listFromJson("null").isEmpty())
    }

    @Test
    fun configBuilderExcludesDisabledCapsAtEightAndSelectsPrimary() {
        val networks = (1..10).map { idx ->
            StoredNetworkProfile(
                id = "net-$idx",
                name = "Network $idx",
                qr = "dabula1:qr-$idx",
                enabled = idx != 1 && idx != 3
            )
        }

        val json = MultiNodeConfigBuilder.buildStartConfigJson(
            tunIp = "100.64.250.2",
            defaultNetworkId = "net-1", // disabled -> should fall back to first enabled (net-2)
            networks = networks,
            appRoutes = listOf(
                ResolvedAppRoute(uid = 10245, networkId = "net-4", exits = listOf("10.77.0.1")),
                ResolvedAppRoute(uid = 10246, networkId = "", exits = emptyList()),
                ResolvedAppRoute(uid = 10247, networkId = "net-1", exits = listOf("10.99.0.1")) // disabled net skipped
            )
        )

        val root = JSONObject(json)
        assertEquals("100.64.250.2", root.getString("tun_ip"))
        assertEquals("net-2", root.getString("default_network_id"))

        val outNets = root.getJSONArray("networks")
        assertEquals(8, outNets.length())
        assertEquals("net-2", outNets.getJSONObject(0).getString("id"))
        assertTrue(outNets.getJSONObject(0).getBoolean("primary"))
        for (i in 1 until outNets.length()) {
            val netObj = outNets.getJSONObject(i)
            assertFalse(netObj.getBoolean("primary"))
            assertFalse(netObj.getString("id") == "net-1")
            assertFalse(netObj.getString("id") == "net-3")
        }

        val outRoutes = root.getJSONArray("app_routes")
        assertEquals(2, outRoutes.length())
        assertEquals(10245, outRoutes.getJSONObject(0).getInt("uid"))
        assertEquals("net-4", outRoutes.getJSONObject(0).getString("network_id"))
        assertEquals("10.77.0.1", outRoutes.getJSONObject(0).getJSONArray("exits").getString(0))
        assertEquals(10246, outRoutes.getJSONObject(1).getInt("uid"))
        assertEquals("net-2", outRoutes.getJSONObject(1).getString("network_id"))
        assertEquals(0, outRoutes.getJSONObject(1).getJSONArray("exits").length())
    }

    @Test
    fun configBuilderProducesEmptyAppRoutesArrayAndRoutesJson() {
        val networks = listOf(
            StoredNetworkProfile(id = "net-1", name = "Main", qr = "dabula1:main", enabled = true),
            StoredNetworkProfile(id = "net-2", name = "Work", qr = "dabula1:work", enabled = true)
        )
        val startJson = MultiNodeConfigBuilder.buildStartConfigJson(
            defaultNetworkId = "net-2",
            networks = networks,
            appRoutes = emptyList()
        )
        val startObj = JSONObject(startJson)
        assertEquals("net-2", startObj.getString("default_network_id"))
        val startNets = startObj.getJSONArray("networks")
        assertFalse(startNets.getJSONObject(0).getBoolean("primary"))
        assertTrue(startNets.getJSONObject(1).getBoolean("primary"))
        val emptyRoutesArr = startObj.getJSONArray("app_routes")
        assertEquals(0, emptyRoutesArr.length())

        val routesJson = MultiNodeConfigBuilder.buildAppRoutesJson(
            listOf(ResolvedAppRoute(uid = 10245, networkId = "net-2", exits = listOf("10.77.0.1")))
        )
        val routesObj = JSONObject(routesJson)
        val routesArr = routesObj.getJSONArray("routes")
        assertEquals(1, routesArr.length())
        assertEquals(10245, routesArr.getJSONObject(0).getInt("uid"))
        assertEquals("net-2", routesArr.getJSONObject(0).getString("network_id"))
        val exitsArr = routesArr.getJSONObject(0).getJSONArray("exits")
        assertEquals(1, exitsArr.length())
        assertEquals("10.77.0.1", exitsArr.getString(0))
    }

    @Test
    fun parsesMultiNodeStatusWithNestedStatusAndFiltersZeroPorts() {
        val raw = """
            {
              "running": true,
              "tun_ip": "100.64.250.2",
              "default_network_id": "net-1",
              "networks": [
                {
                  "id": "net-1",
                  "name": "Main",
                  "primary": true,
                  "vpn_ip": "10.10.0.174",
                  "panel_addr": "127.0.0.1:4288",
                  "status_addr": "127.0.0.1:4280",
                  "status": {
                    "running": true,
                    "active_exit": "10.10.0.10",
                    "exits": [
                      {"ip": "10.10.0.10", "name": "exit-eu-1", "healthy": true, "rtt_ms": 14.2, "selected": true}
                    ]
                  }
                },
                {
                  "id": "net-2",
                  "name": "Secondary",
                  "primary": false,
                  "panel_addr": "127.0.0.1:52101",
                  "status_addr": "127.0.0.1:0",
                  "status": {
                    "vpn_ip": "10.77.0.42",
                    "panel_listen": "127.0.0.1:52101",
                    "status_listen": "127.0.0.1:52102",
                    "active_exit": "10.77.0.1",
                    "active_exit_name": "exit-us-1",
                    "exits": [
                      {"ip": "10.77.0.1", "name": "exit-us-1", "healthy": true, "rtt_ms": 42.0, "selected": true}
                    ]
                  }
                },
                {
                  "id": "net-3",
                  "name": "Unbound",
                  "primary": false,
                  "panel_addr": "127.0.0.1:0",
                  "status_addr": "invalid-addr"
                }
              ]
            }
        """.trimIndent()

        val status = MultiNodeStatus.fromJson(raw)
        assertTrue(status.running)
        assertEquals("100.64.250.2", status.tunIp)
        assertEquals("net-1", status.defaultNetworkId)
        assertEquals(3, status.networks.size)

        val net1 = status.networks[0]
        assertEquals(4288, net1.panelPort())
        assertEquals(4280, net1.statusPort())
        assertEquals("http://127.0.0.1:4288", net1.panelUrl())
        assertEquals("http://127.0.0.1:4280/map", net1.mapUrl())
        assertEquals("10.10.0.10", net1.activeExit)
        assertEquals("exit-eu-1", net1.activeExitName)
        assertEquals(1, net1.exits.size)

        val net2 = status.networks[1]
        assertEquals("10.77.0.42", net2.vpnIp)
        assertEquals(52101, net2.panelPort())
        assertNull(net2.statusPort())
        assertEquals("http://127.0.0.1:52101", net2.panelUrl())
        assertNull(net2.mapUrl())
        assertEquals("10.77.0.1", net2.activeExit)
        assertEquals("exit-us-1", net2.activeExitName)

        val net3 = status.networks[2]
        assertNull(net3.panelPort())
        assertNull(net3.statusPort())
        assertNull(net3.panelUrl())
        assertNull(net3.mapUrl())

        assertEquals(setOf(4288, 4280, 52101), status.allowedLoopbackPorts())
    }

    @Test
    fun migratesLegacySingleProfileAndPerAppExitsOnce() {
        val summaryJson = """
            {
              "version": 1,
              "name": "pixel-phone-1",
              "vpn_ip": "10.99.0.42",
              "issuer": "gateway-01",
              "not_before": 1700000000,
              "not_after": 1731536000,
              "lighthouses": ["10.99.0.1"],
              "exits": [{"ip": "10.99.0.10", "name": "exit-eu-1"}]
            }
        """.trimIndent()

        val outcome = MultiNetworkStorage.migrateLegacyIfNeeded(
            existingNetworksJson = null,
            existingDefaultId = null,
            existingRoutesJson = null,
            legacyQr = "dabula1:legacy-qr",
            legacySummaryJson = summaryJson,
            legacyPerAppExits = mapOf("com.example.browser" to setOf("10.99.0.10")),
            nowMs = 1700000000123L
        )

        assertTrue(outcome.migratedNetworks)
        assertTrue(outcome.migratedRoutes)
        assertEquals("net-1", outcome.state.defaultNetworkId)
        assertEquals(1, outcome.state.networks.size)
        val net = outcome.state.networks[0]
        assertEquals("net-1", net.id)
        assertEquals("pixel-phone-1", net.name)
        assertEquals("dabula1:legacy-qr", net.qr)
        assertTrue(net.enabled)
        assertEquals("10.99.0.42", net.vpnIp)
        assertEquals("pixel-phone-1", net.certName)
        assertEquals(1731536000L, net.expiresAtEpochSec)

        assertEquals(
            mapOf("com.example.browser" to AppNetworkRoute(networkId = "", exits = listOf("10.99.0.10"))),
            outcome.state.appRoutes
        )

        // When networks_json is already present (even "[]"), legacy QR is NOT re-migrated.
        val alreadyMigratedEmpty = MultiNetworkStorage.migrateLegacyIfNeeded(
            existingNetworksJson = "[]",
            existingDefaultId = null,
            existingRoutesJson = "{}",
            legacyQr = "dabula1:legacy-qr",
            legacySummaryJson = summaryJson,
            legacyPerAppExits = mapOf("com.example.browser" to setOf("10.99.0.10"))
        )
        assertFalse(alreadyMigratedEmpty.migratedNetworks)
        assertFalse(alreadyMigratedEmpty.migratedRoutes)
        assertTrue(alreadyMigratedEmpty.state.networks.isEmpty())
    }

    @Test
    fun removeNetworkRepointsDefaultAndClearsStaleAppRoutes() {
        val networks = listOf(
            StoredNetworkProfile(id = "net-1", name = "Main", qr = "dabula1:1", enabled = true),
            StoredNetworkProfile(id = "net-2", name = "Disabled", qr = "dabula1:2", enabled = false),
            StoredNetworkProfile(id = "net-3", name = "Work", qr = "dabula1:3", enabled = true)
        )
        val routes = mapOf(
            "com.example.alpha" to AppNetworkRoute(networkId = "net-1", exits = listOf("10.10.0.1")),
            "com.example.beta" to AppNetworkRoute(networkId = "", exits = listOf("10.10.0.2")),
            "com.example.gamma" to AppNetworkRoute(networkId = "net-3", exits = listOf("10.77.0.1"))
        )

        // Remove net-1 (which was default): should pick first enabled remaining (net-3), not disabled net-2,
        // and clear both net-1 routes and default-following exits that belonged to net-1.
        val afterRemoveDefault = MultiNetworkStorage.removeNetwork(
            networks = networks,
            defaultNetworkId = "net-1",
            appRoutes = routes,
            removeNetworkId = "net-1"
        )

        assertEquals("net-3", afterRemoveDefault.defaultNetworkId)
        assertEquals(listOf("net-2", "net-3"), afterRemoveDefault.networks.map { it.id })
        assertNull(afterRemoveDefault.appRoutes["com.example.alpha"])
        assertNull(afterRemoveDefault.appRoutes["com.example.beta"])
        assertEquals(
            AppNetworkRoute(networkId = "net-3", exits = listOf("10.77.0.1")),
            afterRemoveDefault.appRoutes["com.example.gamma"]
        )

        val remappedSingle = MultiNetworkStorage.remapRouteOnNetworkRemoved(
            route = AppNetworkRoute(networkId = "net-3", exits = listOf("10.77.0.1")),
            removedNetworkId = "net-3"
        )
        assertEquals(AppNetworkRoute(networkId = "", exits = emptyList()), remappedSingle)
    }

    @Test
    fun generatesSanitizedSequentialNetworkIds() {
        assertEquals("net-1", NetworkIdGenerator.nextId(emptyList()))
        assertEquals("net-2", NetworkIdGenerator.nextId(listOf("net-1")))
        assertEquals("net-2", NetworkIdGenerator.nextId(listOf("net-1", "net-3")))
        assertEquals("work-eu_1", NetworkIdGenerator.sanitize("  work eu_1! "))
        assertTrue(NetworkIdGenerator.isValid("net-1"))
        assertFalse(NetworkIdGenerator.isValid("bad id with spaces"))
        assertFalse(NetworkIdGenerator.isValid("a".repeat(33)))
    }

    @Test
    fun vpnStateBusTracksMultiNodeStatusLiveStatsAndAllowedPorts() {
        VpnStateBus.updateMultiNodeStatus(null)
        VpnStateBus.updateLiveStats(null)
        VpnStateBus.selectNetwork(null)
        assertEquals(setOf(4288, 4280), VpnStateBus.allowedLoopbackPorts())

        val status = MultiNodeStatus(
            running = true,
            tunIp = "100.64.250.2",
            defaultNetworkId = "net-1",
            networks = listOf(
                NetworkRuntimeStatus(
                    id = "net-1",
                    name = "Main",
                    primary = true,
                    panelAddr = "127.0.0.1:53001",
                    statusAddr = "127.0.0.1:53002",
                    exits = listOf(ExitEntry(ip = "10.10.0.10", name = "exit-eu-1"))
                )
            )
        )
        VpnStateBus.updateMultiNodeStatus(status)
        VpnStateBus.selectNetwork("net-1")
        VpnStateBus.setLiveStatsWindowSec(900)
        val stats = LiveStatsSnapshot.fromJson("""{"window_sec":60,"total_rx_bps":1000,"total_tx_bps":200}""")
        VpnStateBus.updateLiveStats(stats)

        assertEquals(status, VpnStateBus.multiNodeStatus.value)
        assertEquals("net-1", VpnStateBus.selectedNetworkId.value)
        assertEquals(900, VpnStateBus.liveStatsWindowSec.value)
        assertEquals(stats, VpnStateBus.liveStats.value)
        assertEquals(setOf(4288, 4280, 53001, 53002), VpnStateBus.allowedLoopbackPorts())

        VpnStateBus.setLiveStatsWindowSec(42)
        assertEquals(60, VpnStateBus.liveStatsWindowSec.value)

        // Clean up singleton state after test
        VpnStateBus.updateMultiNodeStatus(null)
        VpnStateBus.updateLiveStats(null)
        VpnStateBus.selectNetwork(null)
        VpnStateBus.setLiveStatsWindowSec(60)
    }

    @Test
    fun disablingDefaultNetworkShiftsNormalizedDefaultAndPreservesDefaultAppRoutes() {
        val networks = listOf(
            StoredNetworkProfile(id = "net-1", name = "Main", qr = "dabula1:1", enabled = false),
            StoredNetworkProfile(id = "net-2", name = "Backup", qr = "dabula1:2", enabled = true),
            StoredNetworkProfile(id = "net-3", name = "Work", qr = "dabula1:3", enabled = true)
        )
        val normalizedDefault = MultiNetworkStorage.normalizeDefaultNetworkId(networks, "net-1")
        assertEquals("net-2", normalizedDefault)

        val resolved = MultiNetworkStorage.resolveAppRoutes(
            appRoutes = mapOf(
                "com.example.defaultfollow" to AppNetworkRoute(networkId = "", exits = listOf("10.77.0.1")),
                "com.example.disabledtarget" to AppNetworkRoute(networkId = "net-1", exits = listOf("10.99.0.1"))
            ),
            defaultNetworkId = normalizedDefault.orEmpty(),
            activeNetworkIds = setOf("net-2", "net-3"),
            resolveUid = { pkg ->
                when (pkg) {
                    "com.example.defaultfollow" -> 10101
                    "com.example.disabledtarget" -> 10102
                    else -> null
                }
            }
        )

        assertEquals(1, resolved.size)
        assertEquals(10101, resolved[0].uid)
        assertEquals("net-2", resolved[0].networkId)
        assertEquals(listOf("10.77.0.1"), resolved[0].exits)
    }

    @Test
    fun configBuilderDeduplicatesDuplicateUidRoutes() {
        val networks = listOf(
            StoredNetworkProfile(id = "net-1", name = "Main", qr = "dabula1:1", enabled = true),
            StoredNetworkProfile(id = "net-2", name = "Work", qr = "dabula1:2", enabled = true)
        )
        val routes = listOf(
            ResolvedAppRoute(uid = 10245, networkId = "net-1", exits = listOf("10.10.0.1")),
            ResolvedAppRoute(uid = 10245, networkId = "net-2", exits = listOf("10.77.0.1")),
            ResolvedAppRoute(uid = 10246, networkId = "", exits = emptyList())
        )

        val startObj = JSONObject(
            MultiNodeConfigBuilder.buildStartConfigJson(
                defaultNetworkId = "net-1",
                networks = networks,
                appRoutes = routes
            )
        )
        val startRoutes = startObj.getJSONArray("app_routes")
        assertEquals(2, startRoutes.length())
        assertEquals(10245, startRoutes.getJSONObject(0).getInt("uid"))
        assertEquals("net-2", startRoutes.getJSONObject(0).getString("network_id"))
        assertEquals(10246, startRoutes.getJSONObject(1).getInt("uid"))

        val dynamicObj = JSONObject(MultiNodeConfigBuilder.buildAppRoutesJson(routes))
        val dynamicRoutes = dynamicObj.getJSONArray("routes")
        assertEquals(2, dynamicRoutes.length())
        assertEquals(10245, dynamicRoutes.getJSONObject(0).getInt("uid"))
        assertEquals("net-2", dynamicRoutes.getJSONObject(0).getString("network_id"))
    }

    @Test
    fun parseLoopbackPortRequiresExplicitLoopbackHost() {
        assertNull(NetworkRuntimeStatus.parseLoopbackPort(":51234"))
        assertNull(NetworkRuntimeStatus.parseLoopbackPort("http://:51234"))
        assertNull(NetworkRuntimeStatus.parseLoopbackPort("localhost:51234"))
        assertEquals(51234, NetworkRuntimeStatus.parseLoopbackPort("127.0.0.1:51234"))
        assertEquals(51234, NetworkRuntimeStatus.parseLoopbackPort("http://127.0.0.1:51234"))
    }

    @Test
    fun storedNetworkProfileRoundTripsCachedExitsAndHandlesLegacyJson() {
        val profile = StoredNetworkProfile(
            id = "net-1",
            name = "Home Mesh",
            qr = "dabula1:sample-payload-1",
            enabled = true,
            vpnIp = "10.100.0.2",
            certName = "phone-home",
            expiresAtEpochSec = 1760000000L,
            addedAtEpochMs = 1700000000000L,
            cachedExits = listOf(
                ExitEntry(ip = "10.100.0.10", name = "Exit-DE-1"),
                ExitEntry(ip = "10.100.0.11", name = "Exit-NL-1")
            )
        )

        val roundTripped = StoredNetworkProfile.fromJson(profile.toJson())
        assertEquals(profile, roundTripped)
        assertEquals(2, roundTripped.cachedExits.size)
        assertEquals("Exit-DE-1", roundTripped.cachedExits[0].name)

        val legacyJson = """
            {
              "id": "net-1",
              "name": "Home Mesh",
              "qr": "dabula1:legacy",
              "enabled": true,
              "vpn_ip": "10.100.0.2",
              "cert_name": "phone-home",
              "expires_at_epoch_sec": 1760000000,
              "added_at_epoch_ms": 1700000000000
            }
        """.trimIndent()
        val legacyParsed = StoredNetworkProfile.fromJson(legacyJson)
        assertTrue(legacyParsed.cachedExits.isEmpty())
    }

    @Test
    fun replaceNetworkQrPreservesNameEnabledDefaultAndAppRoutes() {
        val initialState = MultiNetworkState(
            networks = listOf(
                StoredNetworkProfile(
                    id = "net-1",
                    name = "Home Mesh",
                    qr = "dabula1:old-qr",
                    enabled = false,
                    vpnIp = "10.100.0.2",
                    certName = "phone-old",
                    expiresAtEpochSec = 1700000000L,
                    addedAtEpochMs = 1690000000000L,
                    cachedExits = listOf(ExitEntry(ip = "10.100.0.10", name = "Exit-DE-1"))
                ),
                StoredNetworkProfile(
                    id = "net-2",
                    name = "Work Mesh",
                    qr = "dabula1:work-qr",
                    enabled = true,
                    vpnIp = "10.200.0.2"
                )
            ),
            defaultNetworkId = "net-2",
            appRoutes = mapOf(
                "com.example.browser" to AppNetworkRoute(
                    networkId = "net-1",
                    exits = listOf("10.100.0.10")
                )
            )
        )

        val newSummary = ProfileSummary(
            version = 1,
            name = "phone-reissued",
            vpnIp = "10.100.0.9",
            issuer = "gateway-1",
            notBefore = 1710000000L,
            notAfter = 1780000000L,
            lighthouses = listOf("10.100.0.1"),
            exits = listOf(ExitEntry(ip = "10.100.0.12", name = "Exit-FI-1"))
        )

        val (updatedState, replaced) = MultiNetworkStorage.replaceNetworkQr(
            state = initialState,
            networkId = "net-1",
            newQr = "dabula1:new-qr",
            summary = newSummary
        )

        assertEquals("net-1", replaced!!.id)
        assertEquals("Home Mesh", replaced.name)
        assertFalse(replaced.enabled)
        assertEquals("dabula1:new-qr", replaced.qr)
        assertEquals("10.100.0.9", replaced.vpnIp)
        assertEquals("phone-reissued", replaced.certName)
        assertEquals(1780000000L, replaced.expiresAtEpochSec)
        assertEquals(1690000000000L, replaced.addedAtEpochMs)
        assertEquals(listOf(ExitEntry(ip = "10.100.0.12", name = "Exit-FI-1")), replaced.cachedExits)

        assertEquals("net-2", updatedState.defaultNetworkId)
        assertEquals(initialState.appRoutes, updatedState.appRoutes)

        // When summary exits is empty, existing cachedExits is preserved.
        val (_, replacedNoExits) = MultiNetworkStorage.replaceNetworkQr(
            state = updatedState,
            networkId = "net-1",
            newQr = "dabula1:new-qr-2",
            summary = newSummary.copy(exits = emptyList())
        )
        assertEquals(listOf(ExitEntry(ip = "10.100.0.12", name = "Exit-FI-1")), replacedNoExits!!.cachedExits)

        // updateCachedExits persists only when (ip, name) changes.
        val (_, changedSame) = MultiNetworkStorage.updateCachedExits(
            networks = updatedState.networks,
            networkId = "net-1",
            exits = listOf(ExitEntry(ip = "10.100.0.12", name = "Exit-FI-1", healthy = false, rttMs = 42.0))
        )
        assertFalse(changedSame)

        val (afterExits, changedNew) = MultiNetworkStorage.updateCachedExits(
            networks = updatedState.networks,
            networkId = "net-1",
            exits = listOf(ExitEntry(ip = "10.100.0.15", name = "Exit-SE-1"))
        )
        assertTrue(changedNew)
        assertEquals(listOf(ExitEntry(ip = "10.100.0.15", name = "Exit-SE-1")), afterExits[0].cachedExits)
    }

    @Test
    fun storedNetworkProfileRoundTripsPreferredExitAndExitPoolWithLegacyCompat() {
        val profile = StoredNetworkProfile(
            id = "net-1",
            name = "Home Mesh",
            qr = "dabula1:sample-payload-1",
            enabled = true,
            preferredExitIp = "10.100.0.10",
            exitPool = listOf("10.100.0.10", "10.100.0.11")
        )
        val roundTripped = StoredNetworkProfile.fromJson(profile.toJson())
        assertEquals(profile, roundTripped)
        assertEquals("10.100.0.10", roundTripped.preferredExitIp)
        assertEquals(listOf("10.100.0.10", "10.100.0.11"), roundTripped.exitPool)

        val legacyJson = """
            {
              "id": "net-legacy",
              "name": "Legacy",
              "qr": "dabula1:legacy",
              "enabled": true
            }
        """.trimIndent()
        val legacyParsed = StoredNetworkProfile.fromJson(legacyJson)
        assertEquals("", legacyParsed.preferredExitIp)
        assertTrue(legacyParsed.exitPool.isEmpty())
    }

    @Test
    fun configBuilderIncludesPreferredExitAndAllowedExitsOnlyWhenPresent() {
        val networks = listOf(
            StoredNetworkProfile(
                id = "net-1",
                name = "Pinned",
                qr = "dabula1:1",
                enabled = true,
                preferredExitIp = " 10.100.0.10 ",
                exitPool = listOf(" 10.100.0.10 ", "10.100.0.11", "10.100.0.10", " ")
            ),
            StoredNetworkProfile(
                id = "net-2",
                name = "AutoAll",
                qr = "dabula1:2",
                enabled = true,
                preferredExitIp = "   ",
                exitPool = emptyList()
            )
        )
        val root = JSONObject(
            MultiNodeConfigBuilder.buildStartConfigJson(
                defaultNetworkId = "net-1",
                networks = networks
            )
        )
        val outNets = root.getJSONArray("networks")
        assertEquals(2, outNets.length())

        val net1 = outNets.getJSONObject(0)
        assertEquals("10.100.0.10", net1.getString("preferred_exit"))
        val allowed = net1.getJSONArray("allowed_exits")
        assertEquals(2, allowed.length())
        assertEquals("10.100.0.10", allowed.getString(0))
        assertEquals("10.100.0.11", allowed.getString(1))

        val net2 = outNets.getJSONObject(1)
        assertFalse(net2.has("preferred_exit"))
        assertFalse(net2.has("allowed_exits"))
    }

    @Test
    fun replaceNetworkQrPreservesPreferredExitAndExitPoolAndStorageUpdatesCleanly() {
        val initial = listOf(
            StoredNetworkProfile(
                id = "net-1",
                name = "Home Mesh",
                qr = "dabula1:old-qr",
                enabled = true,
                preferredExitIp = "10.100.0.10",
                exitPool = listOf("10.100.0.10", "10.100.0.12")
            )
        )
        val (afterReplace, replaced) = MultiNetworkStorage.replaceNetworkQr(
            networks = initial,
            networkId = "net-1",
            newQr = "dabula1:new-qr",
            summary = null
        )
        assertEquals("10.100.0.10", replaced!!.preferredExitIp)
        assertEquals(listOf("10.100.0.10", "10.100.0.12"), replaced.exitPool)

        val (afterPin, pinFound) = MultiNetworkStorage.setPreferredExit(afterReplace, "net-1", " 10.100.0.15 ")
        assertTrue(pinFound)
        assertEquals("10.100.0.15", afterPin[0].preferredExitIp)

        val (_, missingFound) = MultiNetworkStorage.setPreferredExit(afterPin, "net-unknown", "10.100.0.1")
        assertFalse(missingFound)

        val (afterPool, poolFound) = MultiNetworkStorage.setExitPool(
            afterPin,
            "net-1",
            listOf(" 10.100.0.20 ", "", "10.100.0.21", "10.100.0.20")
        )
        assertTrue(poolFound)
        assertEquals(listOf("10.100.0.20", "10.100.0.21"), afterPool[0].exitPool)

        val (afterClearPool, clearFound) = MultiNetworkStorage.setExitPool(afterPool, "net-1", emptyList())
        assertTrue(clearFound)
        assertTrue(afterClearPool[0].exitPool.isEmpty())
    }
}
