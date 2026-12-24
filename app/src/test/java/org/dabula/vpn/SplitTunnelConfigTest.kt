package org.dabula.vpn

import org.dabula.vpn.model.SplitMode
import org.dabula.vpn.vpn.SplitTunnelConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitTunnelConfigTest {

    private val ownPkg = "org.dabula.vpn"

    @Test
    fun allModeAlwaysDisallowsOwnPackage() {
        val plan = SplitTunnelConfig.plan(
            mode = SplitMode.ALL,
            selectedPackages = setOf("com.example.browser"),
            ownPackage = ownPkg
        )

        assertTrue(plan.allowedPackages.isEmpty())
        assertEquals(listOf(ownPkg), plan.disallowedPackages)
        assertFalse(plan.emptyIncludeFallback)
        assertFalse(
            SplitTunnelConfig.isPackageRoutedThroughVpn(
                ownPkg,
                SplitMode.ALL,
                emptySet(),
                ownPkg
            )
        )
        assertTrue(
            SplitTunnelConfig.isPackageRoutedThroughVpn(
                "com.example.browser",
                SplitMode.ALL,
                emptySet(),
                ownPkg
            )
        )
    }

    @Test
    fun excludeSelectedDisallowsSelectedAndOwnPackage() {
        val selected = setOf("com.example.bank", "com.example.maps")
        val plan = SplitTunnelConfig.plan(
            mode = SplitMode.EXCLUDE_SELECTED,
            selectedPackages = selected,
            ownPackage = ownPkg
        )

        assertTrue(plan.allowedPackages.isEmpty())
        assertEquals(
            listOf("com.example.bank", "com.example.maps", ownPkg),
            plan.disallowedPackages
        )
        assertFalse(
            SplitTunnelConfig.isPackageRoutedThroughVpn(
                "com.example.bank",
                SplitMode.EXCLUDE_SELECTED,
                selected,
                ownPkg
            )
        )
        assertFalse(
            SplitTunnelConfig.isPackageRoutedThroughVpn(
                ownPkg,
                SplitMode.EXCLUDE_SELECTED,
                selected,
                ownPkg
            )
        )
        assertTrue(
            SplitTunnelConfig.isPackageRoutedThroughVpn(
                "com.example.browser",
                SplitMode.EXCLUDE_SELECTED,
                selected,
                ownPkg
            )
        )
    }

    @Test
    fun includeOnlyExcludesOwnPackageEvenIfInSetOrEmpty() {
        val planWithApps = SplitTunnelConfig.plan(
            mode = SplitMode.INCLUDE_ONLY,
            selectedPackages = setOf(ownPkg, "com.example.browser", "com.example.mail"),
            ownPackage = ownPkg
        )
        assertEquals(listOf("com.example.browser", "com.example.mail"), planWithApps.allowedPackages)
        assertTrue(planWithApps.disallowedPackages.isEmpty())
        assertFalse(planWithApps.emptyIncludeFallback)
        assertFalse(
            SplitTunnelConfig.isPackageRoutedThroughVpn(
                ownPkg,
                SplitMode.INCLUDE_ONLY,
                setOf(ownPkg),
                ownPkg
            )
        )

        val emptyPlan = SplitTunnelConfig.plan(
            mode = SplitMode.INCLUDE_ONLY,
            selectedPackages = setOf(ownPkg),
            ownPackage = ownPkg
        )
        assertTrue(emptyPlan.allowedPackages.isEmpty())
        assertEquals(listOf(ownPkg), emptyPlan.disallowedPackages)
        assertTrue(emptyPlan.emptyIncludeFallback)
    }

    @Test
    fun detectsIpv4AndIpv6PrefixLengths() {
        assertEquals(32, SplitTunnelConfig.addressPrefixLength("10.99.0.42"))
        assertEquals(128, SplitTunnelConfig.addressPrefixLength("fd00::42"))
    }

    @Test
    fun buildsIpv4TunPlanWithIpv6SinkholePreventingBypass() {
        val plan = SplitTunnelConfig.buildTunAddressPlan("10.99.0.42")
        assertEquals(
            listOf("10.99.0.42" to 32, SplitTunnelConfig.IPV6_SINKHOLE_ULA to 128),
            plan.addresses
        )
        assertEquals(
            listOf("0.0.0.0" to 0, "::" to 0),
            plan.routes
        )
        assertEquals(listOf("1.1.1.1", "8.8.8.8"), plan.dnsServers)
    }

    @Test
    fun buildsIpv6TunPlanWithIpv6RoutesAndDns() {
        val plan = SplitTunnelConfig.buildTunAddressPlan("fd00::42")
        assertEquals(listOf("fd00::42" to 128), plan.addresses)
        assertEquals(listOf("::" to 0), plan.routes)
        assertEquals(
            listOf("2606:4700:4700::1111", "2001:4860:4860::8888"),
            plan.dnsServers
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBlankVpnIpInTunPlan() {
        SplitTunnelConfig.buildTunAddressPlan("   ")
    }
}
