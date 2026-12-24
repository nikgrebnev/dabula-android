package org.dabula.vpn

import org.dabula.vpn.data.SplitModeMemory
import org.dabula.vpn.data.SplitTunnelMemoryState
import org.dabula.vpn.model.AppNetworkRoute
import org.dabula.vpn.model.SplitMode
import org.dabula.vpn.ui.AppRoutingKind
import org.dabula.vpn.ui.AppsRoutingState
import org.dabula.vpn.ui.BypassSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test

class AppsRoutingStateTest {

    private val ownPkg = "org.dabula.vpn"

    @Test
    fun allAndExcludeEmptyAreEquivalent() {
        val allEmpty = BypassSnapshot(SplitMode.ALL, emptySet())
        val allWithLeftovers = BypassSnapshot(SplitMode.ALL, setOf("com.example.browser"))
        val excludeEmpty = BypassSnapshot(SplitMode.EXCLUDE_SELECTED, emptySet())

        assertEquals(allEmpty.normalized(), excludeEmpty.normalized())
        assertEquals(allWithLeftovers.normalized(), excludeEmpty.normalized())
        assertEquals(0, BypassSnapshot.pendingChangeCount(allEmpty, excludeEmpty))
        assertEquals(0, BypassSnapshot.pendingChangeCount(excludeEmpty, allWithLeftovers))
    }

    @Test
    fun pendingChangeCountTracksTogglesAndReverts() {
        val applied = BypassSnapshot(SplitMode.ALL, emptySet())

        // Mark 1 app Direct -> 1 pending change
        val oneDirect = AppsRoutingState.applyRoutingTarget(
            currentMode = applied.mode,
            currentPackages = applied.packages,
            packageName = "com.example.bank",
            routedViaVpn = false
        )
        assertEquals(SplitMode.EXCLUDE_SELECTED, oneDirect.mode)
        assertEquals(setOf("com.example.bank"), oneDirect.packages)
        assertEquals(1, BypassSnapshot.pendingChangeCount(applied, oneDirect))

        // Revert that app back to Default VPN -> returns to normal ALL with 0 pending changes
        val reverted = AppsRoutingState.applyRoutingTarget(
            currentMode = oneDirect.mode,
            currentPackages = oneDirect.packages,
            packageName = "com.example.bank",
            routedViaVpn = true
        )
        assertEquals(SplitMode.ALL, reverted.mode)
        assertEquals(emptySet<String>(), reverted.packages)
        assertEquals(0, BypassSnapshot.pendingChangeCount(applied, reverted))
    }

    @Test
    fun pendingChangeCountCountsMultiplePackageDiffsAndModeChanges() {
        val applied = BypassSnapshot(SplitMode.EXCLUDE_SELECTED, setOf("com.a", "com.b"))
        val twoAdded = BypassSnapshot(SplitMode.EXCLUDE_SELECTED, setOf("com.a", "com.b", "com.c", "com.d"))
        assertEquals(2, BypassSnapshot.pendingChangeCount(applied, twoAdded))

        val swapped = BypassSnapshot(SplitMode.EXCLUDE_SELECTED, setOf("com.b", "com.c"))
        assertEquals(2, BypassSnapshot.pendingChangeCount(applied, swapped))

        // Toggling to Whitelist mode with empty set still counts at least 1 change
        val normalEmpty = BypassSnapshot(SplitMode.ALL, emptySet())
        val whitelistEmpty = BypassSnapshot(SplitMode.INCLUDE_ONLY, emptySet())
        assertEquals(1, BypassSnapshot.pendingChangeCount(normalEmpty, whitelistEmpty))
        assertEquals(1, BypassSnapshot.pendingChangeCount(whitelistEmpty, normalEmpty))

        // Switching from whitelist back to normal with differing packages sums differences
        val whitelistWithTwo = BypassSnapshot(SplitMode.INCLUDE_ONLY, setOf("com.x", "com.y"))
        assertEquals(2, BypassSnapshot.pendingChangeCount(normalEmpty, whitelistWithTwo))
    }

    @Test
    fun resolvesRoutingKindInNormalMode() {
        val customRoute = AppNetworkRoute(networkId = "net-2", exits = listOf("10.99.0.10"))

        assertEquals(
            AppRoutingKind.DEFAULT_VPN,
            AppsRoutingState.resolveRoutingKind(
                packageName = "com.example.browser",
                mode = SplitMode.ALL,
                selectedPackages = emptySet(),
                route = AppNetworkRoute(),
                ownPackage = ownPkg
            )
        )

        assertEquals(
            AppRoutingKind.CUSTOM,
            AppsRoutingState.resolveRoutingKind(
                packageName = "com.example.browser",
                mode = SplitMode.EXCLUDE_SELECTED,
                selectedPackages = setOf("com.example.bank"),
                route = customRoute,
                ownPackage = ownPkg
            )
        )

        // Direct bypass overrides custom route visually because app does not enter TUN
        assertEquals(
            AppRoutingKind.DIRECT,
            AppsRoutingState.resolveRoutingKind(
                packageName = "com.example.bank",
                mode = SplitMode.EXCLUDE_SELECTED,
                selectedPackages = setOf("com.example.bank"),
                route = customRoute,
                ownPackage = ownPkg
            )
        )

        // Own package is always Direct
        assertEquals(
            AppRoutingKind.DIRECT,
            AppsRoutingState.resolveRoutingKind(
                packageName = ownPkg,
                mode = SplitMode.ALL,
                selectedPackages = emptySet(),
                route = customRoute,
                ownPackage = ownPkg
            )
        )
    }

