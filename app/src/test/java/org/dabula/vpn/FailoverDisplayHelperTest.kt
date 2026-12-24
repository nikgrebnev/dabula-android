package org.dabula.vpn.ui

import org.dabula.vpn.model.ExitEntry
import org.dabula.vpn.model.NetworkRuntimeStatus
import org.dabula.vpn.model.parseExitsArray
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FailoverDisplayHelperTest {

    @Test
    fun activeBadgeShowsOnRealActiveExitWhenPinnedFailedOver() {
        val pinnedIp = "10.42.0.10"
        val realActiveIp = "10.42.0.11"

        assertFalse(
            HomeFragment.shouldShowActiveExitBadge(
                running = true,
                exitIp = pinnedIp,
                activeExitIp = realActiveIp,
                pinnedIp = pinnedIp
            )
        )
        assertTrue(
            HomeFragment.shouldShowActiveExitBadge(
                running = true,
                exitIp = realActiveIp,
                activeExitIp = realActiveIp,
                pinnedIp = pinnedIp
            )
        )
    }

    @Test
    fun activeBadgeShowsInAutoAndHidesWhenPinnedMatchesActiveOrDisconnected() {
        assertTrue(
            HomeFragment.shouldShowActiveExitBadge(
                running = true,
                exitIp = "10.42.0.10",
                activeExitIp = "10.42.0.10",
                pinnedIp = ""
            )
        )
        assertFalse(
            HomeFragment.shouldShowActiveExitBadge(
                running = true,
                exitIp = "10.42.0.10",
                activeExitIp = "10.42.0.10",
                pinnedIp = "10.42.0.10"
            )
        )
        assertFalse(
            HomeFragment.shouldShowActiveExitBadge(
                running = false,
                exitIp = "10.42.0.11",
                activeExitIp = "10.42.0.11",
                pinnedIp = "10.42.0.10"
            )
        )
    }

    @Test
    fun heroLabelPrefersRealActiveExitAndIgnoresStaleStateName() {
        val runtime = NetworkRuntimeStatus(
            id = "net1",
            name = "Mesh",
            activeExit = "10.42.0.11",
            activeExitName = "Finland",
            exits = listOf(
                ExitEntry(ip = "10.42.0.10", name = "Germany", healthy = false),
                ExitEntry(ip = "10.42.0.11", name = "Finland", healthy = true)
            )
        )

        assertEquals(
            "Finland",
            HomeFragment.resolveHeroActiveExitLabel(
                runtimePrimary = runtime,
                activeExitIp = "10.42.0.11",
                fallbackStateExitIp = "10.42.0.10",
                fallbackStateExitName = "Germany"
            )
        )

        val runtimeWithoutEntries = runtime.copy(exits = emptyList(), activeExitName = "")
        assertEquals(
            "10.42.0.11",
            HomeFragment.resolveHeroActiveExitLabel(
                runtimePrimary = runtimeWithoutEntries,
                activeExitIp = "10.42.0.11",
                fallbackStateExitIp = "10.42.0.10",
                fallbackStateExitName = "Germany"
            )
        )
    }

    @Test
    fun sortExitsForDisplayKeepsOriginalOrderWhenPoolEmptyOrAllIncluded() {
        val exits = listOf(
            ExitEntry(ip = "10.42.0.10", name = "Germany"),
            ExitEntry(ip = "10.42.0.11", name = "Finland"),
            ExitEntry(ip = "10.42.0.12", name = "USA")
        )

        assertEquals(exits, HomeFragment.sortExitsForDisplay(exits, emptyList()))
        assertEquals(exits, HomeFragment.sortExitsForDisplay(exits, listOf("   ", "")))
        assertEquals(
            exits,
            HomeFragment.sortExitsForDisplay(exits, listOf("10.42.0.12", "10.42.0.10", "10.42.0.11"))
        )
    }

    @Test
    fun sortExitsForDisplayPutsInGroupFirstAndExcludedAtBottomPreservingOrder() {
        val de = ExitEntry(ip = "10.42.0.10", name = "Germany")
        val fi = ExitEntry(ip = "10.42.0.11", name = "Finland")
        val us = ExitEntry(ip = "10.42.0.12", name = "USA")
        val nl = ExitEntry(ip = "10.42.0.13", name = "Netherlands")

        val exits = listOf(de, fi, us, nl)
        val sorted = HomeFragment.sortExitsForDisplay(
            exits = exits,
            exitPool = listOf(" 10.42.0.11 ", "10.42.0.13")
        )

        assertEquals(listOf(fi, nl, de, us), sorted)
    }

    @Test
    fun autoOptionShowsActiveDetailsOnlyWhenSelectedEnabledAndLabeled() {
        val base = HomeExitRow.AutoOption(
            networkId = "net1",
            isSelected = true,
            activeExitLabel = "exit-eu-1",
            activeRttMs = 50.0,
            enabled = true,
            poolSize = 6,
            totalExits = 8
        )

        assertTrue(HomeExitsAdapter.shouldShowAutoActiveDetails(base))
        assertFalse(HomeExitsAdapter.shouldShowAutoActiveDetails(base.copy(isSelected = false)))
        assertFalse(HomeExitsAdapter.shouldShowAutoActiveDetails(base.copy(enabled = false)))
        assertFalse(HomeExitsAdapter.shouldShowAutoActiveDetails(base.copy(activeExitLabel = null)))
        assertFalse(HomeExitsAdapter.shouldShowAutoActiveDetails(base.copy(activeExitLabel = "   ")))
    }

    @Test
    fun parseExitsArrayParsesRelayPathAndLossWithBackwardCompatibleDefaults() {
        val array = JSONArray().apply {
            put(
                JSONObject()
                    .put("ip", "10.100.0.10")
                    .put("name", "exit-eu-1")
                    .put("healthy", true)
                    .put("rtt_ms", 42.5)
                    .put("selected", true)
                    .put("has_tunnel", true)
                    .put("direct", false)
                    .put("via", "10.100.0.2")
                    .put("via_name", "relay-a")
                    .put("chain", JSONArray(listOf(" relay-a ", "", "relay-b")))
                    .put("loss_pct", 12.6)
            )
            put(
                JSONObject()
                    .put("ip", "10.100.0.11")
                    .put("name", "exit-us-1")
                    .put("loss_pct", -5.0)
            )
        }

        val parsed = parseExitsArray(array)
        assertEquals(2, parsed.size)

        val relayExit = parsed[0]
        assertEquals("10.100.0.10", relayExit.ip)
        assertEquals("exit-eu-1", relayExit.name)
        assertTrue(relayExit.hasTunnel)
        assertFalse(relayExit.direct)
        assertEquals("10.100.0.2", relayExit.via)
        assertEquals("relay-a", relayExit.viaName)
        assertEquals(listOf("relay-a", "relay-b"), relayExit.chain)
        assertEquals(12.6, relayExit.lossPct, 0.001)

        val legacyExit = parsed[1]
        assertEquals("10.100.0.11", legacyExit.ip)
        assertEquals("exit-us-1", legacyExit.name)
        assertFalse(legacyExit.hasTunnel)
        assertFalse(legacyExit.direct)
        assertEquals("", legacyExit.via)
        assertEquals("", legacyExit.viaName)
        assertTrue(legacyExit.chain.isEmpty())
        assertEquals(0.0, legacyExit.lossPct, 0.001)
    }

    @Test
    fun formatHopLabelCoversColdDirectSingleHopFallbackAndMultiHopChain() {
        val directTemplate = "Direct"
        val viaTemplate = "via %1\$s"

        val coldExit = ExitEntry(ip = "10.100.0.10", hasTunnel = false, direct = true)
        assertNull(HomeExitsAdapter.formatHopLabel(coldExit, connected = true, directTemplate, viaTemplate))

        val disconnectedTunnel = ExitEntry(ip = "10.100.0.10", hasTunnel = true, direct = true)
        assertNull(HomeExitsAdapter.formatHopLabel(disconnectedTunnel, connected = false, directTemplate, viaTemplate))

        val directExit = ExitEntry(ip = "10.100.0.10", hasTunnel = true, direct = true)
        assertEquals(
            "Direct",
            HomeExitsAdapter.formatHopLabel(directExit, connected = true, directTemplate, viaTemplate)
        )

        val namedHop = ExitEntry(
            ip = "10.100.0.10",
            hasTunnel = true,
            direct = false,
            via = "10.100.0.2",
            viaName = "relay-a"
        )
        assertEquals(
            "via relay-a",
            HomeExitsAdapter.formatHopLabel(namedHop, connected = true, directTemplate, viaTemplate)
        )

        val ipFallbackHop = ExitEntry(
            ip = "10.100.0.10",
            hasTunnel = true,
            direct = false,
            via = "10.100.0.2",
            viaName = ""
        )
        assertEquals(
            "via 10.100.0.2",
            HomeExitsAdapter.formatHopLabel(ipFallbackHop, connected = true, directTemplate, viaTemplate)
        )

        val chainHop = ExitEntry(
            ip = "10.100.0.10",
            hasTunnel = true,
            direct = false,
            via = "10.100.0.2",
            viaName = "hop1",
            chain = listOf("hop1", "hop2")
        )
        assertEquals(
            "via hop1 → hop2",
            HomeExitsAdapter.formatHopLabel(chainHop, connected = true, directTemplate, viaTemplate)
        )
    }

    @Test
    fun formatExitSubtitleFormatsHopLossAndIpWithoutClutter() {
        val directLabel = "Direct"
        val viaTemplate = "via %1\$s"
        val lossTemplate = "loss %1\$d%%"

        val coldExit = ExitEntry(ip = "10.100.0.3", hasTunnel = false, direct = true)
        assertEquals(
            "10.100.0.3",
            HomeExitsAdapter.formatExitSubtitle(coldExit, connected = true, showIp = true, directLabel, viaTemplate, lossTemplate)
        )
        assertEquals(
            "",
            HomeExitsAdapter.formatExitSubtitle(coldExit, connected = true, showIp = false, directLabel, viaTemplate, lossTemplate)
        )

        val relayNoLoss = ExitEntry(
            ip = "10.100.0.3",
            hasTunnel = true,
            direct = false,
            viaName = "relay-a",
            lossPct = 0.4
        )
        assertEquals(
            "via relay-a · 10.100.0.3",
            HomeExitsAdapter.formatExitSubtitle(relayNoLoss, connected = true, showIp = true, directLabel, viaTemplate, lossTemplate)
        )
        assertEquals(
            "via relay-a",
            HomeExitsAdapter.formatExitSubtitle(relayNoLoss, connected = true, showIp = false, directLabel, viaTemplate, lossTemplate)
        )

        val relayWithLoss = relayNoLoss.copy(lossPct = 99.6)
        assertEquals(
            "via relay-a · loss 100%",
            HomeExitsAdapter.formatExitSubtitle(relayWithLoss, connected = true, showIp = true, directLabel, viaTemplate, lossTemplate)
        )
    }

    @Test
    fun formatHeroSubtitleAppendsHopAndAutoCleanly() {
        assertEquals(
            "exit-eu-1 · via relay-a",
            HomeFragment.formatHeroSubtitle(
                activeExitFriendly = "exit-eu-1",
                isAuto = false,
                autoLabel = "Auto",
                hopLabel = "via relay-a",
                fallbackName = "Mesh"
            )
        )
        assertEquals(
            "exit-eu-2 · Auto · via relay-a",
            HomeFragment.formatHeroSubtitle(
                activeExitFriendly = "exit-eu-2",
                isAuto = true,
                autoLabel = "Auto",
                hopLabel = "via relay-a",
                fallbackName = "Mesh"
            )
        )
        assertEquals(
            "exit-eu-1 · Direct",
            HomeFragment.formatHeroSubtitle(
                activeExitFriendly = "exit-eu-1",
                isAuto = false,
                autoLabel = "Auto",
                hopLabel = "Direct",
                fallbackName = "Mesh"
            )
        )
        assertEquals(
            "exit-eu-1",
            HomeFragment.formatHeroSubtitle(
                activeExitFriendly = "exit-eu-1",
                isAuto = false,
                autoLabel = "Auto",
                hopLabel = null,
                fallbackName = "Mesh"
            )
        )
    }

    @Test
    fun formatLoadTestReportFormatsMultiExitSummaryViaDirectAndErrors() {
        val reportJson = JSONObject()
            .put("network_id", "mesh-eu")
            .put("duration_ms", 4250L)
            .put("total_bytes", 3_145_728L)
            .put("avg_mbps", 24.5)
            .put(
                "results",
                JSONArray().apply {
                    put(
                        JSONObject()
                            .put("exit_ip", "10.100.0.10")
                            .put("exit_name", "exit-eu-1")
                            .put("external_ip", "198.51.100.20")
                            .put("bytes", 2_097_152L)
                            .put("elapsed_ms", 1200L)
                            .put("mbps", 31.25)
                            .put("ttfb_ms", 48.4)
                            .put("chunks_ok", 1)
                            .put("chunks_failed", 0)
                            .put(
                                "after",
                                JSONObject()
                                    .put("direct", false)
                                    .put("via", "10.100.0.2")
                                    .put("via_name", "relay-a")
                            )
                    )
                    put(
                        JSONObject()
                            .put("exit_ip", "10.100.0.11")
                            .put("exit_name", "exit-us-1")
                            .put("external_ip_error", "timeout")
                            .put("bytes", 1_048_576L)
                            .put("elapsed_ms", 2000L)
                            .put("mbps", 8.4)
                            .put("ttfb_ms", 112.0)
                            .put("chunks_ok", 0)
                            .put("chunks_failed", 1)
                            .put("error", "chunk download failed")
                            .put(
                                "before",
                                JSONObject().put("direct", true)
                            )
                    )
                }
            )
            .toString()

        val formatted = LoadTestBottomSheet.formatLoadTestReport(reportJson)
        assertTrue(formatted.contains("Network: mesh-eu"))
        assertTrue(formatted.contains("Avg: 24.50 Mbps"))
        assertTrue(formatted.contains("Total: 3.00 MB"))
        assertTrue(formatted.contains("exit-eu-1 (10.100.0.10) · via relay-a"))
        assertTrue(formatted.contains("IP: 198.51.100.20"))
        assertTrue(formatted.contains("Speed: 31.25 Mbps · TTFB 48 ms · 2.00 MB"))
        assertTrue(formatted.contains("Chunks: 1 ok / 0 failed"))
        assertTrue(formatted.contains("exit-us-1 (10.100.0.11) · direct"))
        assertTrue(formatted.contains("IP error: timeout"))
        assertTrue(formatted.contains("Chunks: 0 ok / 1 failed"))
        assertTrue(formatted.contains("Error: chunk download failed"))
    }

    @Test
    fun formatLoadTestReportFormatsSustainedTimelineAndTopLevelErrors() {
        val sustainedJson = JSONObject()
            .put("network_id", "mesh-eu")
            .put("duration_ms", 30_000L)
            .put("total_bytes", 2_097_152L)
            .put("avg_mbps", 18.75)
            .put(
                "results",
                JSONArray().put(
                    JSONObject()
                        .put("exit_ip", "10.100.0.10")
                        .put("exit_name", "exit-eu-1")
                        .put("external_ip", "198.51.100.20")
                        .put("bytes", 2_097_152L)
                        .put("mbps", 18.75)
                        .put("ttfb_ms", 55.2)
                        .put("chunks_ok", 2)
                        .put("chunks_failed", 0)
                        .put("after", JSONObject().put("direct", true))
                        .put(
                            "samples",
                            JSONArray().apply {
                                put(
                                    JSONObject()
                                        .put("elapsed_sec", 1.5)
                                        .put("bytes", 1_048_576L)
                                        .put("mbps", 20.1)
                                        .put("ttfb_ms", 50.0)
                                        .put("direct", true)
                                )
                                put(
                                    JSONObject()
                                        .put("elapsed_sec", 3.2)
                                        .put("bytes", 1_048_576L)
                                        .put("mbps", 17.4)
                                        .put("ttfb_ms", 60.4)
                                        .put("direct", false)
                                        .put("via", "10.100.0.2")
                                        .put("error", "slow")
                                )
                            }
                        )
                )
            )
            .toString()

        val sustained = LoadTestBottomSheet.formatLoadTestReport(sustainedJson)
        assertTrue(sustained.contains("Timeline (2 samples):"))
        assertTrue(sustained.contains("+1.5s · 20.10 Mbps · TTFB 50 ms · 1.00 MB · direct"))
        assertTrue(sustained.contains("+3.2s · 17.40 Mbps · TTFB 60 ms · 1.00 MB · via 10.100.0.2 · err: slow"))

        val errorOnly = LoadTestBottomSheet.formatLoadTestReport("""{"error":"node not running"}""")
        assertEquals("Error: node not running", errorOnly)
        assertEquals("", LoadTestBottomSheet.formatLoadTestReport("   "))
    }
}
