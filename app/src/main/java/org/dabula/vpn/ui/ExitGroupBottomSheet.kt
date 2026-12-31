package org.dabula.vpn.ui

import android.content.res.ColorStateList
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.chip.Chip
import kotlinx.coroutines.launch
import org.dabula.vpn.R
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.databinding.BottomSheetExitGroupBinding
import org.dabula.vpn.model.ExitEntry
import org.dabula.vpn.model.SyncedExitGroupPreset
import org.dabula.vpn.vpn.DabulaVpnService
import org.dabula.vpn.vpn.VpnStateBus
import kotlin.math.roundToInt

class ExitGroupBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetExitGroupBinding? = null
    private val binding get() = _binding!!

    private lateinit var store: ProfileStore
    private lateinit var networkId: String

    private data class ExitCheckboxRow(
        val ip: String,
        val checkBox: MaterialCheckBox
    )

    private val exitRows = mutableListOf<ExitCheckboxRow>()
    private val presetChips = mutableListOf<Pair<SyncedExitGroupPreset, Chip>>()
    private var currentPresets: List<SyncedExitGroupPreset> = emptyList()
    private var updatingPresetChips = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetExitGroupBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        val bottomSheetDialog = dialog as? BottomSheetDialog ?: return
        val sheet = bottomSheetDialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
        if (sheet != null) {
            val behavior = BottomSheetBehavior.from(sheet)
            behavior.skipCollapsed = true
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val initialPaddingBottom = view.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, windowInsets ->
            val bottomInset = windowInsets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()
            ).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, initialPaddingBottom + bottomInset)
            windowInsets
        }
        ViewCompat.requestApplyInsets(view)

        val ctx = requireContext()
        store = ProfileStore.getInstance(ctx)
        networkId = requireArguments().getString(ARG_NETWORK_ID)?.trim().orEmpty()

        val networks = store.loadNetworks()
        val profile = networks.firstOrNull { it.id == networkId }
        if (profile == null) {
            dismiss()
            return
        }

        val netDisplayName = profile.name.ifBlank { profile.certName.ifBlank { profile.id } }
        binding.exitGroupTitle.text = if (networks.size > 1) {
            "${getString(R.string.exit_group_sheet_title)} · $netDisplayName"
        } else {
            getString(R.string.exit_group_sheet_title)
        }

        val runtimeNet = VpnStateBus.multiNodeStatus.value?.findNetwork(networkId)
        val runtimeExits = runtimeNet?.exits.orEmpty()
        val baseExits = if (runtimeExits.isNotEmpty()) runtimeExits else profile.cachedExits
        val runtimeLive = VpnStateBus.state.value.running && runtimeExits.isNotEmpty()

        val seenIps = hashSetOf<String>()
        val mergedExits = buildList {
            for (exit in baseExits) {
                val cleanIp = exit.ip.trim()
                if (cleanIp.isEmpty() || !seenIps.add(cleanIp)) continue
                add(exit.copy(ip = cleanIp))
            }
            for (poolIp in profile.exitPool) {
                val cleanIp = poolIp.trim()
                if (cleanIp.isEmpty() || !seenIps.add(cleanIp)) continue
                add(ExitEntry(ip = cleanIp, name = ""))
            }
        }

        val savedPoolSet = profile.exitPool
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

        populateRows(mergedExits, savedPoolSet, runtimeLive)

        val runtimeStatus = VpnStateBus.syncStatusMap.value[networkId]
        val initialPresets = if (runtimeStatus != null) {
            runtimeStatus.syncedPresets
        } else {
            store.loadSyncedPresets(networkId)
        }
        renderPresets(initialPresets)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                VpnStateBus.syncStatusMap.collect { statusMap ->
                    val status = statusMap[networkId]
                    val livePresets = if (status != null) {
                        status.syncedPresets
                    } else {
                        store.loadSyncedPresets(networkId)
                    }
                    if (livePresets != currentPresets) {
                        renderPresets(livePresets)
                    }
                }
            }
        }

        binding.selectAllButton.setOnClickListener {
            for (row in exitRows) {
                row.checkBox.isChecked = true
            }
            syncPresetChipSelection()
        }
        binding.clearAllButton.setOnClickListener {
            for (row in exitRows) {
                row.checkBox.isChecked = false
            }
            syncPresetChipSelection()
        }
        binding.cancelButton.setOnClickListener {
            dismiss()
        }
        binding.saveButton.setOnClickListener {
            onSaveClicked()
        }
    }

    private fun renderPresets(presets: List<SyncedExitGroupPreset>) {
        val b = _binding ?: return
        currentPresets = presets
        val chipGroup = b.presetsChipGroup
        chipGroup.removeAllViews()
        presetChips.clear()

        if (presets.isEmpty()) {
            b.presetsSection.visibility = View.GONE
            return
        }

        b.presetsSection.visibility = View.VISIBLE
        val ctx = requireContext()
        for (preset in presets) {
            val chip = Chip(ctx).apply {
                id = View.generateViewId()
                text = ctx.getString(
                    R.string.exit_group_preset_chip,
                    preset.displayLabel(),
                    preset.exits.size
                )
                isCheckable = true
                isCheckedIconVisible = true
                setOnClickListener {
                    if (updatingPresetChips) return@setOnClickListener
                    applyPresetSelection(preset)
                }
            }
            chipGroup.addView(chip)
            presetChips.add(preset to chip)
        }
        syncPresetChipSelection()
    }

    private fun applyPresetSelection(preset: SyncedExitGroupPreset) {
        val targetSet = preset.exits.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        for (row in exitRows) {
            row.checkBox.isChecked = row.ip in targetSet
        }
        syncPresetChipSelection(preferredPresetId = preset.id)
    }

    private fun syncPresetChipSelection(preferredPresetId: String? = null) {
        if (presetChips.isEmpty()) return
        val checkedSet = exitRows.asSequence()
            .filter { it.checkBox.isChecked }
            .map { it.ip }
            .toSet()
        updatingPresetChips = true
        try {
            var matched = false
            for ((preset, chip) in presetChips) {
                val presetSet = preset.exits.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                val shouldCheck = if (preferredPresetId != null) {
                    preset.id == preferredPresetId
                } else {
                    !matched && presetSet.isNotEmpty() && checkedSet == presetSet
                }
                chip.isChecked = shouldCheck
                if (shouldCheck) matched = true
            }
        } finally {
            updatingPresetChips = false
        }
    }

    private fun populateRows(
        exits: List<ExitEntry>,
        savedPoolSet: Set<String>,
        runtimeLive: Boolean
    ) {
        val ctx = requireContext()
        val container = binding.exitGroupListContainer
        container.removeAllViews()
        exitRows.clear()

        if (exits.isEmpty()) {
            binding.exitGroupScrollView.visibility = View.GONE
            binding.exitGroupEmptyText.visibility = View.VISIBLE
            binding.selectAllButton.isEnabled = false
            binding.clearAllButton.isEnabled = false
            binding.saveButton.isEnabled = false
            return
        }

        binding.exitGroupScrollView.visibility = View.VISIBLE
        binding.exitGroupEmptyText.visibility = View.GONE

        val density = resources.displayMetrics.density
        val surfaceContainer = ContextCompat.getColor(ctx, R.color.dabula_surface_container)
        val outlineVariant = ContextCompat.getColor(ctx, R.color.dabula_outline_variant)
        val onSurface = ContextCompat.getColor(ctx, R.color.dabula_on_surface)
        val onSurfaceVariant = ContextCompat.getColor(ctx, R.color.dabula_on_surface_variant)

        for ((index, exit) in exits.withIndex()) {
            val card = MaterialCardView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (index < exits.lastIndex) {
                        bottomMargin = (8f * density).roundToInt()
                    }
                }
                radius = 14f * density
                cardElevation = 0f
                strokeWidth = (1f * density).roundToInt().coerceAtLeast(1)
                strokeColor = outlineVariant
                setCardBackgroundColor(surfaceContainer)
                isClickable = true
                isFocusable = true
            }

            val rowLayout = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (54f * density).roundToInt()
                setPadding(
                    (8f * density).roundToInt(),
                    (8f * density).roundToInt(),
                    (14f * density).roundToInt(),
                    (8f * density).roundToInt()
                )
            }

            val checkBox = MaterialCheckBox(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                isChecked = savedPoolSet.isEmpty() || exit.ip in savedPoolSet
                isClickable = false
                isFocusable = false
            }
            rowLayout.addView(checkBox)

            val textColumn = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    marginStart = (4f * density).roundToInt()
                    marginEnd = (8f * density).roundToInt()
                }
            }

            val cleanName = exit.name.trim()
            val hasName = cleanName.isNotEmpty()
            val titleView = TextView(ctx).apply {
                text = if (hasName) cleanName else exit.ip
                setTextColor(onSurface)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            textColumn.addView(titleView)

            val subtitle = HomeExitsAdapter.formatExitSubtitle(
                exit = exit,
                connected = runtimeLive,
                showIp = hasName,
                directLabel = ctx.getString(R.string.exit_path_direct),
                viaTemplate = ctx.getString(R.string.exit_path_via),
                lossTemplate = ctx.getString(R.string.exit_loss_pct)
            )
            if (subtitle.isNotEmpty()) {
                val subView = TextView(ctx).apply {
                    text = subtitle
                    setTextColor(onSurfaceVariant)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                textColumn.addView(subView)
            }
            rowLayout.addView(textColumn)

            val dotSize = (8f * density).roundToInt()
            val dotView = View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dotSize, dotSize).apply {
                    marginEnd = (6f * density).roundToInt()
                }
                setBackgroundResource(R.drawable.bg_circle_solid)
            }

            val rttView = TextView(ctx).apply {
                setTextColor(onSurfaceVariant)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                fontFeatureSettings = "tnum"
            }

            if (!runtimeLive) {
                dotView.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(ctx, R.color.dabula_status_disconnected)
                )
                rttView.text = "—"
            } else if (!exit.healthy) {
                dotView.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(ctx, R.color.dabula_status_error)
                )
                rttView.text = ctx.getString(R.string.home_exit_offline)
            } else {
                val dotColorRes = if (exit.rttMs >= SLOW_RTT_THRESHOLD_MS) {
                    R.color.dabula_status_connecting
                } else {
                    R.color.dabula_status_connected
                }
                dotView.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(ctx, dotColorRes)
                )
                rttView.text = if (exit.rttMs > 0.0) {
                    ctx.getString(
                        R.string.home_exit_rtt_ms,
                        exit.rttMs.roundToInt().coerceAtLeast(1)
                    )
                } else {
                    "—"
                }
            }

            rowLayout.addView(dotView)
            rowLayout.addView(rttView)
            card.addView(rowLayout)

            card.setOnClickListener {
                checkBox.isChecked = !checkBox.isChecked
                syncPresetChipSelection()
            }

            container.addView(card)
            exitRows.add(ExitCheckboxRow(ip = exit.ip, checkBox = checkBox))
        }
    }

    private fun onSaveClicked() {
        if (exitRows.isEmpty()) {
            dismiss()
            return
        }
        val checkedIps = exitRows.filter { it.checkBox.isChecked }.map { it.ip }
        if (checkedIps.isEmpty()) {
            Toast.makeText(
                requireContext(),
                R.string.exit_group_select_at_least_one,
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val savedPool = if (checkedIps.size == exitRows.size) {
            emptyList()
        } else {
            checkedIps
        }
        store.setExitPool(networkId, savedPool)
        val state = VpnStateBus.state.value
        if (state.running || state.connecting) {
            DabulaVpnService.setExitPool(requireContext(), networkId, savedPool)
        }
        parentFragmentManager.setFragmentResult(
            REQUEST_KEY,
            bundleOf(
                RESULT_NETWORK_ID to networkId,
                RESULT_SELECTED_COUNT to savedPool.size,
                RESULT_ALL_ALLOWED to savedPool.isEmpty()
            )
        )
        dismiss()
    }

    override fun onDestroyView() {
        exitRows.clear()
        presetChips.clear()
        _binding = null
        super.onDestroyView()
    }

    companion object {
        const val REQUEST_KEY = "exit_group_updated"
        const val RESULT_NETWORK_ID = "network_id"
        const val RESULT_SELECTED_COUNT = "selected_count"
        const val RESULT_ALL_ALLOWED = "all_allowed"

        private const val ARG_NETWORK_ID = "arg_network_id"
        private const val SLOW_RTT_THRESHOLD_MS = 150.0

        fun newInstance(networkId: String): ExitGroupBottomSheet {
            return ExitGroupBottomSheet().apply {
                arguments = bundleOf(ARG_NETWORK_ID to networkId)
            }
        }
    }
}
