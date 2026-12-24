package org.dabula.vpn.ui

import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.dabula.vpn.R
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.databinding.FragmentAppsBinding
import org.dabula.vpn.model.AppEntry
import org.dabula.vpn.model.AppNetworkRoute
import org.dabula.vpn.model.ExitEntry
import org.dabula.vpn.model.SplitMode
import org.dabula.vpn.model.VpnRuntimeState
import org.dabula.vpn.vpn.DabulaVpnService
import org.dabula.vpn.vpn.SplitTunnelConfig
import org.dabula.vpn.vpn.VpnStateBus

enum class AppRoutingKind {
    DEFAULT_VPN,
    DIRECT,
    CUSTOM
}

data class BypassSnapshot(
    val mode: SplitMode,
    val packages: Set<String>
) {
    fun normalized(): BypassSnapshot {
        val cleanPkgs = packages.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        val normalizedMode = if (mode == SplitMode.EXCLUDE_SELECTED && cleanPkgs.isEmpty()) {
            SplitMode.ALL
        } else {
            mode
        }
        val effectivePkgs = if (normalizedMode == SplitMode.ALL) emptySet() else cleanPkgs
        return BypassSnapshot(mode = normalizedMode, packages = effectivePkgs)
    }

    companion object {
        fun pendingChangeCount(applied: BypassSnapshot, current: BypassSnapshot): Int {
            val a = applied.normalized()
            val c = current.normalized()
            val diffCount = (a.packages - c.packages).size + (c.packages - a.packages).size
            return if (a.mode != c.mode) {
                maxOf(1, diffCount)
            } else {
                diffCount
            }
        }
    }
}

object AppsRoutingState {
    fun resolveRoutingKind(
        packageName: String,
        mode: SplitMode,
        selectedPackages: Set<String>,
        route: AppNetworkRoute,
        ownPackage: String
    ): AppRoutingKind {
        val routed = SplitTunnelConfig.isPackageRoutedThroughVpn(
            packageName = packageName,
            mode = mode,
            selectedPackages = selectedPackages,
            ownPackage = ownPackage
        )
        if (!routed) return AppRoutingKind.DIRECT
        return if (route.normalized().isDefault) {
            AppRoutingKind.DEFAULT_VPN
        } else {
            AppRoutingKind.CUSTOM
        }
    }

    fun applyRoutingTarget(
        currentMode: SplitMode,
        currentPackages: Set<String>,
        packageName: String,
        routedViaVpn: Boolean
    ): BypassSnapshot {
        val cleanPkg = packageName.trim()
        if (cleanPkg.isEmpty()) {
            return BypassSnapshot(currentMode, currentPackages).normalized()
        }
        return if (currentMode == SplitMode.INCLUDE_ONLY) {
            val nextPkgs = if (routedViaVpn) {
                currentPackages + cleanPkg
            } else {
                currentPackages - cleanPkg
            }
            BypassSnapshot(SplitMode.INCLUDE_ONLY, nextPkgs).normalized()
        } else {
            val nextPkgs = if (routedViaVpn) {
                currentPackages - cleanPkg
            } else {
                currentPackages + cleanPkg
            }
            val nextMode = if (nextPkgs.isEmpty()) {
                SplitMode.ALL
            } else {
                SplitMode.EXCLUDE_SELECTED
            }
            BypassSnapshot(nextMode, nextPkgs).normalized()
        }
    }
}

class AppsFragment : Fragment() {

    private var _binding: FragmentAppsBinding? = null
    private val binding get() = _binding!!

    private lateinit var store: ProfileStore
    private lateinit var adapter: AppsAdapter

    private var allInstalledApps: List<AppEntry> = emptyList()
    private var currentExits: List<ExitEntry> = emptyList()
    private var cachedMultiExitNames: Map<String, String> = emptyMap()
    private var searchQuery: String = ""
    private var activeFilter: FilterTab = FilterTab.ALL
    private var appliedBypassSnapshot: BypassSnapshot = BypassSnapshot(SplitMode.ALL, emptySet())
    private var renderJob: Job? = null
    private var updatingModeToggle: Boolean = false

