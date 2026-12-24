package org.dabula.vpn.ui

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.RadioButton
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.dabula.vpn.R
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.databinding.DialogAppRouteBinding
import org.dabula.vpn.databinding.FragmentAppsBinding
import org.dabula.vpn.model.AppEntry
import org.dabula.vpn.model.AppNetworkRoute
import org.dabula.vpn.model.ExitEntry
import org.dabula.vpn.model.SplitMode
import org.dabula.vpn.vpn.DabulaVpnService
import org.dabula.vpn.vpn.VpnStateBus

class AppsFragment : Fragment() {

    private var _binding: FragmentAppsBinding? = null
    private val binding get() = _binding!!

    private lateinit var store: ProfileStore
    private lateinit var adapter: AppsAdapter

    private var allInstalledApps: List<AppEntry> = emptyList()
    private var currentExits: List<ExitEntry> = emptyList()
    private var splitDirty: Boolean = false
    private var searchQuery: String = ""
    private var ignoreChipChange: Boolean = false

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

        adapter = AppsAdapter(
            packageManager = context.packageManager,
            ownPackage = context.packageName,
            coroutineScope = viewLifecycleOwner.lifecycleScope,
            onToggleSplit = { app, selected ->
                runCatching {
                    store.toggleSelectedPackage(app.packageName, selected)
                }.onFailure { err ->
                    Snackbar.make(binding.root, err.message ?: "Storage error", Snackbar.LENGTH_SHORT).show()
                }.onSuccess {
                    markSplitDirtyIfRunning()
                }
                renderFilteredList()
            },
            onEditExits = { app ->
                showAppExitsDialog(app)
            }
        )

        binding.appsRecyclerView.layoutManager = LinearLayoutManager(context)
        binding.appsRecyclerView.adapter = adapter