    @Test
    fun resolvesRoutingKindInWhitelistMode() {
        val selected = setOf("com.example.browser", "com.example.video")
        val customRoute = AppNetworkRoute(networkId = "", exits = listOf("10.99.0.11"))

        assertEquals(
            AppRoutingKind.DEFAULT_VPN,
            AppsRoutingState.resolveRoutingKind(
                packageName = "com.example.browser",
                mode = SplitMode.INCLUDE_ONLY,
                selectedPackages = selected,
                route = AppNetworkRoute(),
                ownPackage = ownPkg
            )
        )

        assertEquals(
            AppRoutingKind.CUSTOM,
            AppsRoutingState.resolveRoutingKind(
                packageName = "com.example.video",
                mode = SplitMode.INCLUDE_ONLY,
                selectedPackages = selected,
                route = customRoute,
                ownPackage = ownPkg
            )
        )

        assertEquals(
            AppRoutingKind.DIRECT,
            AppsRoutingState.resolveRoutingKind(
                packageName = "com.example.bank",
                mode = SplitMode.INCLUDE_ONLY,
                selectedPackages = selected,
                route = customRoute,
                ownPackage = ownPkg
            )
        )

        // Selecting a Direct app for Custom/Default VPN adds it to whitelist
        val promoted = AppsRoutingState.applyRoutingTarget(
            currentMode = SplitMode.INCLUDE_ONLY,
            currentPackages = selected,
            packageName = "com.example.bank",
            routedViaVpn = true
        )
        assertEquals(SplitMode.INCLUDE_ONLY, promoted.mode)
        assertEquals(setOf("com.example.browser", "com.example.video", "com.example.bank"), promoted.packages)
    }

    @Test
    fun switchModePreservesExcludedAndIncludedBucketsIndependently() {
        // Legacy user starts in EXCLUDE_SELECTED with two excluded apps, no dedicated bucket keys yet
        val legacyExclude = SplitTunnelMemoryState(
            mode = SplitMode.EXCLUDE_SELECTED,
            selectedPackages = setOf("com.example.bank", "com.example.gosuslugi"),
            excludedPackages = null,
            includedPackages = null
        )
        assertEquals(setOf("com.example.bank", "com.example.gosuslugi"), SplitModeMemory.resolveExcluded(legacyExclude))
        assertEquals(emptySet<String>(), SplitModeMemory.resolveIncluded(legacyExclude))

        // Switch to Selected-only: excluded list is preserved, included starts empty
        val (inIncludeEmpty, restoredIncludeEmpty) = SplitModeMemory.switchMode(legacyExclude, includeOnly = true)
        assertEquals(SplitMode.INCLUDE_ONLY, inIncludeEmpty.mode)
        assertEquals(emptySet<String>(), restoredIncludeEmpty)
        assertEquals(emptySet<String>(), inIncludeEmpty.selectedPackages)
        assertEquals(setOf("com.example.bank", "com.example.gosuslugi"), inIncludeEmpty.excludedPackages)

        // Pick apps for Selected-only mode
        val inIncludeWithApps = SplitModeMemory.withSelectedPackages(
            inIncludeEmpty,
            setOf("com.example.youtube", "com.example.telegram")
        )
        assertEquals(setOf("com.example.youtube", "com.example.telegram"), inIncludeWithApps.includedPackages)
        assertEquals(setOf("com.example.bank", "com.example.gosuslugi"), inIncludeWithApps.excludedPackages)

        // Switch back to All apps: restores excluded list and sets EXCLUDE_SELECTED
        val (backToExclude, restoredExclude) = SplitModeMemory.switchMode(inIncludeWithApps, includeOnly = false)
        assertEquals(SplitMode.EXCLUDE_SELECTED, backToExclude.mode)
        assertEquals(setOf("com.example.bank", "com.example.gosuslugi"), restoredExclude)
        assertEquals(setOf("com.example.bank", "com.example.gosuslugi"), backToExclude.selectedPackages)
        assertEquals(setOf("com.example.youtube", "com.example.telegram"), backToExclude.includedPackages)

        // Switch again to Selected-only: restores included apps!
        val (backToInclude, restoredInclude) = SplitModeMemory.switchMode(backToExclude, includeOnly = true)
        assertEquals(SplitMode.INCLUDE_ONLY, backToInclude.mode)
        assertEquals(setOf("com.example.youtube", "com.example.telegram"), restoredInclude)
        assertEquals(setOf("com.example.youtube", "com.example.telegram"), backToInclude.selectedPackages)
        assertEquals(setOf("com.example.bank", "com.example.gosuslugi"), backToInclude.excludedPackages)
    }

    @Test
    fun switchModeHandlesEmptyExcludedAsAllAndLegacyIncludeSeed() {
        val legacyInclude = SplitTunnelMemoryState(
            mode = SplitMode.INCLUDE_ONLY,
            selectedPackages = setOf("com.example.browser"),
            excludedPackages = null,
            includedPackages = null
        )
        val (toAll, restoredAll) = SplitModeMemory.switchMode(legacyInclude, includeOnly = false)
        assertEquals(SplitMode.ALL, toAll.mode)
        assertEquals(emptySet<String>(), restoredAll)
        assertEquals(setOf("com.example.browser"), toAll.includedPackages)

        val (backToInclude, restoredInclude) = SplitModeMemory.switchMode(toAll, includeOnly = true)
        assertEquals(SplitMode.INCLUDE_ONLY, backToInclude.mode)
        assertEquals(setOf("com.example.browser"), restoredInclude)
    }
}
