package org.dabula.vpn

import org.dabula.vpn.vpn.PhysicalNetworkCandidate
import org.dabula.vpn.vpn.UnderlyingNetworkSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UnderlyingNetworkSelectorTest {

    @Test
    fun rejectsVpnAndNonInternetCandidates() {
        val candidates = listOf(
            PhysicalNetworkCandidate(
                handle = 156L,
                isVpn = true,
                hasInternet = true,
                validated = true,
                transportRank = UnderlyingNetworkSelector.TRANSPORT_RANK_WIFI
            ),
            PhysicalNetworkCandidate(
                handle = 160L,
                isVpn = false,
                hasInternet = false,
                validated = true,
                transportRank = UnderlyingNetworkSelector.TRANSPORT_RANK_ETHERNET
            )
        )

        assertNull(UnderlyingNetworkSelector.selectBestHandle(candidates))
        assertNull(UnderlyingNetworkSelector.selectBestHandle(emptyList()))
    }

    @Test
    fun prefersValidatedWifiOverValidatedCellular() {
        val candidates = listOf(
            PhysicalNetworkCandidate(
                handle = 158L,
                isVpn = false,
                hasInternet = true,
                validated = true,
                transportRank = UnderlyingNetworkSelector.TRANSPORT_RANK_CELLULAR
            ),
            PhysicalNetworkCandidate(
                handle = 157L,
                isVpn = false,
                hasInternet = true,
                validated = true,
                transportRank = UnderlyingNetworkSelector.TRANSPORT_RANK_WIFI
            ),
            PhysicalNetworkCandidate(
                handle = 156L,
                isVpn = true,
                hasInternet = true,
                validated = true,
                transportRank = UnderlyingNetworkSelector.TRANSPORT_RANK_ETHERNET
            )
        )

        assertEquals(157L, UnderlyingNetworkSelector.selectBestHandle(candidates))
    }

    @Test
    fun prefersValidatedCellularOverUnvalidatedWifi() {
        val candidates = listOf(
            PhysicalNetworkCandidate(
                handle = 159L,
                isVpn = false,
                hasInternet = true,
                validated = false,
                transportRank = UnderlyingNetworkSelector.TRANSPORT_RANK_WIFI
            ),
            PhysicalNetworkCandidate(
                handle = 158L,
                isVpn = false,
                hasInternet = true,
                validated = true,
                transportRank = UnderlyingNetworkSelector.TRANSPORT_RANK_CELLULAR
            )
        )

        assertEquals(158L, UnderlyingNetworkSelector.selectBestHandle(candidates))
    }

    @Test
    fun fallsBackToCellularOnWifiLossAndSwitchesBackWhenWifiValidates() {
        val vpnSelf = PhysicalNetworkCandidate(
            handle = 156L,
            isVpn = true,
            hasInternet = true,
            validated = true,
            transportRank = UnderlyingNetworkSelector.TRANSPORT_RANK_OTHER
        )
        val initialWifi = PhysicalNetworkCandidate(
            handle = 157L,
            isVpn = false,
            hasInternet = true,
            validated = true,
            transportRank = UnderlyingNetworkSelector.TRANSPORT_RANK_WIFI
        )
        val cellular = PhysicalNetworkCandidate(
            handle = 158L,
            isVpn = false,
            hasInternet = true,
            validated = true,
            transportRank = UnderlyingNetworkSelector.TRANSPORT_RANK_CELLULAR
        )

        // Initially on validated Wi-Fi even with cellular and self VPN present.
        assertEquals(157L, UnderlyingNetworkSelector.selectBestHandle(listOf(vpnSelf, cellular, initialWifi)))

        // Wi-Fi is lost -> cleanly falls back to Cellular.
        assertEquals(158L, UnderlyingNetworkSelector.selectBestHandle(listOf(vpnSelf, cellular)))

        // Wi-Fi returns unvalidated (connecting / captive portal) -> stays on validated Cellular.
        val returningWifiUnvalidated = PhysicalNetworkCandidate(
            handle = 159L,
            isVpn = false,
            hasInternet = true,
            validated = false,
            transportRank = UnderlyingNetworkSelector.TRANSPORT_RANK_WIFI
        )
        assertEquals(
            158L,
            UnderlyingNetworkSelector.selectBestHandle(listOf(vpnSelf, cellular, returningWifiUnvalidated))
        )

        // Returning Wi-Fi becomes validated -> switches right back to Wi-Fi.
        val returningWifiValidated = returningWifiUnvalidated.copy(validated = true)
        assertEquals(
            159L,
            UnderlyingNetworkSelector.selectBestHandle(listOf(vpnSelf, cellular, returningWifiValidated))
        )
    }

    @Test
    fun ranksEthernetOverWifiOverCellularOverOtherAndTieBreaksByHandle() {
        val other = PhysicalNetworkCandidate(
            handle = 10L,
            isVpn = false,
            hasInternet = true,
            validated = true,
            transportRank = UnderlyingNetworkSelector.TRANSPORT_RANK_OTHER
        )
        val cellular = other.copy(
            handle = 20L,
            transportRank = UnderlyingNetworkSelector.TRANSPORT_RANK_CELLULAR
        )
        val wifi = other.copy(
            handle = 30L,
            transportRank = UnderlyingNetworkSelector.TRANSPORT_RANK_WIFI
        )
        val ethernet = other.copy(
            handle = 40L,
            transportRank = UnderlyingNetworkSelector.TRANSPORT_RANK_ETHERNET
        )
        assertEquals(40L, UnderlyingNetworkSelector.selectBestHandle(listOf(other, cellular, wifi, ethernet)))

        // Equal validation and transport rank -> stable tie-break by lowest handle regardless of order.
        val wifiLow = wifi.copy(handle = 12L)
        val wifiHigh = wifi.copy(handle = 99L)
        assertEquals(12L, UnderlyingNetworkSelector.selectBestHandle(listOf(wifiHigh, wifiLow)))
        assertEquals(12L, UnderlyingNetworkSelector.selectBestHandle(listOf(wifiLow, wifiHigh)))
    }
}