        binding.apiNoticeText.visibility =
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) View.VISIBLE else View.GONE

        syncSplitChipsFromStore()
        binding.showSystemSwitch.isChecked = store.getShowSystemApps()

        binding.splitModeChips.setOnCheckedStateChangeListener { _, checkedIds ->
            if (ignoreChipChange) return@setOnCheckedStateChangeListener
            val mode = when (checkedIds.firstOrNull()) {
                R.id.chipModeExclude -> SplitMode.EXCLUDE_SELECTED
                R.id.chipModeInclude -> SplitMode.INCLUDE_ONLY
                else -> SplitMode.ALL
            }
            if (mode != store.getSplitMode()) {
                store.setSplitMode(mode)
                if (mode == SplitMode.INCLUDE_ONLY && store.getSelectedPackages().isEmpty()) {
                    Snackbar.make(
                        binding.root,
                        R.string.include_mode_empty_warning,
                        Snackbar.LENGTH_LONG
                    ).show()
                }
                markSplitDirtyIfRunning()
                renderFilteredList()
            }
        }

        binding.applySplitButton.setOnClickListener {
            splitDirty = false
            binding.applySplitBanner.visibility = View.GONE
            if (VpnStateBus.state.value.running) {
                DabulaVpnService.reapplySplit(requireContext())
            }
        }

        binding.showSystemSwitch.setOnCheckedChangeListener { _, isChecked ->
            store.setShowSystemApps(isChecked)
            renderFilteredList()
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
                    VpnStateBus.state.collect { state ->
                        currentExits = state.exits.ifEmpty {
                            store.getProfileSummary()?.exits ?: emptyList()
                        }
                        if (!state.running && splitDirty) {
                            splitDirty = false
                            binding.applySplitBanner.visibility = View.GONE
                        }
                        renderFilteredList()
                    }
                }
                launch {
                    VpnStateBus.multiNodeStatus.collect {
                        renderFilteredList()
                    }
                }
            }
        }

        loadInstalledApps()
    }

    override fun onResume() {
        super.onResume()
        currentExits = VpnStateBus.state.value.exits.ifEmpty {
            store.getProfileSummary()?.exits ?: emptyList()
        }
        renderFilteredList()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun syncSplitChipsFromStore() {
        ignoreChipChange = true
        val chipId = when (store.getSplitMode()) {
            SplitMode.ALL -> R.id.chipModeAll
            SplitMode.EXCLUDE_SELECTED -> R.id.chipModeExclude
            SplitMode.INCLUDE_ONLY -> R.id.chipModeInclude
        }
        binding.splitModeChips.check(chipId)
        ignoreChipChange = false
    }

    private fun markSplitDirtyIfRunning() {
        if (VpnStateBus.state.value.running) {
            splitDirty = true
            binding.applySplitBanner.visibility = View.VISIBLE
        }
    }

    private fun loadInstalledApps() {
        binding.appsLoading.visibility = View.VISIBLE
        viewLifecycleOwner.lifecycleScope.launch {
            val pm = requireContext().packageManager
            val ownPkg = requireContext().packageName
            val apps = withContext(Dispatchers.IO) {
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
                            isSystem = isSys
                        )
                    }
                    .toList()
            }
            if (_binding == null) return@launch
            allInstalledApps = apps
            binding.appsLoading.visibility = View.GONE
            renderFilteredList()
        }
    }

    private fun renderFilteredList() {
        if (_binding == null) return
        val mode = store.getSplitMode()
        val selectedPkgs = store.getSelectedPackages()
        val appRoutes = store.loadAppNetworkRoutes()
        val networks = store.loadNetworks()
        val networkNamesById = networks.associate { net ->
            net.id to net.name.ifBlank { net.certName.ifBlank { net.id } }
        }
        val showSystem = store.getShowSystemApps()
        val query = searchQuery.lowercase()

        val exitNamesByIp = linkedMapOf<String, String>()
        for (exit in currentExits) {
            if (exit.name.isNotBlank()) exitNamesByIp[exit.ip] = exit.name
        }
        VpnStateBus.multiNodeStatus.value?.networks?.forEach { net ->
            for (exit in net.exits) {
                if (exit.name.isNotBlank()) exitNamesByIp[exit.ip] = exit.name
            }
        }

        val rows = allInstalledApps
            .asSequence()
            .filter { showSystem || !it.isSystem }
            .filter {
                query.isEmpty() ||
                    it.label.lowercase().contains(query) ||
                    it.packageName.lowercase().contains(query)
            }
            .map { app ->
                AppsAdapter.RowItem(
                    app = app,
                    splitMode = mode,
                    splitSelected = app.packageName in selectedPkgs,
                    route = appRoutes[app.packageName] ?: AppNetworkRoute(),
                    networkNamesById = networkNamesById,
                    exitNamesByIp = exitNamesByIp
                )
            }
            .sortedWith(
                compareByDescending<AppsAdapter.RowItem> {
                    it.splitSelected || !it.route.isDefault
                }.thenBy { it.app.label.lowercase() }
            )
            .toList()

        adapter.submitList(rows)
        binding.appsCountText.text = getString(R.string.apps_count, rows.size)
    }

    private fun showAppExitsDialog(app: AppEntry) {
        val ctx = requireContext()
        val dialogBinding = DialogAppRouteBinding.inflate(LayoutInflater.from(ctx))
        val existingRoute = store.loadAppNetworkRoutes()[app.packageName] ?: AppNetworkRoute()
        val enabledNetworks = store.loadNetworks().filter { it.enabled }

        val storedNetworkId = existingRoute.networkId.trim()
        val hasEnabledStoredNetwork = storedNetworkId.isNotEmpty() && enabledNetworks.any { it.id == storedNetworkId }
        var chosenNetworkId = if (hasEnabledStoredNetwork) storedNetworkId else ""
        val selectedExits = if (storedNetworkId.isNotEmpty() && !hasEnabledStoredNetwork) {
            mutableSetOf()
        } else {
            existingRoute.exits.toMutableSet()
        }

        val sharedPeers = allInstalledApps.filter { it.uid == app.uid && it.packageName != app.packageName }
        if (sharedPeers.isNotEmpty()) {
            val peerNames = sharedPeers.joinToString(", ") { it.label }
            dialogBinding.sharedUidNoteText.visibility = View.VISIBLE
            dialogBinding.sharedUidNoteText.text =
                getString(R.string.app_exits_shared_uid_note, app.uid, peerNames)
        } else {
            dialogBinding.sharedUidNoteText.visibility = View.GONE
        }

        fun resolveExitsForNetwork(networkId: String): List<ExitEntry> {
            val multi = VpnStateBus.multiNodeStatus.value
            val runtimeExits = if (networkId.isBlank()) {
                multi?.defaultOrPrimaryNetwork()?.exits
                    ?: currentExits.ifEmpty { store.getProfileSummary()?.exits.orEmpty() }
            } else {
                multi?.findNetwork(networkId)?.exits.orEmpty()
            }
            val knownIps = runtimeExits.mapTo(HashSet()) { it.ip }
            val extraSaved = selectedExits
                .filter { it !in knownIps }
                .sorted()
                .map { ExitEntry(ip = it) }
            return runtimeExits + extraSaved
        }

        fun populateExitCheckboxes() {
            dialogBinding.exitsCheckboxContainer.removeAllViews()
            val exits = resolveExitsForNetwork(chosenNetworkId)
            dialogBinding.exitsEmptyHintText.visibility =
                if (exits.isEmpty()) View.VISIBLE else View.GONE
            for (exit in exits) {
                val cb = MaterialCheckBox(ctx).apply {
                    text = exit.displayLabel()
                    isChecked = exit.ip in selectedExits
                    setOnCheckedChangeListener { _, isChecked ->
                        if (isChecked) {
                            selectedExits.add(exit.ip)
                        } else {
                            selectedExits.remove(exit.ip)
                        }
                    }
                }
                dialogBinding.exitsCheckboxContainer.addView(cb)
            }
        }

        val defaultRadio = RadioButton(ctx).apply {
            id = View.generateViewId()
            text = getString(R.string.app_route_default_network_full)
            tag = ""
        }
        dialogBinding.networkRadioGroup.addView(defaultRadio)
        var checkedRadioId = defaultRadio.id

        for (net in enabledNetworks) {
            val radio = RadioButton(ctx).apply {
                id = View.generateViewId()
                text = net.name.ifBlank { net.certName.ifBlank { net.id } }
                tag = net.id
            }
            dialogBinding.networkRadioGroup.addView(radio)
            if (net.id == chosenNetworkId) {
                checkedRadioId = radio.id
            }
        }

        dialogBinding.networkRadioGroup.check(checkedRadioId)
        dialogBinding.networkRadioGroup.setOnCheckedChangeListener { group, checkedId ->
            val radio = group.findViewById<RadioButton>(checkedId) ?: return@setOnCheckedChangeListener
            val nextNetworkId = (radio.tag as? String).orEmpty()
            if (nextNetworkId != chosenNetworkId) {
                chosenNetworkId = nextNetworkId
                selectedExits.clear()
                populateExitCheckboxes()
            }
        }

        populateExitCheckboxes()

        MaterialAlertDialogBuilder(ctx)
            .setTitle(getString(R.string.app_route_dialog_title, app.label))
            .setView(dialogBinding.root)
            .setNeutralButton(R.string.reset_default) { _, _ ->
                saveAndReloadAppRoute(app.packageName, AppNetworkRoute())
            }
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                val route = AppNetworkRoute(
                    networkId = chosenNetworkId,
                    exits = selectedExits.sorted()
                ).normalized()
                saveAndReloadAppRoute(app.packageName, route)
            }
            .show()
    }

    private fun saveAndReloadAppRoute(packageName: String, route: AppNetworkRoute) {
        runCatching {
            val updated = store.loadAppNetworkRoutes().toMutableMap()
            val norm = route.normalized()
            if (norm.isDefault) {
                updated.remove(packageName)
            } else {
                updated[packageName] = norm
            }
            store.saveAppNetworkRoutes(updated)
        }.onFailure { err ->
            Snackbar.make(binding.root, err.message ?: "Storage error", Snackbar.LENGTH_SHORT).show()
            return
        }
        if (VpnStateBus.state.value.running) {
            DabulaVpnService.reloadRoutes(requireContext())
        }
        renderFilteredList()
    }
}
