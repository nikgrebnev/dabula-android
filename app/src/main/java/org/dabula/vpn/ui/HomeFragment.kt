package org.dabula.vpn.ui

import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.dabula.vpn.R
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.databinding.FragmentHomeBinding
import org.dabula.vpn.model.ExitEntry
import org.dabula.vpn.model.LiveStatsSnapshot
import org.dabula.vpn.model.MultiNodeStatus
import org.dabula.vpn.model.NetworkRuntimeStatus
import org.dabula.vpn.model.SplitMode
import org.dabula.vpn.model.StoredNetworkProfile
import org.dabula.vpn.model.TrafficFormatter
import org.dabula.vpn.model.VpnRuntimeState
import org.dabula.vpn.vpn.DabulaVpnService
import org.dabula.vpn.vpn.VpnStateBus

class HomeFragment : Fragment() {

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    private lateinit var store: ProfileStore
    private lateinit var exitsAdapter: HomeExitsAdapter

    private val host: MainHostActions?
        get() = activity as? MainHostActions

    private var optimisticSelection: Pair<String, String>? = null
    private var updatingRoutingToggle: Boolean = false
    private val clearOptimisticRunnable = Runnable {
        if (optimisticSelection != null) {
            optimisticSelection = null
            if (_binding != null) {
                renderAll()
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        store = ProfileStore.getInstance(requireContext())
        exitsAdapter = HomeExitsAdapter(::onExitSelected, ::openExitGroupSheet)

        childFragmentManager.setFragmentResultListener(
            ExitGroupBottomSheet.REQUEST_KEY,
            viewLifecycleOwner
        ) { _, result ->
            val allAllowed = result.getBoolean(ExitGroupBottomSheet.RESULT_ALL_ALLOWED, true)
            val count = result.getInt(ExitGroupBottomSheet.RESULT_SELECTED_COUNT, 0)
            renderAll()
            val b = _binding ?: return@setFragmentResultListener
            val msg = if (allAllowed) {
                getString(R.string.exit_group_saved_all)
            } else {
                getString(R.string.exit_group_saved_subset, count)
            }
            Snackbar.make(b.root, msg, Snackbar.LENGTH_SHORT).show()
        }

        binding.exitsRecyclerView.apply {
            layoutManager = LinearLayoutManager(requireContext())
            itemAnimator = null
            adapter = exitsAdapter
        }

        binding.networksPill.setOnClickListener {
            host?.openNetworksSheet()
        }
        binding.scanQrIconButton.setOnClickListener {
            host?.openQrScanner(addNetwork = false)
        }
        binding.onboardingScanButton.setOnClickListener {
            host?.openQrScanner(addNetwork = false)
        }
        binding.onboardingPasteOrGalleryButton.setOnClickListener {
            host?.openQrScanner(addNetwork = false)
        }
        binding.powerButton.setOnClickListener { btn ->
            btn.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            val state = VpnStateBus.state.value
            if (state.running || state.connecting) {
                host?.requestDisconnect()
            } else {
                host?.requestConnect()
            }
        }
        binding.liveSpeedRow.setOnClickListener {
            host?.navigateToTab(R.id.nav_stats)
        }
        binding.routingModeToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || updatingRoutingToggle) return@addOnButtonCheckedListener
            val includeOnly = checkedId == R.id.modeSelectedAppsButton
            onRoutingModeToggled(includeOnly)
        }
        binding.routingModeSummaryRow.setOnClickListener {
            host?.navigateToTab(R.id.nav_apps)
        }

        observeRuntimeFlows()
        renderAll()
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null && !isHidden) {
            renderAll()
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && _binding != null) {
            renderAll()
        }
    }

    override fun onDestroyView() {
        view?.removeCallbacks(clearOptimisticRunnable)
        _binding = null
        super.onDestroyView()
    }

    fun refreshNetworks() {
        if (_binding != null) {
            renderAll()
        }
    }

    private fun observeRuntimeFlows() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(
                        VpnStateBus.state,
                        VpnStateBus.multiNodeStatus,
                        VpnStateBus.pinnedExits
                    ) { state, multiStatus, pinnedExits ->
                        Triple(state, multiStatus, pinnedExits)
                    }
                        .distinctUntilChanged()
                        .collect { (state, _, _) ->
                            if (!state.running && !state.connecting) {
                                optimisticSelection = null
                                view?.removeCallbacks(clearOptimisticRunnable)
                            } else {
                                reconcileOptimisticSelection()
                            }
                            renderAll()
                        }
                }
                launch {
                    VpnStateBus.liveStats.collect { snapshot ->
                        renderLiveSpeed(VpnStateBus.state.value, snapshot)
                    }
                }
            }
        }
    }

    private fun reconcileOptimisticSelection() {
        val pending = optimisticSelection ?: return
        val (netId, desiredExitIp) = pending
        val state = VpnStateBus.state.value
        if (!state.running) {
            optimisticSelection = null
            view?.removeCallbacks(clearOptimisticRunnable)
            return
        }
        val pinnedIp = VpnStateBus.pinnedExits.value[netId].orEmpty()
        if (pinnedIp == desiredExitIp) {
            optimisticSelection = null
            view?.removeCallbacks(clearOptimisticRunnable)
        }
    }

    private fun onExitSelected(networkId: String, exitIp: String) {
        val b = _binding ?: return
        val ctx = requireContext()

        val state = VpnStateBus.state.value
        if (state.running) {
            val currentDefaultId = store.getDefaultNetworkId()
            val effectivePinned = if (optimisticSelection?.first == networkId) {
                optimisticSelection!!.second
            } else {
                VpnStateBus.pinnedExits.value[networkId].orEmpty()
            }
            if (networkId == currentDefaultId && effectivePinned == exitIp) {
                return
            }
            b.root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            optimisticSelection = networkId to exitIp
            view?.removeCallbacks(clearOptimisticRunnable)
            view?.postDelayed(clearOptimisticRunnable, OPTIMISTIC_CLEAR_TIMEOUT_MS)
            if (networkId != currentDefaultId) {
                store.setDefaultNetworkId(networkId)
                DabulaVpnService.setDefaultNetwork(ctx, networkId)
            }
            DabulaVpnService.selectExit(ctx, exitIp, networkId)
            renderAll()

            val message = if (exitIp.isBlank()) {
                getString(R.string.home_exit_switched_auto)
            } else {
                val exitLabel = resolveExitDisplayName(networkId, exitIp)
                getString(R.string.home_exit_switched, exitLabel)
            }
            Snackbar.make(b.root, message, Snackbar.LENGTH_SHORT).show()
        } else {
            b.root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            val currentDefaultId = store.getDefaultNetworkId()
            val cleanExitIp = exitIp.trim()
            if (networkId != currentDefaultId) {
                store.setDefaultNetworkId(networkId)
            }
            store.setPreferredExit(networkId, cleanExitIp)
            renderAll()
            val message = if (cleanExitIp.isEmpty()) {
                getString(R.string.home_exit_switched_auto)
            } else {
                val exitLabel = resolveExitDisplayName(networkId, cleanExitIp)
                getString(R.string.home_exit_switched, exitLabel)
            }
            val snackbar = Snackbar.make(b.root, message, Snackbar.LENGTH_SHORT)
            if (!state.connecting) {
                snackbar.setAction(R.string.connect) { host?.requestConnect() }
            }
            snackbar.show()
        }
    }

    private fun openExitGroupSheet(networkId: String) {
        if (childFragmentManager.findFragmentByTag(TAG_EXIT_GROUP_SHEET) != null) return
        ExitGroupBottomSheet.newInstance(networkId)
            .show(childFragmentManager, TAG_EXIT_GROUP_SHEET)
    }

    private fun resolveExitDisplayName(networkId: String, exitIp: String): String {
        val runtimeExit = VpnStateBus.multiNodeStatus.value
            ?.findNetwork(networkId)
            ?.exits
            ?.firstOrNull { it.ip == exitIp }
        if (runtimeExit != null && runtimeExit.name.isNotBlank()) {
            return runtimeExit.name.trim()
        }
        val cachedExit = store.loadNetworks()
            .firstOrNull { it.id == networkId }
            ?.cachedExits
            ?.firstOrNull { it.ip == exitIp }
        if (cachedExit != null && cachedExit.name.isNotBlank()) {
            return cachedExit.name.trim()
        }
        return exitIp
    }

    private fun renderAll() {
        val b = _binding ?: return
        val ctx = requireContext()
        val networks = store.loadNetworks()
        val state = VpnStateBus.state.value
        val multiStatus = VpnStateBus.multiNodeStatus.value
        val pinnedExits = VpnStateBus.pinnedExits.value

        if (networks.isEmpty()) {
            b.networksPillLabel.text = getString(R.string.home_networks_pill_none)
            b.onboardingContainer.visibility = View.VISIBLE
            b.homeScrollView.visibility = View.GONE
            return
        }

        b.onboardingContainer.visibility = View.GONE
        b.homeScrollView.visibility = View.VISIBLE

        val enabledNetworks = networks.filter { it.enabled }
        val defaultId = store.getDefaultNetworkId()
        val defaultNet = networks.firstOrNull { it.id == defaultId }
            ?: enabledNetworks.firstOrNull()
            ?: networks.first()
        val defaultNetName = displayNetworkName(defaultNet)

        b.networksPillLabel.text = if (networks.size <= 1) {
            defaultNetName
        } else {
            getString(R.string.home_networks_pill_multi, defaultNetName, enabledNetworks.size)
        }

        val errorMsg = state.lastError?.takeIf { it.isNotBlank() } ?: store.storageError
        if (errorMsg != null) {
            b.errorBannerCard.visibility = View.VISIBLE
            b.errorBannerText.text = errorMsg
        } else {
            b.errorBannerCard.visibility = View.GONE
        }

        renderHeroCard(
            state = state,
            multiStatus = multiStatus,
            pinnedExits = pinnedExits,
            networks = networks,
            defaultNetId = defaultNet.id,
            defaultNetName = defaultNetName
        )
        renderLiveSpeed(state, VpnStateBus.liveStats.value)
        renderRoutingModeCard()

        b.exitsHintText.visibility = if (state.running) View.GONE else View.VISIBLE

        if (enabledNetworks.isEmpty()) {
            b.exitGroupButton.visibility = View.GONE
            b.exitsRecyclerView.visibility = View.GONE
            b.noExitsText.visibility = View.VISIBLE
            b.noExitsText.setText(R.string.networks_none_enabled_prompt)
            exitsAdapter.submitList(emptyList())
            return
        }

        val showHeaders = enabledNetworks.size >= 2
        if (enabledNetworks.size == 1) {
            val singleNet = enabledNetworks.first()
            val singleRuntimeNet = multiStatus?.findNetwork(singleNet.id)
            val singleExits = singleRuntimeNet?.exits?.takeIf { it.isNotEmpty() } ?: singleNet.cachedExits
            val singlePoolSet = singleNet.exitPool
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
            val singlePoolSize = if (singlePoolSet.isEmpty()) {
                0
            } else {
                singleExits.count { it.ip in singlePoolSet }
            }
            b.exitGroupButton.visibility = View.VISIBLE
            b.exitGroupButton.text = if (singlePoolSize in 1 until singleExits.size) {
                getString(R.string.home_exit_group_button_count, singlePoolSize, singleExits.size)
            } else {
                getString(R.string.home_exit_group_button)
            }
            b.exitGroupButton.setOnClickListener {
                openExitGroupSheet(singleNet.id)
            }
        } else {
            b.exitGroupButton.visibility = View.GONE
        }

        val rows = ArrayList<HomeExitRow>()
        var totalDiscoveredExits = 0

        for (net in enabledNetworks) {
            val runtimeNet = multiStatus?.findNetwork(net.id)
            val rawExits = runtimeNet?.exits?.takeIf { it.isNotEmpty() } ?: net.cachedExits
            val exits = sortExitsForDisplay(rawExits, net.exitPool)
            totalDiscoveredExits += exits.size

            val poolSet = net.exitPool
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
            val poolSize = if (poolSet.isEmpty()) 0 else exits.count { it.ip in poolSet }

            val netName = displayNetworkName(net)
            val netVpnIp = runtimeNet?.vpnIp?.takeIf { it.isNotBlank() } ?: net.vpnIp
            if (showHeaders) {
                rows.add(
                    HomeExitRow.NetworkHeader(
                        networkId = net.id,
                        name = netName,
                        isDefault = net.id == defaultId,
                        vpnIp = netVpnIp,
                        poolSize = poolSize,
                        totalExits = exits.size
                    )
                )
            }

            val pinnedIp = when {
                optimisticSelection?.first == net.id -> optimisticSelection!!.second
                state.running -> pinnedExits[net.id].orEmpty()
                else -> net.preferredExitIp.trim()
            }
            val isAutoSelected = pinnedIp.isBlank()
            val activeExitIp = if (state.running) runtimeNet?.activeExit.orEmpty() else ""
            val activeEntry = exits.firstOrNull { it.ip == activeExitIp }
            val activeExitLabel = activeEntry?.name?.takeIf { it.isNotBlank() }
                ?: runtimeNet?.activeExitName?.takeIf { it.isNotBlank() }
                ?: activeExitIp.takeIf { it.isNotBlank() }
            val activeRttMs = activeEntry?.rttMs?.takeIf { activeEntry.healthy && it > 0.0 }

            rows.add(
                HomeExitRow.AutoOption(
                    networkId = net.id,
                    isSelected = isAutoSelected,
                    activeExitLabel = activeExitLabel,
                    activeRttMs = activeRttMs,
                    enabled = state.running,
                    poolSize = poolSize,
                    totalExits = exits.size
                )
            )

            for (exit in exits) {
                val isSelected = !isAutoSelected && pinnedIp == exit.ip
                val isActiveBadge = shouldShowActiveExitBadge(
                    running = state.running,
                    exitIp = exit.ip,
                    activeExitIp = activeExitIp,
                    pinnedIp = pinnedIp
                )
                val inGroup = poolSet.isEmpty() || exit.ip in poolSet
                rows.add(
                    HomeExitRow.ExitItem(
                        networkId = net.id,
                        exit = exit,
                        isSelected = isSelected,
                        isActiveUnderAuto = isActiveBadge,
                        connected = state.running,
                        inExitGroup = inGroup,
                        isAutoMode = isAutoSelected
                    )
                )
            }
        }

        b.exitsRecyclerView.visibility = View.VISIBLE
        exitsAdapter.submitList(rows)

        if (state.running && totalDiscoveredExits == 0) {
            b.noExitsText.visibility = View.VISIBLE
            b.noExitsText.setText(R.string.home_no_exits_yet)
        } else {
            b.noExitsText.visibility = View.GONE
        }

        // Keep ctx used cleanly for lint/readability
        if (b.powerButton.contentDescription.isNullOrEmpty()) {
            b.powerButton.contentDescription = ctx.getString(R.string.connect)
        }
    }

    private fun renderHeroCard(
        state: VpnRuntimeState,
        multiStatus: MultiNodeStatus?,
        pinnedExits: Map<String, String>,
        networks: List<StoredNetworkProfile>,
        defaultNetId: String,
        defaultNetName: String
    ) {
        val b = _binding ?: return
        val ctx = requireContext()

        val surfaceContainer = ContextCompat.getColor(ctx, R.color.dabula_surface_container)
        val outlineVariant = ContextCompat.getColor(ctx, R.color.dabula_outline_variant)
        val connectedColor = ContextCompat.getColor(ctx, R.color.dabula_status_connected)
        val connectingColor = ContextCompat.getColor(ctx, R.color.dabula_status_connecting)
        val primaryColor = ContextCompat.getColor(ctx, R.color.dabula_primary)

        when {
            state.running -> {
                b.powerButton.setCardBackgroundColor(connectedColor)
                b.powerButton.contentDescription = getString(R.string.home_tap_to_disconnect)
                b.heroCard.setCardBackgroundColor(
                    ColorUtils.blendARGB(surfaceContainer, connectedColor, 0.08f)
                )
                b.heroCard.strokeColor =
                    ColorUtils.blendARGB(outlineVariant, connectedColor, 0.40f)
                b.heroStatusTitle.text = getString(R.string.home_protected)

                val runtimePrimary = multiStatus?.defaultOrPrimaryNetwork()
                val storedPrimary = runtimePrimary?.id?.let { id ->
                    networks.firstOrNull { it.id == id }
                }
                val primaryName = storedPrimary?.let(::displayNetworkName)
                    ?: runtimePrimary?.name?.takeIf { it.isNotBlank() }
                    ?: defaultNetName

                val activeExitIp = runtimePrimary?.activeExit?.takeIf { it.isNotBlank() }
                    ?: state.activeExit
                val activeExitFriendly = resolveHeroActiveExitLabel(
                    runtimePrimary = runtimePrimary,
                    activeExitIp = activeExitIp,
                    fallbackStateExitIp = state.activeExit,
                    fallbackStateExitName = state.activeExitName
                )
                val activeEntry = runtimePrimary?.exits?.firstOrNull { it.ip == activeExitIp }
                    ?: state.exits.firstOrNull { it.ip == activeExitIp }
                val hopLabel = activeEntry?.let {
                    HomeExitsAdapter.formatHopLabel(
                        exit = it,
                        connected = state.running,
                        directLabel = getString(R.string.exit_path_direct),
                        viaTemplate = getString(R.string.exit_path_via)
                    )
                }

                val netId = runtimePrimary?.id?.takeIf { it.isNotBlank() } ?: defaultNetId
                val pinned = if (optimisticSelection?.first == netId) {
                    optimisticSelection!!.second
                } else {
                    pinnedExits[netId].orEmpty()
                }
                val isAuto = pinned.isBlank()

                b.heroSubtitle.text = formatHeroSubtitle(
                    activeExitFriendly = activeExitFriendly,
                    isAuto = isAuto,
                    autoLabel = getString(R.string.active_exit_auto),
                    hopLabel = hopLabel,
                    fallbackName = primaryName
                )

                val vpnIp = runtimePrimary?.vpnIp?.takeIf { it.isNotBlank() }
                    ?: state.vpnIp.takeIf { it.isNotBlank() }
                    ?: storedPrimary?.vpnIp.orEmpty()
                if (vpnIp.isNotBlank()) {
                    b.heroVpnIpPill.visibility = View.VISIBLE
                    b.heroVpnIpPill.text = vpnIp
                } else {
                    b.heroVpnIpPill.visibility = View.GONE
                }
            }
            state.connecting -> {
                b.powerButton.setCardBackgroundColor(connectingColor)
                b.powerButton.contentDescription = getString(R.string.home_tap_to_disconnect)
                b.heroCard.setCardBackgroundColor(
                    ColorUtils.blendARGB(surfaceContainer, connectingColor, 0.08f)
                )
                b.heroCard.strokeColor =
                    ColorUtils.blendARGB(outlineVariant, connectingColor, 0.40f)
                b.heroStatusTitle.text = getString(R.string.home_connecting)
                b.heroSubtitle.text = defaultNetName.ifBlank { getString(R.string.status_connecting) }
                b.heroVpnIpPill.visibility = View.GONE
            }
            else -> {
                b.powerButton.setCardBackgroundColor(primaryColor)
                b.powerButton.contentDescription = getString(R.string.home_tap_to_connect)
                b.heroCard.setCardBackgroundColor(surfaceContainer)
                b.heroCard.strokeColor = outlineVariant
                b.heroStatusTitle.text = getString(R.string.home_not_protected)
                b.heroSubtitle.text = if (defaultNetName.isNotBlank()) {
                    "$defaultNetName · ${getString(R.string.home_tap_to_connect)}"
                } else {
                    getString(R.string.home_tap_to_connect)
                }
                b.heroVpnIpPill.visibility = View.GONE
            }
        }
    }

    private fun renderRoutingModeCard() {
        val b = _binding ?: return
        val mode = store.getSplitMode()
        val isSelectedOnly = mode == SplitMode.INCLUDE_ONLY
        val excludedCount = store.getExcludedPackagesCount()
        val includedCount = store.getIncludedPackagesCount()

        updatingRoutingToggle = true
        try {
            b.routingModeToggle.check(
                if (isSelectedOnly) R.id.modeSelectedAppsButton else R.id.modeAllAppsButton
            )
        } finally {
            updatingRoutingToggle = false
        }

        b.modeAllAppsButton.text = getString(R.string.routing_mode_all_short)
        b.modeSelectedAppsButton.text = if (includedCount > 0) {
            "${getString(R.string.routing_mode_selected_short)} ($includedCount)"
        } else {
            getString(R.string.routing_mode_selected_short)
        }

        b.routingModeSummaryText.text = if (isSelectedOnly) {
            if (includedCount > 0) {
                getString(R.string.routing_mode_selected_summary, includedCount)
            } else {
                getString(R.string.routing_mode_selected_empty)
            }
        } else {
            if (excludedCount > 0) {
                getString(R.string.routing_mode_all_summary_excl, excludedCount)
            } else {
                getString(R.string.routing_mode_all_summary_none)
            }
        }
    }

    private fun onRoutingModeToggled(includeOnly: Boolean) {
        val b = _binding ?: return
        val currentlyIncludeOnly = store.getSplitMode() == SplitMode.INCLUDE_ONLY
        if (includeOnly == currentlyIncludeOnly) return

        b.routingModeToggle.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        val restored = runCatching {
            store.switchRoutingMode(includeOnly)
        }.getOrElse { err ->
            renderRoutingModeCard()
            Snackbar.make(b.root, err.message ?: "Storage error", Snackbar.LENGTH_SHORT).show()
            return
        }

        renderAll()
        val snackAnchor = activity?.findViewById<View>(R.id.fragmentContainer) ?: b.root
        val state = VpnStateBus.state.value
        if (includeOnly && restored.isEmpty()) {
            host?.navigateToTab(R.id.nav_apps)
            Snackbar.make(snackAnchor, R.string.routing_mode_pick_apps_toast, Snackbar.LENGTH_SHORT).show()
        } else if (state.running || state.connecting) {
            DabulaVpnService.reapplySplit(requireContext())
            val msgRes = if (includeOnly) {
                R.string.routing_mode_applied_selected
            } else {
                R.string.routing_mode_applied_all
            }
            Snackbar.make(snackAnchor, msgRes, Snackbar.LENGTH_SHORT).show()
        }
    }

    private fun renderLiveSpeed(state: VpnRuntimeState, snapshot: LiveStatsSnapshot?) {
        val b = _binding ?: return
        if (!state.running) {
            b.liveSpeedContainer.visibility = View.GONE
            return
        }
        b.liveSpeedContainer.visibility = View.VISIBLE
        val rxFormatted = TrafficFormatter.formatBps(snapshot?.totalRxBps ?: 0L)
        val txFormatted = TrafficFormatter.formatBps(snapshot?.totalTxBps ?: 0L)
        b.liveRxSpeedText.text = getString(R.string.stats_rx_format, rxFormatted)
        b.liveTxSpeedText.text = getString(R.string.stats_tx_format, txFormatted)
    }

    private fun displayNetworkName(net: StoredNetworkProfile): String {
        return net.name.ifBlank { net.certName.ifBlank { net.id } }
    }

    companion object {
        private const val OPTIMISTIC_CLEAR_TIMEOUT_MS = 3000L
        private const val TAG_EXIT_GROUP_SHEET = "exit_group_sheet"

        internal fun sortExitsForDisplay(
            exits: List<ExitEntry>,
            exitPool: List<String>
        ): List<ExitEntry> {
            val poolSet = exitPool
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
            if (poolSet.isEmpty()) return exits
            val (inGroup, outOfGroup) = exits.partition { it.ip.trim() in poolSet }
            return inGroup + outOfGroup
        }

        internal fun shouldShowActiveExitBadge(
            running: Boolean,
            exitIp: String,
            activeExitIp: String,
            pinnedIp: String
        ): Boolean {
            if (!running || activeExitIp.isBlank() || exitIp != activeExitIp) {
                return false
            }
            return pinnedIp.isBlank() || activeExitIp != pinnedIp
        }

        internal fun resolveHeroActiveExitLabel(
            runtimePrimary: NetworkRuntimeStatus?,
            activeExitIp: String,
            fallbackStateExitIp: String,
            fallbackStateExitName: String
        ): String {
            if (activeExitIp.isBlank()) return ""
            val entryName = runtimePrimary?.exits
                ?.firstOrNull { it.ip == activeExitIp }
                ?.name
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            if (entryName != null) return entryName
            val runtimeName = runtimePrimary?.activeExitName
                ?.trim()
                ?.takeIf { it.isNotEmpty() && runtimePrimary.activeExit == activeExitIp }
            if (runtimeName != null) return runtimeName
            val stateName = fallbackStateExitName
                .trim()
                .takeIf { it.isNotEmpty() && fallbackStateExitIp == activeExitIp }
            return stateName ?: activeExitIp
        }

        internal fun formatHeroSubtitle(
            activeExitFriendly: String,
            isAuto: Boolean,
            autoLabel: String,
            hopLabel: String?,
            fallbackName: String
        ): String {
            if (activeExitFriendly.isBlank()) return fallbackName
            val parts = ArrayList<String>(3)
            parts.add(activeExitFriendly)
            if (isAuto) parts.add(autoLabel)
            if (!hopLabel.isNullOrBlank()) parts.add(hopLabel)
            return parts.joinToString(" · ")
        }
    }
}
