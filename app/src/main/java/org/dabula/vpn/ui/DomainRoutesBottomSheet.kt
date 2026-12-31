package org.dabula.vpn.ui

import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import org.dabula.vpn.R
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.databinding.BottomSheetDomainRoutesBinding
import org.dabula.vpn.model.DomainRouteRule
import org.dabula.vpn.model.DomainRouteValidator
import org.dabula.vpn.model.SyncedRouteSetRef
import org.dabula.vpn.vpn.DabulaVpnService
import org.dabula.vpn.vpn.VpnStateBus
import kotlin.math.roundToInt

class DomainRoutesBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetDomainRoutesBinding? = null
    private val binding get() = _binding!!

    private lateinit var store: ProfileStore
    private var networkId: String = ""
    private var activeAddDialog: AlertDialog? = null
    private var suppressSwitchCallback = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetDomainRoutesBinding.inflate(inflater, container, false)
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

        store = ProfileStore.getInstance(requireContext())
        networkId = resolveNetworkId()

        suppressSwitchCallback = true
        binding.meshDnsSwitch.isChecked = store.isMeshDnsEnabled()
        suppressSwitchCallback = false

        binding.meshDnsRow.setOnClickListener {
            binding.meshDnsSwitch.toggle()
        }
        binding.meshDnsSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchCallback) return@setOnCheckedChangeListener
            binding.meshDnsSwitch.isEnabled = false
            binding.meshDnsRow.isEnabled = false
            binding.meshDnsSwitch.postDelayed({
                _binding?.let {
                    it.meshDnsSwitch.isEnabled = true
                    it.meshDnsRow.isEnabled = true
                }
            }, MESH_DNS_TOGGLE_DEBOUNCE_MS)
            store.setMeshDnsEnabled(isChecked)
            val state = VpnStateBus.state.value
            if (state.running || state.connecting) {
                DabulaVpnService.setMeshDnsEnabled(requireContext(), isChecked)
            }
            notifyParentUpdated()
        }

        binding.addRuleButton.setOnClickListener {
            showAddRuleDialog()
        }
        binding.closeButton.setOnClickListener {
            dismiss()
        }

        renderAllRules()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                VpnStateBus.syncStatusMap.collect {
                    renderSyncedRouteSets()
                    renderSyncedRules()
                }
            }
        }
    }

    private fun resolveNetworkId(): String {
        val argId = arguments?.getString(ARG_NETWORK_ID)?.trim().orEmpty()
        if (argId.isNotEmpty()) return argId
        val selected = VpnStateBus.selectedNetworkId.value?.trim().orEmpty()
        if (selected.isNotEmpty()) return selected
        return store.getDefaultNetworkId()
            ?: store.loadNetworks().firstOrNull()?.id
            ?: ""
    }

    private fun renderAllRules() {
        renderSyncedRouteSets()
        renderSyncedRules()
        renderLocalRules()
    }

    private fun renderSyncedRouteSets() {
        val b = _binding ?: return
        val ctx = requireContext()
        val runtimeStatus = if (networkId.isNotEmpty()) VpnStateBus.syncStatusMap.value[networkId] else null
        val routeSetStatus = runtimeStatus?.routeSetStatus
        val sets = when {
            routeSetStatus != null -> routeSetStatus.routeSets
            runtimeStatus != null -> runtimeStatus.syncedRouteSets
            networkId.isNotEmpty() -> store.loadSyncedRouteSets(networkId)
            else -> emptyList()
        }
        val manifestRev = routeSetStatus?.manifestRev ?: 0L
        val statusLine = when {
            routeSetStatus?.pendingSync == true -> {
                val blockers = routeSetStatus.blockingRouteSets.joinToString(", ").ifEmpty { "—" }
                ctx.getString(R.string.domain_routes_route_sets_status_pending, sets.size, manifestRev, blockers)
            }
            routeSetStatus?.directSuppressed == true ->
                ctx.getString(R.string.domain_routes_route_sets_status_suppressed, sets.size, manifestRev)
            routeSetStatus?.stale == true ->
                ctx.getString(R.string.domain_routes_route_sets_status_stale, sets.size, manifestRev)
            else ->
                ctx.getString(R.string.domain_routes_route_sets_status_ready, sets.size, manifestRev)
        }
        b.routeSetsStatusText.text = statusLine
        b.routeSetsStatusText.visibility = if (sets.isNotEmpty() || routeSetStatus != null) View.VISIBLE else View.GONE

        b.routeSetsContainer.removeAllViews()
        if (sets.isEmpty()) {
            b.routeSetsContainer.visibility = View.GONE
            b.routeSetsEmptyText.visibility = View.VISIBLE
            return
        }
        b.routeSetsContainer.visibility = View.VISIBLE
        b.routeSetsEmptyText.visibility = View.GONE
        for ((index, rs) in sets.withIndex()) {
            b.routeSetsContainer.addView(
                buildRouteSetCard(routeSet = rs, isLast = index == sets.lastIndex)
            )
        }
    }

    private fun buildRouteSetCard(routeSet: SyncedRouteSetRef, isLast: Boolean): View {
        val ctx = requireContext()
        val density = resources.displayMetrics.density
        val surfaceContainer = ContextCompat.getColor(ctx, R.color.dabula_surface_container)
        val outlineVariant = ContextCompat.getColor(ctx, R.color.dabula_outline_variant)
        val onSurface = ContextCompat.getColor(ctx, R.color.dabula_on_surface)
        val onSurfaceVariant = ContextCompat.getColor(ctx, R.color.dabula_on_surface_variant)

        val card = MaterialCardView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                if (!isLast) bottomMargin = (8f * density).roundToInt()
            }
            radius = 12f * density
            cardElevation = 0f
            strokeWidth = (1f * density).roundToInt().coerceAtLeast(1)
            strokeColor = outlineVariant
            setCardBackgroundColor(surfaceContainer)
        }

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                (14f * density).roundToInt(),
                (10f * density).roundToInt(),
                (10f * density).roundToInt(),
                (10f * density).roundToInt()
            )
        }

        val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val titleView = TextView(ctx).apply {
            text = routeSet.name
            setTextColor(onSurface)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        textCol.addView(titleView)

        val actionLabel = when {
            routeSet.action.equals(DomainRouteRule.ACTION_DIRECT, ignoreCase = true) ->
                ctx.getString(R.string.domain_routes_rule_direct)
            routeSet.exitGroup.isNotBlank() ->
                ctx.getString(R.string.domain_routes_rule_group, routeSet.exitGroup.trim())
            routeSet.via.isNotEmpty() ->
                ctx.getString(R.string.domain_routes_rule_ip, routeSet.via.joinToString(", "))
            else -> ctx.getString(R.string.domain_routes_rule_direct)
        }
        val typeLabel = routeSet.type.ifBlank { "asset" }
        val metaBase = ctx.getString(R.string.domain_routes_route_set_meta, typeLabel, actionLabel)
        val metaText = if (routeSet.optional) {
            "$metaBase · ${ctx.getString(R.string.domain_routes_route_set_optional)}"
        } else {
            metaBase
        }
        val subView = TextView(ctx).apply {
            text = metaText
            setTextColor(onSurfaceVariant)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        textCol.addView(subView)
        row.addView(textCol)

        val pill = TextView(ctx).apply {
            text = ctx.getString(R.string.domain_routes_synced_badge)
            setTextColor(ContextCompat.getColor(ctx, R.color.dabula_on_primary_container))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_pill_rounded)
            backgroundTintList = ContextCompat.getColorStateList(ctx, R.color.dabula_primary_container)
            setPadding(
                (8f * density).roundToInt(),
                (2f * density).roundToInt(),
                (8f * density).roundToInt(),
                (2f * density).roundToInt()
            )
        }
        row.addView(pill)

        card.addView(row)
        return card
    }

    private fun renderSyncedRules() {
        val b = _binding ?: return
        val synced = if (networkId.isNotEmpty()) {
            val runtimeStatus = VpnStateBus.syncStatusMap.value[networkId]
            if (runtimeStatus != null) {
                runtimeStatus.syncedDomainRoutes
            } else {
                store.loadSyncedDomainRoutes(networkId)
            }
        } else {
            emptyList()
        }
        b.syncedRulesContainer.removeAllViews()
        if (synced.isEmpty()) {
            b.syncedRulesContainer.visibility = View.GONE
            b.syncedRulesEmptyText.visibility = View.VISIBLE
            return
        }
        b.syncedRulesContainer.visibility = View.VISIBLE
        b.syncedRulesEmptyText.visibility = View.GONE
        for ((index, rule) in synced.withIndex()) {
            b.syncedRulesContainer.addView(
                buildRuleCard(rule = rule, isSynced = true, isLast = index == synced.lastIndex)
            )
        }
    }

    private fun renderLocalRules() {
        val b = _binding ?: return
        val local = if (networkId.isNotEmpty()) {
            store.loadLocalDomainRoutes(networkId)
        } else {
            emptyList()
        }
        b.localRulesContainer.removeAllViews()
        if (local.isEmpty()) {
            b.localRulesContainer.visibility = View.GONE
            b.localRulesEmptyText.visibility = View.VISIBLE
            return
        }
        b.localRulesContainer.visibility = View.VISIBLE
        b.localRulesEmptyText.visibility = View.GONE
        for ((index, rule) in local.withIndex()) {
            b.localRulesContainer.addView(
                buildRuleCard(rule = rule, isSynced = false, isLast = index == local.lastIndex)
            )
        }
    }

    private fun buildRuleCard(rule: DomainRouteRule, isSynced: Boolean, isLast: Boolean): View {
        val ctx = requireContext()
        val density = resources.displayMetrics.density
        val surfaceContainer = ContextCompat.getColor(ctx, R.color.dabula_surface_container)
        val outlineVariant = ContextCompat.getColor(ctx, R.color.dabula_outline_variant)
        val onSurface = ContextCompat.getColor(ctx, R.color.dabula_on_surface)
        val onSurfaceVariant = ContextCompat.getColor(ctx, R.color.dabula_on_surface_variant)

        val card = MaterialCardView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                if (!isLast) bottomMargin = (8f * density).roundToInt()
            }
            radius = 12f * density
            cardElevation = 0f
            strokeWidth = (1f * density).roundToInt().coerceAtLeast(1)
            strokeColor = outlineVariant
            setCardBackgroundColor(surfaceContainer)
        }

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                (14f * density).roundToInt(),
                (10f * density).roundToInt(),
                (10f * density).roundToInt(),
                (10f * density).roundToInt()
            )
        }

        val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val titleView = TextView(ctx).apply {
            text = rule.normalizedPattern()
            setTextColor(onSurface)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        textCol.addView(titleView)

        val targetDesc = when {
            rule.normalizedAction() == DomainRouteRule.ACTION_DIRECT ->
                ctx.getString(R.string.domain_routes_rule_direct)
            rule.exitGroup.isNotBlank() ->
                ctx.getString(R.string.domain_routes_rule_group, rule.exitGroup.trim())
            rule.exitIp.isNotBlank() ->
                ctx.getString(R.string.domain_routes_rule_ip, rule.exitIp.trim())
            else -> ctx.getString(R.string.domain_routes_rule_direct)
        }
        val subView = TextView(ctx).apply {
            text = targetDesc
            setTextColor(onSurfaceVariant)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        textCol.addView(subView)
        row.addView(textCol)

        if (isSynced) {
            val pill = TextView(ctx).apply {
                text = ctx.getString(R.string.domain_routes_synced_badge)
                setTextColor(ContextCompat.getColor(ctx, R.color.dabula_on_primary_container))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setBackgroundResource(R.drawable.bg_pill_rounded)
                backgroundTintList = ContextCompat.getColorStateList(ctx, R.color.dabula_primary_container)
                setPadding(
                    (8f * density).roundToInt(),
                    (2f * density).roundToInt(),
                    (8f * density).roundToInt(),
                    (2f * density).roundToInt()
                )
            }
            row.addView(pill)
        } else {
            val deleteBtn = ImageButton(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    (40f * density).roundToInt(),
                    (40f * density).roundToInt()
                )
                setBackgroundResource(android.R.color.transparent)
                setImageResource(R.drawable.ic_delete)
                imageTintList = ContextCompat.getColorStateList(ctx, R.color.dabula_on_surface_variant)
                contentDescription = ctx.getString(R.string.domain_routes_delete_desc)
                setOnClickListener {
                    deleteLocalRule(rule.normalizedPattern())
                }
            }
            row.addView(deleteBtn)
        }

        card.addView(row)
        return card
    }

    private fun deleteLocalRule(pattern: String) {
        if (networkId.isEmpty()) return
        val current = store.loadLocalDomainRoutes(networkId)
        val next = current.filterNot { it.normalizedPattern() == pattern }
        saveAndPushLocalRules(next)
    }

    private fun saveAndPushLocalRules(rules: List<DomainRouteRule>) {
        if (networkId.isEmpty()) return
        store.saveLocalDomainRoutes(networkId, rules)
        val state = VpnStateBus.state.value
        if (state.running || state.connecting) {
            DabulaVpnService.updateDomainRoutes(requireContext(), networkId)
        }
        renderLocalRules()
        notifyParentUpdated()
        Toast.makeText(requireContext(), R.string.domain_routes_saved_toast, Toast.LENGTH_SHORT).show()
    }

    private fun showAddRuleDialog() {
        if (networkId.isEmpty()) {
            Toast.makeText(requireContext(), R.string.more_sync_no_network, Toast.LENGTH_SHORT).show()
            return
        }
        if (activeAddDialog?.isShowing == true) return

        val ctx = requireContext()
        val density = resources.displayMetrics.density
        val pad = (16f * density).roundToInt()

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (8f * density).roundToInt(), pad, 0)
        }

        val patternInput = EditText(ctx).apply {
            hint = ctx.getString(R.string.domain_routes_pattern_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            maxLines = 1
        }
        container.addView(patternInput)

        val modeGroup = RadioGroup(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (8f * density).roundToInt(), 0, (4f * density).roundToInt())
        }
        val radioDirect = RadioButton(ctx).apply {
            id = View.generateViewId()
            text = ctx.getString(R.string.domain_routes_mode_direct)
        }
        val radioGroup = RadioButton(ctx).apply {
            id = View.generateViewId()
            text = ctx.getString(R.string.domain_routes_mode_exit_group)
        }
        val radioIp = RadioButton(ctx).apply {
            id = View.generateViewId()
            text = ctx.getString(R.string.domain_routes_mode_exit_ip)
        }
        modeGroup.addView(radioDirect)
        modeGroup.addView(radioGroup)
        modeGroup.addView(radioIp)
        modeGroup.check(radioDirect.id)
        container.addView(modeGroup)

        val targetInput = EditText(ctx).apply {
            visibility = View.GONE
            maxLines = 1
            inputType = InputType.TYPE_CLASS_TEXT
            hint = ctx.getString(R.string.domain_routes_target_ip_hint)
        }
        container.addView(targetInput)

        val runtimeStatus = VpnStateBus.syncStatusMap.value[networkId]
        val presets = if (runtimeStatus != null) {
            runtimeStatus.syncedPresets
        } else {
            store.loadSyncedPresets(networkId)
        }
        val groupSpinner = Spinner(ctx).apply {
            visibility = View.GONE
            val labels = presets.map { "${it.displayLabel()} (${it.id})" }
            adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, labels)
        }
        container.addView(groupSpinner)

        val noPresetsText = TextView(ctx).apply {
            visibility = View.GONE
            text = ctx.getString(R.string.domain_routes_no_exit_groups)
            setTextColor(ContextCompat.getColor(ctx, R.color.dabula_status_error))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, (6f * density).roundToInt(), 0, 0)
        }
        container.addView(noPresetsText)

        modeGroup.setOnCheckedChangeListener { _, checkedId ->
            when (checkedId) {
                radioGroup.id -> {
                    targetInput.visibility = View.GONE
                    if (presets.isNotEmpty()) {
                        groupSpinner.visibility = View.VISIBLE
                        noPresetsText.visibility = View.GONE
                    } else {
                        groupSpinner.visibility = View.GONE
                        noPresetsText.visibility = View.VISIBLE
                    }
                }
                radioIp.id -> {
                    groupSpinner.visibility = View.GONE
                    noPresetsText.visibility = View.GONE
                    targetInput.visibility = View.VISIBLE
                    targetInput.error = null
                }
                else -> {
                    targetInput.visibility = View.GONE
                    groupSpinner.visibility = View.GONE
                    noPresetsText.visibility = View.GONE
                }
            }
        }

        val ownVpnIp = store.loadNetworks()
            .firstOrNull { it.id == networkId }
            ?.vpnIp
            ?.trim()
            .orEmpty()

        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.domain_routes_add_title)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                patternInput.error = null
                targetInput.error = null
                val pattern = DomainRouteValidator.normalizePattern(patternInput.text.toString())
                if (!DomainRouteValidator.isValidPattern(pattern)) {
                    patternInput.error = ctx.getString(R.string.domain_routes_invalid_pattern)
                    return@setOnClickListener
                }
                val checkedId = modeGroup.checkedRadioButtonId
                val newRule = when (checkedId) {
                    radioGroup.id -> {
                        if (presets.isEmpty()) {
                            noPresetsText.visibility = View.VISIBLE
                            return@setOnClickListener
                        }
                        val selectedPreset = presets.getOrNull(groupSpinner.selectedItemPosition)
                        val groupId = selectedPreset?.id?.trim().orEmpty()
                        if (groupId.isEmpty()) {
                            noPresetsText.visibility = View.VISIBLE
                            return@setOnClickListener
                        }
                        DomainRouteRule(
                            pattern = pattern,
                            exitGroup = groupId,
                            action = DomainRouteRule.ACTION_EXIT_DEFAULT,
                            synced = false
                        )
                    }
                    radioIp.id -> {
                        val targetIp = targetInput.text.toString().trim()
                        if (targetIp.isEmpty() || !DomainRouteValidator.isValidIpAddress(targetIp)) {
                            targetInput.error = ctx.getString(R.string.domain_routes_invalid_ip)
                            return@setOnClickListener
                        }
                        if (ownVpnIp.isNotEmpty() && targetIp == ownVpnIp) {
                            targetInput.error = ctx.getString(R.string.domain_routes_own_vpn_ip)
                            return@setOnClickListener
                        }
                        DomainRouteRule(
                            pattern = pattern,
                            exitIp = targetIp,
                            action = DomainRouteRule.ACTION_EXIT_DEFAULT,
                            synced = false
                        )
                    }
                    else -> {
                        DomainRouteRule(
                            pattern = pattern,
                            action = DomainRouteRule.ACTION_DIRECT,
                            synced = false
                        )
                    }
                }
                val updated = store.loadLocalDomainRoutes(networkId)
                    .filterNot { it.normalizedPattern() == pattern } + newRule
                saveAndPushLocalRules(updated)
                dialog.dismiss()
            }
        }
        dialog.setOnDismissListener {
            if (activeAddDialog === dialog) activeAddDialog = null
        }
        activeAddDialog = dialog
        dialog.show()
    }

    private fun notifyParentUpdated() {
        parentFragmentManager.setFragmentResult(REQUEST_KEY, bundleOf())
    }

    override fun onDestroyView() {
        activeAddDialog?.dismiss()
        activeAddDialog = null
        _binding = null
        super.onDestroyView()
    }

    companion object {
        const val TAG = "domain_routes_bottom_sheet"
        const val REQUEST_KEY = "domain_routes_updated"
        private const val ARG_NETWORK_ID = "arg_network_id"
        private const val MESH_DNS_TOGGLE_DEBOUNCE_MS = 800L

        fun newInstance(networkId: String? = null): DomainRoutesBottomSheet {
            return DomainRoutesBottomSheet().apply {
                if (!networkId.isNullOrBlank()) {
                    arguments = bundleOf(ARG_NETWORK_ID to networkId.trim())
                }
            }
        }
    }
}