    private data class StateRenderKey(
        val running: Boolean,
        val connecting: Boolean,
        val exitNames: Map<String, String>
    )

    private enum class FilterTab {
        ALL,
        MODIFIED,
        DIRECT,
        CUSTOM
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAppsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val context = requireContext()
        store = ProfileStore.getInstance(context)
        appliedBypassSnapshot = resolveAppliedBypassSnapshot()

        adapter = AppsAdapter(
            packageManager = context.packageManager,
            coroutineScope = viewLifecycleOwner.lifecycleScope,
            onRowClick = { app ->
                openRouteSheet(app)
            }
        )

        binding.appsRecyclerView.layoutManager = LinearLayoutManager(context)
        binding.appsRecyclerView.adapter = adapter

        childFragmentManager.setFragmentResultListener(
            AppRouteBottomSheet.REQUEST_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            handleRouteSheetResult(bundle)
        }

        binding.moreOptionsButton.setOnClickListener { showOptionsMenu() }
        binding.appsModeToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || updatingModeToggle) return@addOnButtonCheckedListener
            val includeOnly = checkedId == R.id.appsModeSelectedButton
            switchRoutingMode(includeOnly)
        }

        binding.applyBypassUndoButton.setOnClickListener { discardPendingBypassChanges() }
        binding.applyBypassApplyButton.setOnClickListener { applyPendingBypassChanges() }

        binding.filterChipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val nextFilter = when (checkedIds.firstOrNull()) {
                R.id.chipFilterModified -> FilterTab.MODIFIED
                R.id.chipFilterDirect -> FilterTab.DIRECT
                R.id.chipFilterCustom -> FilterTab.CUSTOM
                else -> FilterTab.ALL
            }
            if (nextFilter != activeFilter) {
                activeFilter = nextFilter
                renderFilteredList()
            }
        }

        binding.searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                renderFilteredList()
            }

            override fun afterTextChanged(s: Editable?) = Unit
        })

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    VpnStateBus.state
                        .map { state ->
                            val exitNames = buildMap {
                                state.exits.forEach { exit ->
                                    val name = exit.name.trim()
                                    if (exit.ip.isNotBlank() && name.isNotEmpty()) {
                                        put(exit.ip, name)
                                    }
                                }
                            }
                            StateRenderKey(
                                running = state.running,
                                connecting = state.connecting,
                                exitNames = exitNames
                            )
                        }
                        .distinctUntilChanged()
                        .collect {
                            val state = VpnStateBus.state.value
                            currentExits = state.exits.ifEmpty {
                                store.getProfileSummary()?.exits ?: emptyList()
                            }
                            appliedBypassSnapshot = resolveAppliedBypassSnapshot(state)
                            updateModeToggle()
                            updatePendingBypassBar()
                            renderFilteredList()
                        }
                }
                launch {
                    VpnStateBus.appliedSplitConfig.collect {
                        appliedBypassSnapshot = resolveAppliedBypassSnapshot()
                        updateModeToggle()
                        updatePendingBypassBar()
                    }
                }
                launch {
                    VpnStateBus.multiNodeStatus
                        .map { status ->
                            buildMap {
                                status?.networks?.forEach { net ->
                                    net.exits.forEach { exit ->
                                        val name = exit.name.trim()
                                        if (exit.ip.isNotBlank() && name.isNotEmpty()) {
                                            put(exit.ip, name)
                                        }
                                    }
                                }
                            }
                        }
                        .distinctUntilChanged()
                        .collect { exitNames ->
                            cachedMultiExitNames = exitNames
                            renderFilteredList()
                        }
                }
            }
        }

        updateModeToggle()
        updatePendingBypassBar()
        loadInstalledApps()
    }

    override fun onResume() {
        super.onResume()
        refreshFromHost()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) {
            refreshFromHost()
        }
    }

    override fun onDestroyView() {
        renderJob?.cancel()
        renderJob = null
        _binding = null
        super.onDestroyView()
    }

    fun hasPendingBypassChanges(): Boolean {
        if (!::store.isInitialized) return false
        val state = VpnStateBus.state.value
        if (!state.running && !state.connecting) return false
        return BypassSnapshot.pendingChangeCount(appliedBypassSnapshot, readCurrentBypassSnapshot()) > 0
    }

    fun applyPendingBypassChanges() {
        if (!::store.isInitialized) return
        val current = readCurrentBypassSnapshot()
        if (current.mode == SplitMode.INCLUDE_ONLY && current.packages.isEmpty() && _binding != null) {
            Snackbar.make(binding.root, R.string.include_mode_empty_warning, Snackbar.LENGTH_LONG).show()
        }
        val state = VpnStateBus.state.value
        if (state.running || state.connecting) {
            DabulaVpnService.reapplySplit(requireContext())
        }
        appliedBypassSnapshot = current
        updatePendingBypassBar()
    }

    fun discardPendingBypassChanges() {
        if (!::store.isInitialized) return
        val applied = appliedBypassSnapshot.normalized()
        runCatching {
            store.setSplitMode(applied.mode)
            store.setSelectedPackages(applied.packages)
        }.onFailure { err ->
            showErrorSnackbar(err.message ?: "Storage error")
            return
        }
        updateModeToggle()
        updatePendingBypassBar()
        renderFilteredList()
    }

    fun refreshFromHost() {
        if (_binding == null || !::store.isInitialized) return
        currentExits = VpnStateBus.state.value.exits.ifEmpty {
            store.getProfileSummary()?.exits ?: emptyList()
        }
        appliedBypassSnapshot = resolveAppliedBypassSnapshot()
        updateModeToggle()
        updatePendingBypassBar()
        renderFilteredList()
    }

    private fun resolveAppliedBypassSnapshot(
        state: VpnRuntimeState = VpnStateBus.state.value
    ): BypassSnapshot {
        if (state.running || state.connecting) {
            val applied = VpnStateBus.appliedSplitConfig.value
            if (applied != null) {
                return BypassSnapshot(mode = applied.first, packages = applied.second).normalized()
            }
        }
        return readCurrentBypassSnapshot()
    }

    private fun readCurrentBypassSnapshot(): BypassSnapshot {
        return BypassSnapshot(
            mode = store.getSplitMode(),
            packages = store.getSelectedPackages()
        ).normalized()
    }

    private fun showOptionsMenu() {
        val popup = PopupMenu(requireContext(), binding.moreOptionsButton)
        val showSystem = store.getShowSystemApps()

        popup.menu.add(Menu.NONE, MENU_SYSTEM_APPS, 0, R.string.apps_menu_system).apply {
            isCheckable = true
            isChecked = showSystem
        }

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_SYSTEM_APPS -> {
                    runCatching {
                        store.setShowSystemApps(!store.getShowSystemApps())
                    }.onFailure { err ->
                        showErrorSnackbar(err.message ?: "Storage error")
                    }.onSuccess {
                        renderFilteredList()
                    }
                    true
                }

                else -> false
            }
        }
        popup.show()
    }

    private fun switchRoutingMode(includeOnly: Boolean) {
        val currentlyIncludeOnly = store.getSplitMode() == SplitMode.INCLUDE_ONLY
        if (currentlyIncludeOnly == includeOnly) return
        runCatching {
            store.switchRoutingMode(includeOnly)
        }.onFailure { err ->
            updateModeToggle()
            showErrorSnackbar(err.message ?: "Storage error")
            return
        }
        val state = VpnStateBus.state.value
        if (!state.running && !state.connecting) {
            appliedBypassSnapshot = readCurrentBypassSnapshot()
        }
        updateModeToggle()
        updatePendingBypassBar()
        renderFilteredList()
    }

    private fun updateModeToggle() {
        if (_binding == null || !::store.isInitialized) return
        val isIncludeOnly = store.getSplitMode() == SplitMode.INCLUDE_ONLY
        val includedCount = store.getIncludedPackagesCount()
        updatingModeToggle = true
        try {
            binding.appsModeToggle.check(
                if (isIncludeOnly) R.id.appsModeSelectedButton else R.id.appsModeAllButton
            )
        } finally {
            updatingModeToggle = false
        }
        binding.appsModeAllButton.text = getString(R.string.routing_mode_all_short)
        binding.appsModeSelectedButton.text = if (includedCount > 0) {
            "${getString(R.string.routing_mode_selected_short)} ($includedCount)"
        } else {
            getString(R.string.routing_mode_selected_short)
        }
    }

    private fun updatePendingBypassBar() {
        if (_binding == null || !::store.isInitialized) return
        val state = VpnStateBus.state.value
        if (!state.running && !state.connecting) {
            binding.applyBypassBar.visibility = View.GONE
            return
        }
        val pendingCount = BypassSnapshot.pendingChangeCount(
            applied = appliedBypassSnapshot,
            current = readCurrentBypassSnapshot()
        )
        if (pendingCount <= 0) {
            binding.applyBypassBar.visibility = View.GONE
        } else {
            binding.applyBypassBar.visibility = View.VISIBLE
            binding.applyBypassText.text = if (pendingCount == 1) {
                getString(R.string.apps_pending_changes_one)
            } else {
                getString(R.string.apps_pending_changes_many, pendingCount)
            }
        }
    }

    private fun openRouteSheet(app: AppEntry) {
        if (childFragmentManager.findFragmentByTag(AppRouteBottomSheet.TAG) != null) return
        val sharedPeers = allInstalledApps
            .asSequence()
            .filter { it.uid == app.uid && it.packageName != app.packageName }
            .map { it.label }
            .sortedBy { it.lowercase() }
            .toList()
        AppRouteBottomSheet.newInstance(app, sharedPeers)
            .show(childFragmentManager, AppRouteBottomSheet.TAG)
    }

    private fun handleRouteSheetResult(bundle: Bundle) {
        val pkg = bundle.getString(AppRouteBottomSheet.RESULT_PACKAGE_NAME)?.trim().orEmpty()
        if (pkg.isEmpty()) return
        val option = bundle.getString(AppRouteBottomSheet.RESULT_OPTION).orEmpty()
        val networkId = bundle.getString(AppRouteBottomSheet.RESULT_NETWORK_ID).orEmpty()
        val exits = bundle.getStringArrayList(AppRouteBottomSheet.RESULT_EXITS).orEmpty()

        when (option) {
            AppRouteBottomSheet.OPTION_DEFAULT -> {
                val bypassChanged = persistSplitTarget(pkg, routedViaVpn = true)
                val routeChanged = persistAppRoute(pkg, AppNetworkRoute())
                if (routeChanged && VpnStateBus.state.value.running) {
                    DabulaVpnService.reloadRoutes(requireContext())
                }
                finalizeRouteEdit(bypassChanged, routeUpdatedLive = routeChanged && !bypassChanged)
            }

            AppRouteBottomSheet.OPTION_DIRECT -> {
                val bypassChanged = persistSplitTarget(pkg, routedViaVpn = false)
                finalizeRouteEdit(bypassChanged, routeUpdatedLive = false)
            }

            AppRouteBottomSheet.OPTION_CUSTOM -> {
                val bypassChanged = persistSplitTarget(pkg, routedViaVpn = true)
                val newRoute = AppNetworkRoute(networkId = networkId, exits = exits).normalized()
                val routeChanged = persistAppRoute(pkg, newRoute)
                if (routeChanged && VpnStateBus.state.value.running) {
                    DabulaVpnService.reloadRoutes(requireContext())
                }
                finalizeRouteEdit(bypassChanged, routeUpdatedLive = routeChanged)
            }
        }
    }

    private fun persistSplitTarget(packageName: String, routedViaVpn: Boolean): Boolean {
        val before = readCurrentBypassSnapshot()
        val target = AppsRoutingState.applyRoutingTarget(
            currentMode = store.getSplitMode(),
            currentPackages = store.getSelectedPackages(),
            packageName = packageName,
            routedViaVpn = routedViaVpn
        )
        if (before == target) return false

        return runCatching {
            store.setSplitMode(target.mode)
            store.setSelectedPackages(target.packages)
            true
        }.getOrElse { err ->
            showErrorSnackbar(err.message ?: "Storage error")
            false
        }
    }

    private fun persistAppRoute(packageName: String, route: AppNetworkRoute): Boolean {
        val norm = route.normalized()
        return runCatching {
            val current = store.loadAppNetworkRoutes().toMutableMap()
            val existing = current[packageName]?.normalized() ?: AppNetworkRoute()
            if (existing == norm) {
                return@runCatching false
            }
            if (norm.isDefault) {
                current.remove(packageName)
            } else {
                current[packageName] = norm
            }
            store.saveAppNetworkRoutes(current)
            true
        }.getOrElse { err ->
            showErrorSnackbar(err.message ?: "Storage error")
            false
        }
    }

    private fun finalizeRouteEdit(bypassChanged: Boolean, routeUpdatedLive: Boolean) {
        val state = VpnStateBus.state.value
        if (!state.running && !state.connecting) {
            appliedBypassSnapshot = readCurrentBypassSnapshot()
        }
        updateModeToggle()
        updatePendingBypassBar()
        renderFilteredList()

        if (routeUpdatedLive && state.running && !bypassChanged && !hasPendingBypassChanges()) {
            Snackbar.make(binding.root, R.string.apps_route_updated_live, Snackbar.LENGTH_SHORT).show()
        }
    }

    private fun loadInstalledApps(forceRefresh: Boolean = false) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val cached = if (!forceRefresh) cachedApps else null
        if (cached != null && nowElapsed - cachedAppsTimestampMs in 0 until INSTALLED_APPS_CACHE_TTL_MS) {
            allInstalledApps = cached
            binding.appsLoading.visibility = View.GONE
            renderFilteredList()
            return
        }

        binding.appsLoading.visibility = View.VISIBLE
        val appContext = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val pm = appContext.packageManager
            val ownPkg = appContext.packageName
            val rawApps = withContext(Dispatchers.IO) {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
                    .asSequence()
                    .filter { it.packageName != ownPkg }
                    .map { info ->
                        val isSys = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                            (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                        val label = runCatching { pm.getApplicationLabel(info).toString() }
                            .getOrDefault(info.packageName)
                        AppEntry(
                            packageName = info.packageName,
                            label = label,
                            uid = info.uid,
                            isSystem = isSys,
                            labelLower = label.lowercase()
                        )
                    }
                    .toList()
            }
            val sortedApps = withContext(Dispatchers.Default) {
                rawApps.sortedWith(
                    compareBy<AppEntry> { it.labelLower }
                        .thenBy { it.packageName }
                )
            }
            cachedApps = sortedApps
            cachedAppsTimestampMs = SystemClock.elapsedRealtime()
            if (_binding == null) return@launch
            allInstalledApps = sortedApps
            binding.appsLoading.visibility = View.GONE
            renderFilteredList()
        }
    }

    private fun renderFilteredList() {
        if (_binding == null || !::store.isInitialized || !::adapter.isInitialized) return
        val ctx = context ?: return
        val ownPkg = ctx.packageName
        val mode = store.getSplitMode()
        val selectedPkgs = store.getSelectedPackages()
        val appRoutes = store.loadAppNetworkRoutes()
        val networks = store.loadNetworks()
        val showSystem = store.getShowSystemApps()
        val query = searchQuery.lowercase()
        val filter = activeFilter
        val appsSnapshot = allInstalledApps
        val exitsSnapshot = currentExits
        val multiExitNamesSnapshot = cachedMultiExitNames

        renderJob?.cancel()
        renderJob = viewLifecycleOwner.lifecycleScope.launch {
            val computed = withContext(Dispatchers.Default) {
                val networkNamesById = networks.associate { net ->
                    net.id to net.name.ifBlank { net.certName.ifBlank { net.id } }
                }

                val exitNamesByIp = linkedMapOf<String, String>()
                networks.forEach { net ->
                    net.cachedExits.forEach { exit ->
                        if (exit.name.isNotBlank()) exitNamesByIp[exit.ip] = exit.name
                    }
                }
                for (exit in exitsSnapshot) {
                    if (exit.name.isNotBlank()) exitNamesByIp[exit.ip] = exit.name
                }
                exitNamesByIp.putAll(multiExitNamesSnapshot)

                val allVisibleItems = appsSnapshot
                    .asSequence()
                    .filter { showSystem || !it.isSystem }
                    .filter {
                        query.isEmpty() ||
                            it.labelLower.contains(query) ||
                            it.packageName.lowercase().contains(query)
                    }
                    .map { app ->
                        val route = appRoutes[app.packageName] ?: AppNetworkRoute()
                        val kind = AppsRoutingState.resolveRoutingKind(
                            packageName = app.packageName,
                            mode = mode,
                            selectedPackages = selectedPkgs,
                            route = route,
                            ownPackage = ownPkg
                        )
                        AppsAdapter.RowItem(
                            app = app,
                            routingKind = kind,
                            route = route,
                            networkNamesById = networkNamesById,
                            exitNamesByIp = exitNamesByIp
                        )
                    }
                    .toList()

                val isWhitelist = mode == SplitMode.INCLUDE_ONLY
                val modifiedOrVpnCount = if (isWhitelist) {
                    allVisibleItems.count { it.routingKind != AppRoutingKind.DIRECT }
                } else {
                    allVisibleItems.count { it.routingKind != AppRoutingKind.DEFAULT_VPN }
                }

                val filteredRows = allVisibleItems
                    .asSequence()
                    .filter { item ->
                        when (filter) {
                            FilterTab.ALL -> true
                            FilterTab.MODIFIED -> if (isWhitelist) {
                                item.routingKind != AppRoutingKind.DIRECT
                            } else {
                                item.routingKind != AppRoutingKind.DEFAULT_VPN
                            }

                            FilterTab.DIRECT -> item.routingKind == AppRoutingKind.DIRECT
                            FilterTab.CUSTOM -> item.routingKind == AppRoutingKind.CUSTOM
                        }
                    }
                    .sortedWith(
                        compareBy<AppsAdapter.RowItem> { it.app.labelLower }
                            .thenBy { it.app.packageName }
                    )
                    .toList()

                Triple(isWhitelist, modifiedOrVpnCount, filteredRows)
            }

            val b = _binding ?: return@launch
            val (isWhitelist, modifiedOrVpnCount, filteredRows) = computed
            b.chipFilterModified.text = if (isWhitelist) {
                getString(R.string.apps_filter_vpn, modifiedOrVpnCount)
            } else {
                getString(R.string.apps_filter_modified, modifiedOrVpnCount)
            }
            adapter.submitList(filteredRows)
            b.appsCountText.text = getString(R.string.apps_count, filteredRows.size)
        }
    }

    private fun showErrorSnackbar(message: String) {
        if (_binding != null) {
            Snackbar.make(binding.root, message, Snackbar.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val MENU_SYSTEM_APPS = 1
        private const val INSTALLED_APPS_CACHE_TTL_MS = 60_000L

        @Volatile
        private var cachedApps: List<AppEntry>? = null

        @Volatile
        private var cachedAppsTimestampMs: Long = 0L
    }
}
