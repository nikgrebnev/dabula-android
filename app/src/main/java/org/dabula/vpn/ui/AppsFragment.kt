package org.dabula.vpn.ui

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.dabula.vpn.R
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.databinding.FragmentAppsBinding
import org.dabula.vpn.model.AppEntry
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
        val perAppExits = store.getPerAppExits()
        val showSystem = store.getShowSystemApps()
        val query = searchQuery.lowercase()
        val exitNamesByIp = currentExits.associate { it.ip to it.name }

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
                    selectedExitIps = perAppExits[app.packageName] ?: emptySet(),
                    exitNamesByIp = exitNamesByIp
                )
            }
            .sortedWith(
                compareByDescending<AppsAdapter.RowItem> {
                    it.splitSelected || it.selectedExitIps.isNotEmpty()
                }.thenBy { it.app.label.lowercase() }
            )
            .toList()

        adapter.submitList(rows)
        binding.appsCountText.text = getString(R.string.apps_count, rows.size)
    }

    private fun showAppExitsDialog(app: AppEntry) {
        val exits = currentExits.ifEmpty {
            store.getProfileSummary()?.exits ?: emptyList()
        }
        if (exits.isEmpty()) {
            Snackbar.make(binding.root, R.string.app_exits_no_exits, Snackbar.LENGTH_SHORT).show()
            return
        }

        val currentSelected = store.getPerAppExits()[app.packageName]?.toMutableSet() ?: mutableSetOf()
        val labels = exits.map { it.displayLabel() }.toTypedArray()
        val checked = BooleanArray(exits.size) { index -> exits[index].ip in currentSelected }
        val sharedPeers = allInstalledApps.filter { it.uid == app.uid && it.packageName != app.packageName }
        val titleText = "${getString(R.string.app_exits_dialog_title)}: ${app.label}"

        val builder = MaterialAlertDialogBuilder(requireContext())
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                val ip = exits[which].ip
                if (isChecked) {
                    currentSelected.add(ip)
                } else {
                    currentSelected.remove(ip)
                }
            }
            .setNeutralButton(R.string.reset_default) { _, _ ->
                saveAndReloadAppExits(app.packageName, emptySet())
            }
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                saveAndReloadAppExits(app.packageName, currentSelected)
            }

        if (sharedPeers.isNotEmpty()) {
            val peerNames = sharedPeers.joinToString(", ") { it.label }
            builder.setCustomTitle(
                buildSharedUidDialogTitle(
                    title = titleText,
                    note = getString(R.string.app_exits_shared_uid_note, app.uid, peerNames)
                )
            )
        } else {
            builder.setTitle(titleText)
        }

        builder.show()
    }

    private fun buildSharedUidDialogTitle(title: String, note: String): View {
        val ctx = requireContext()
        val density = resources.displayMetrics.density
        val horizontalPad = (24 * density).toInt()
        val topPad = (18 * density).toInt()
        val bottomPad = (8 * density).toInt()

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(horizontalPad, topPad, horizontalPad, bottomPad)
        }
        val titleView = TextView(ctx).apply {
            text = title
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleLarge)
        }
        val noteView = TextView(ctx).apply {
            text = note
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            val typedValue = TypedValue()
            if (ctx.theme.resolveAttribute(com.google.android.material.R.attr.colorOnSurfaceVariant, typedValue, true)) {
                setTextColor(typedValue.data)
            }
            setPadding(0, (6 * density).toInt(), 0, 0)
        }
        container.addView(titleView)
        container.addView(noteView)
        return container
    }

    private fun saveAndReloadAppExits(packageName: String, exitIps: Set<String>) {
        runCatching {
            store.setAppExits(packageName, exitIps)
        }.onFailure { err ->
            Snackbar.make(binding.root, err.message ?: "Storage error", Snackbar.LENGTH_SHORT).show()
            return
        }
        if (VpnStateBus.state.value.running) {
            DabulaVpnService.reloadAppExits(requireContext())
        }
        renderFilteredList()
    }
}
