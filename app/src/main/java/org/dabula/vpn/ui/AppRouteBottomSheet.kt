package org.dabula.vpn.ui

import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.transition.TransitionManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.dabula.vpn.R
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.databinding.BottomSheetAppRouteBinding
import org.dabula.vpn.model.AppEntry
import org.dabula.vpn.model.AppNetworkRoute
import org.dabula.vpn.model.ExitEntry
import org.dabula.vpn.model.StoredNetworkProfile
import org.dabula.vpn.vpn.VpnStateBus
import kotlin.math.roundToInt

class AppRouteBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetAppRouteBinding? = null
    private val binding get() = _binding!!

    private lateinit var store: ProfileStore
    private lateinit var packageNameArg: String
    private lateinit var appLabelArg: String
    private var appUidArg: Int = -1
    private var sharedUidPeers: List<String> = emptyList()

    private var enabledNetworks: List<StoredNetworkProfile> = emptyList()
    private var selectedOption: RouteOption = RouteOption.DEFAULT
    private var chosenNetworkId: String = ""
    private val selectedExits: LinkedHashSet<String> = linkedSetOf()
    private var ignoreNetworkChipChange: Boolean = false
    private var renderedExitsNetworkId: String? = null
    private var renderedExitIps: List<String> = emptyList()

    private enum class RouteOption(val key: String) {
        DEFAULT(OPTION_DEFAULT),
        DIRECT(OPTION_DIRECT),
        CUSTOM(OPTION_CUSTOM);

        companion object {
            fun fromKey(key: String?): RouteOption {
                return entries.firstOrNull { it.key == key } ?: DEFAULT
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetAppRouteBinding.inflate(inflater, container, false)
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

        val args = requireArguments()
        packageNameArg = args.getString(ARG_PACKAGE_NAME).orEmpty()
        appLabelArg = args.getString(ARG_APP_LABEL).orEmpty().ifBlank { packageNameArg }
        appUidArg = args.getInt(ARG_APP_UID, -1)
        sharedUidPeers = args.getStringArrayList(ARG_SHARED_UID_PEERS).orEmpty()

        binding.sheetAppLabel.text = appLabelArg
        binding.sheetAppPackage.text = packageNameArg

        viewLifecycleOwner.lifecycleScope.launch {
            val icon = withContext(Dispatchers.IO) {
                runCatching { ctx.packageManager.getApplicationIcon(packageNameArg) }.getOrNull()
            }
            if (_binding != null && icon != null) {
                binding.sheetAppIcon.setImageDrawable(icon)
            }
        }

        if (sharedUidPeers.isNotEmpty() && appUidArg >= 0) {
            binding.sheetSharedUidCard.visibility = View.VISIBLE
            binding.sheetSharedUidNote.text = getString(
                R.string.app_exits_shared_uid_note,
                appUidArg,
                sharedUidPeers.joinToString(", ")
            )
        } else {
            binding.sheetSharedUidCard.visibility = View.GONE
        }

        enabledNetworks = store.loadNetworks().filter { it.enabled }

        val supportsPerAppExits = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        if (!supportsPerAppExits) {
            binding.optionCustomCard.isEnabled = false
            binding.optionCustomCard.alpha = 0.55f
            binding.optionCustomSubtitle.text = getString(R.string.apps_sheet_custom_requires_q)
        } else {
            binding.optionCustomCard.isEnabled = true
            binding.optionCustomCard.alpha = 1f
            binding.optionCustomSubtitle.text = getString(R.string.apps_sheet_option_custom_sub)
        }

        if (savedInstanceState != null) {
            selectedOption = RouteOption.fromKey(savedInstanceState.getString(STATE_OPTION))
            chosenNetworkId = savedInstanceState.getString(STATE_NETWORK_ID).orEmpty()
            selectedExits.clear()
            selectedExits.addAll(savedInstanceState.getStringArrayList(STATE_EXITS).orEmpty())
            if (!supportsPerAppExits && selectedOption == RouteOption.CUSTOM) {
                selectedOption = RouteOption.DEFAULT
            }
        } else {
            val existingRoute = store.loadAppNetworkRoutes()[packageNameArg] ?: AppNetworkRoute()
            val storedNetId = existingRoute.networkId.trim()
            val hasEnabledStoredNet = storedNetId.isNotEmpty() && enabledNetworks.any { it.id == storedNetId }
            chosenNetworkId = if (enabledNetworks.size > 1 && hasEnabledStoredNet) storedNetId else ""
            if (storedNetId.isEmpty() || hasEnabledStoredNet) {
                selectedExits.addAll(existingRoute.exits)
            }

            val kind = AppsRoutingState.resolveRoutingKind(
                packageName = packageNameArg,
                mode = store.getSplitMode(),
                selectedPackages = store.getSelectedPackages(),
                route = existingRoute,
                ownPackage = ctx.packageName
            )
            selectedOption = when (kind) {
                AppRoutingKind.DEFAULT_VPN -> RouteOption.DEFAULT
                AppRoutingKind.DIRECT -> RouteOption.DIRECT
                AppRoutingKind.CUSTOM -> if (supportsPerAppExits) RouteOption.CUSTOM else RouteOption.DEFAULT
            }
        }

        if (enabledNetworks.size <= 1) {
            chosenNetworkId = ""
        } else if (chosenNetworkId.isNotEmpty() && enabledNetworks.none { it.id == chosenNetworkId }) {
            chosenNetworkId = ""
        }

        binding.optionDefaultCard.setOnClickListener { selectOption(RouteOption.DEFAULT, animate = true) }
        binding.optionDirectCard.setOnClickListener { selectOption(RouteOption.DIRECT, animate = true) }
        binding.optionCustomCard.setOnClickListener {
            if (supportsPerAppExits) {
                selectOption(RouteOption.CUSTOM, animate = true)
            }
        }

        binding.sheetCancelButton.setOnClickListener { dismiss() }
        binding.sheetSaveButton.setOnClickListener { submitAndDismiss() }

        populateNetworkChips()
        populateExitChips()
        renderOptionSelection(animate = false)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    VpnStateBus.multiNodeStatus.collect {
                        if (selectedOption == RouteOption.CUSTOM) {
                            populateExitChips()
                        }
                    }
                }
                launch {
                    VpnStateBus.state.collect {
                        if (selectedOption == RouteOption.CUSTOM) {
                            populateExitChips()
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_OPTION, selectedOption.key)
        outState.putString(STATE_NETWORK_ID, chosenNetworkId)
        outState.putStringArrayList(STATE_EXITS, ArrayList(selectedExits))
    }

    override fun onDestroyView() {
        renderedExitsNetworkId = null
        renderedExitIps = emptyList()
        _binding = null
        super.onDestroyView()
    }

    private fun selectOption(option: RouteOption, animate: Boolean) {
        if (selectedOption == option) return
        selectedOption = option
        renderOptionSelection(animate = animate)
    }

    private fun renderOptionSelection(animate: Boolean) {
        if (animate) {
            TransitionManager.beginDelayedTransition(binding.sheetContentContainer)
        }
        applyCardSelection(binding.optionDefaultCard, binding.optionDefaultCheck, selectedOption == RouteOption.DEFAULT)
        applyCardSelection(binding.optionDirectCard, binding.optionDirectCheck, selectedOption == RouteOption.DIRECT)
        applyCardSelection(binding.optionCustomCard, binding.optionCustomCheck, selectedOption == RouteOption.CUSTOM)

        binding.customRoutingPanel.visibility =
            if (selectedOption == RouteOption.CUSTOM) View.VISIBLE else View.GONE

        updateHintsAndSaveState()
    }

    private fun applyCardSelection(card: MaterialCardView, checkView: View, selected: Boolean) {
        val ctx = requireContext()
        if (selected) {
            card.strokeWidth = dpToPx(2f).roundToInt()
            card.strokeColor = ContextCompat.getColor(ctx, R.color.dabula_primary)
            card.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.dabula_primary_container))
            checkView.visibility = View.VISIBLE
        } else {
            card.strokeWidth = dpToPx(1f).roundToInt()
            card.strokeColor = ContextCompat.getColor(ctx, R.color.dabula_outline_variant)
            card.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.dabula_surface_container))
            checkView.visibility = View.INVISIBLE
        }
    }

    private fun populateNetworkChips() {
        if (enabledNetworks.size <= 1) {
            binding.networkSectionLabel.visibility = View.GONE
            binding.networkChipGroup.visibility = View.GONE
            binding.networkChipGroup.removeAllViews()
            return
        }

        binding.networkSectionLabel.visibility = View.VISIBLE
        binding.networkChipGroup.visibility = View.VISIBLE

        ignoreNetworkChipChange = true
        binding.networkChipGroup.removeAllViews()

        val ctx = requireContext()
        val chipBg = createChipBackgroundColors()
        val chipFg = createChipTextColors()

        val defaultChip = createStyledChip(ctx, chipBg, chipFg).apply {
            id = View.generateViewId()
            text = getString(R.string.app_route_default_network_full)
            tag = ""
            isCheckedIconVisible = false
        }
        binding.networkChipGroup.addView(defaultChip)
        var checkedChipId = defaultChip.id

        for (net in enabledNetworks) {
            val label = net.name.ifBlank { net.certName.ifBlank { net.id } }
            val netChip = createStyledChip(ctx, chipBg, chipFg).apply {
                id = View.generateViewId()
                text = label
                tag = net.id
                isCheckedIconVisible = false
            }
            binding.networkChipGroup.addView(netChip)
            if (net.id == chosenNetworkId) {
                checkedChipId = netChip.id
            }
        }

        binding.networkChipGroup.check(checkedChipId)
        ignoreNetworkChipChange = false

        binding.networkChipGroup.setOnCheckedStateChangeListener { group, checkedIds ->
            if (ignoreNetworkChipChange) return@setOnCheckedStateChangeListener
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val chip = group.findViewById<Chip>(checkedId) ?: return@setOnCheckedStateChangeListener
            val nextNetworkId = (chip.tag as? String).orEmpty()
            if (nextNetworkId != chosenNetworkId) {
                chosenNetworkId = nextNetworkId
                selectedExits.clear()
                populateExitChips()
            }
        }
    }

    private fun resolveExitsForNetwork(networkId: String): Pair<List<ExitEntry>, Boolean> {
        val multi = VpnStateBus.multiNodeStatus.value
        val runtimeState = VpnStateBus.state.value
        val cleanNetId = networkId.trim()

        val liveExits = if (cleanNetId.isBlank()) {
            multi?.defaultOrPrimaryNetwork()?.exits.orEmpty()
                .ifEmpty { if (runtimeState.running) runtimeState.exits else emptyList() }
        } else {
            multi?.findNetwork(cleanNetId)?.exits.orEmpty()
        }

        val hasLiveStatus = liveExits.isNotEmpty()
        val baseExits = if (hasLiveStatus) {
            liveExits
        } else {
            val defaultId = store.getDefaultNetworkId()
            val targetProfile = if (cleanNetId.isBlank()) {
                enabledNetworks.firstOrNull { it.id == defaultId } ?: enabledNetworks.firstOrNull()
            } else {
                enabledNetworks.firstOrNull { it.id == cleanNetId }
            }
            val cached = targetProfile?.cachedExits.orEmpty()
            if (cached.isNotEmpty() || cleanNetId.isNotBlank()) {
                cached
            } else {
                store.getProfileSummary()?.exits.orEmpty()
            }
        }

        val knownIps = baseExits.mapTo(HashSet()) { it.ip }
        val extraSaved = selectedExits
            .filter { it !in knownIps }
            .sorted()
            .map { ExitEntry(ip = it) }
        return (baseExits + extraSaved) to hasLiveStatus
    }

    private fun formatExitChipAppearance(exit: ExitEntry, hasLiveStatus: Boolean): Pair<String, Int> {
        val baseName = exit.name.trim().ifEmpty { exit.ip }
        val chipLabel = when {
            hasLiveStatus && exit.rttMs > 0.0 -> {
                val rttText = getString(R.string.home_exit_rtt_ms, exit.rttMs.roundToInt())
                "$baseName · $rttText"
            }

            hasLiveStatus && !exit.healthy -> {
                val offlineText = getString(R.string.home_exit_offline)
                "$baseName · $offlineText"
            }

            else -> baseName
        }

        val dotColorRes = when {
            !hasLiveStatus -> R.color.dabula_status_disconnected
            exit.healthy -> R.color.dabula_status_connected
            else -> R.color.dabula_status_error
        }

        return chipLabel to dotColorRes
    }

    private fun populateExitChips() {
        val ctx = requireContext()
        val cleanNetId = chosenNetworkId.trim()
        val (exits, hasLiveStatus) = resolveExitsForNetwork(cleanNetId)
        binding.exitsEmptyHintText.visibility =
            if (exits.isEmpty()) View.VISIBLE else View.GONE

        val effectiveNetKey = if (cleanNetId.isNotEmpty()) {
            cleanNetId
        } else {
            VpnStateBus.multiNodeStatus.value?.defaultOrPrimaryNetwork()?.id.orEmpty()
        }
        val nextIps = exits.map { it.ip }
        if (renderedExitsNetworkId == effectiveNetKey &&
            renderedExitIps == nextIps &&
            binding.exitsChipGroup.childCount == exits.size
        ) {
            for (i in exits.indices) {
                val chip = binding.exitsChipGroup.getChildAt(i) as? Chip ?: continue
                val (chipLabel, dotColorRes) = formatExitChipAppearance(exits[i], hasLiveStatus)
                if (chip.text?.toString() != chipLabel) {
                    chip.text = chipLabel
                }
                chip.chipIconTint = ColorStateList.valueOf(ContextCompat.getColor(ctx, dotColorRes))
            }
            updateHintsAndSaveState()
            return
        }

        renderedExitsNetworkId = effectiveNetKey
        renderedExitIps = nextIps
        binding.exitsChipGroup.removeAllViews()

        val chipBg = createChipBackgroundColors()
        val chipFg = createChipTextColors()
        val checkedIconTint = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.dabula_on_primary_container))

        for (exit in exits) {
            val (chipLabel, dotColorRes) = formatExitChipAppearance(exit, hasLiveStatus)

            val chip = createStyledChip(ctx, chipBg, chipFg).apply {
                id = View.generateViewId()
                text = chipLabel
                isChecked = exit.ip in selectedExits
                isCheckedIconVisible = true
                this.checkedIconTint = checkedIconTint
                chipIcon = ContextCompat.getDrawable(ctx, R.drawable.bg_status_dot)
                isChipIconVisible = true
                chipIconSize = dpToPx(8f)
                chipIconTint = ColorStateList.valueOf(ContextCompat.getColor(ctx, dotColorRes))
                setOnCheckedChangeListener { _, isChecked ->
                    if (isChecked) {
                        selectedExits.add(exit.ip)
                    } else {
                        selectedExits.remove(exit.ip)
                    }
                    updateHintsAndSaveState()
                }
            }
            binding.exitsChipGroup.addView(chip)
        }

        updateHintsAndSaveState()
    }

    private fun updateHintsAndSaveState() {
        val showAnyExitHint = selectedOption == RouteOption.CUSTOM &&
            chosenNetworkId.isNotBlank() &&
            selectedExits.isEmpty()
        binding.anyExitHintText.visibility = if (showAnyExitHint) View.VISIBLE else View.GONE

        val canSave = selectedOption != RouteOption.CUSTOM ||
            chosenNetworkId.isNotBlank() ||
            selectedExits.isNotEmpty()
        binding.sheetSaveButton.isEnabled = canSave
    }

    private fun createStyledChip(
        ctx: android.content.Context,
        bgColors: ColorStateList,
        textColors: ColorStateList
    ): Chip {
        return Chip(ctx).apply {
            isCheckable = true
            isClickable = true
            chipBackgroundColor = bgColors
            setTextColor(textColors)
            chipStrokeWidth = 0f
            setEnsureMinTouchTargetSize(true)
        }
    }

    private fun createChipBackgroundColors(): ColorStateList {
        val ctx = requireContext()
        return ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(
                ContextCompat.getColor(ctx, R.color.dabula_primary_container),
                ContextCompat.getColor(ctx, R.color.dabula_surface_container_high)
            )
        )
    }

    private fun createChipTextColors(): ColorStateList {
        val ctx = requireContext()
        return ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(
                ContextCompat.getColor(ctx, R.color.dabula_on_primary_container),
                ContextCompat.getColor(ctx, R.color.dabula_on_surface)
            )
        )
    }

    private fun dpToPx(dp: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp,
            resources.displayMetrics
        )
    }

    private fun submitAndDismiss() {
        val result = bundleOf(
            RESULT_PACKAGE_NAME to packageNameArg,
            RESULT_OPTION to selectedOption.key,
            RESULT_NETWORK_ID to if (selectedOption == RouteOption.CUSTOM) chosenNetworkId else "",
            RESULT_EXITS to if (selectedOption == RouteOption.CUSTOM) {
                ArrayList(selectedExits.sorted())
            } else {
                arrayListOf<String>()
            }
        )
        parentFragmentManager.setFragmentResult(REQUEST_KEY, result)
        dismiss()
    }

    companion object {
        const val TAG = "AppRouteBottomSheet"
        const val REQUEST_KEY = "app_route_sheet_result"

        const val RESULT_PACKAGE_NAME = "result_package_name"
        const val RESULT_OPTION = "result_option"
        const val RESULT_NETWORK_ID = "result_network_id"
        const val RESULT_EXITS = "result_exits"

        const val OPTION_DEFAULT = "default"
        const val OPTION_DIRECT = "direct"
        const val OPTION_CUSTOM = "custom"

        private const val ARG_PACKAGE_NAME = "arg_package_name"
        private const val ARG_APP_LABEL = "arg_app_label"
        private const val ARG_APP_UID = "arg_app_uid"
        private const val ARG_SHARED_UID_PEERS = "arg_shared_uid_peers"

        private const val STATE_OPTION = "state_option"
        private const val STATE_NETWORK_ID = "state_network_id"
        private const val STATE_EXITS = "state_exits"

        fun newInstance(app: AppEntry, sharedPeers: List<String>): AppRouteBottomSheet {
            return AppRouteBottomSheet().apply {
                arguments = bundleOf(
                    ARG_PACKAGE_NAME to app.packageName,
                    ARG_APP_LABEL to app.label,
                    ARG_APP_UID to app.uid,
                    ARG_SHARED_UID_PEERS to ArrayList(sharedPeers)
                )
            }
        }
    }
}
