package org.dabula.vpn.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import org.dabula.vpn.R
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.databinding.FragmentMoreBinding
import org.dabula.vpn.model.DomainRouteMerger
import org.dabula.vpn.model.MultiNodeStatus
import org.dabula.vpn.model.NetworkSyncConfig
import org.dabula.vpn.model.NetworkSyncRuntimeStatus
import org.dabula.vpn.model.SyncConfigValidator
import org.dabula.vpn.model.SyncStatusFormatter
import org.dabula.vpn.update.UpdateChecker
import org.dabula.vpn.vpn.DabulaVpnService
import org.dabula.vpn.vpn.VpnStateBus
import kotlin.math.roundToInt

class MoreFragment : Fragment() {

    private var _binding: FragmentMoreBinding? = null
    private val binding get() = _binding!!

    private lateinit var store: ProfileStore
    private var activeUpdateDialog: AlertDialog? = null
    private var activeSyncDialog: AlertDialog? = null
    private var activeLanguageDialog: AlertDialog? = null
    private var suppressManualConfirmCallback = false
    private var lastActionElapsedMs = 0L

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentMoreBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        store = ProfileStore.getInstance(requireContext())

        binding.infoUidRoutingText.setText(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                R.string.more_info_uid_routing_ok
            } else {
                R.string.more_info_uid_routing_no
            }
        )
        binding.infoVersionText.text = getString(R.string.more_info_version, resolveVersionName())

        binding.networksRow.setOnClickListener {
            (activity as? MainHostActions)?.openNetworksSheet()
        }
        binding.mapRow.setOnClickListener {
            startActivity(WebToolActivity.createIntent(requireContext(), WebToolActivity.MODE_MAP))
        }
        binding.alwaysOnVpnRow.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(
                    requireContext(),
                    R.string.more_always_on_unavailable,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        binding.domainsDnsRow.setOnClickListener {
            if (!allowClick()) return@setOnClickListener
            if (childFragmentManager.findFragmentByTag(DomainRoutesBottomSheet.TAG) == null) {
                DomainRoutesBottomSheet.newInstance(resolveTargetNetworkId())
                    .show(childFragmentManager, DomainRoutesBottomSheet.TAG)
            }
        }
        childFragmentManager.setFragmentResultListener(
            DomainRoutesBottomSheet.REQUEST_KEY,
            viewLifecycleOwner
        ) { _, _ ->
            refreshDomainsDnsSummary()
        }

        suppressManualConfirmCallback = true
        binding.syncManualConfirmSwitch.isChecked = store.isSyncConfirmManually()
        suppressManualConfirmCallback = false
        binding.syncManualConfirmRow.setOnClickListener {
            binding.syncManualConfirmSwitch.toggle()
        }
        binding.syncManualConfirmSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (suppressManualConfirmCallback) return@setOnCheckedChangeListener
            store.setSyncConfirmManually(isChecked)
            val state = VpnStateBus.state.value
            if (state.running || state.connecting) {
                DabulaVpnService.setSyncAutoApply(requireContext(), !isChecked)
            }
        }
        binding.syncStatusRow.setOnClickListener {
            if (!allowClick()) return@setOnClickListener
            showSyncSettingsDialog()
        }
        binding.syncCheckNowBtn.setOnClickListener {
            if (!allowClick()) return@setOnClickListener
            val state = VpnStateBus.state.value
            if (!state.running && !state.connecting) {
                Toast.makeText(requireContext(), R.string.more_sync_connect_first, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val netId = resolveTargetNetworkId()
            if (netId.isNotEmpty()) {
                store.setDismissedPendingRev(netId, 0L)
            }
            DabulaVpnService.triggerSyncNow(requireContext(), netId)
            Toast.makeText(requireContext(), R.string.more_sync_check_triggered, Toast.LENGTH_SHORT).show()
        }
        binding.syncApproveBtn.setOnClickListener {
            if (!allowClick()) return@setOnClickListener
            val netId = resolveTargetNetworkId()
            if (netId.isEmpty()) return@setOnClickListener
            val state = VpnStateBus.state.value
            if (state.running || state.connecting) {
                DabulaVpnService.approvePendingSync(requireContext(), netId)
                Toast.makeText(requireContext(), R.string.more_sync_approved_toast, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(requireContext(), R.string.more_sync_connect_first, Toast.LENGTH_SHORT).show()
            }
        }
        binding.syncDismissBtn.setOnClickListener {
            if (!allowClick()) return@setOnClickListener
            val netId = resolveTargetNetworkId()
            if (netId.isEmpty()) return@setOnClickListener
            val runtime = VpnStateBus.syncStatusMap.value[netId] ?: store.buildStoredSyncStatus(netId)
            val dismissedRev = runtime.pendingRev.coerceAtLeast(runtime.currentRev)
            store.setDismissedPendingRev(netId, dismissedRev)
            VpnStateBus.updateSyncStatus(netId) { current ->
                (current ?: runtime).copy(pendingApproval = false)
            }
            refreshSyncSummary()
        }
        binding.logsRow.setOnClickListener {
            if (childFragmentManager.findFragmentByTag(LogsBottomSheet.TAG) == null) {
                LogsBottomSheet.newInstance().show(childFragmentManager, LogsBottomSheet.TAG)
            }
        }
        binding.loadTestRow.setOnClickListener {
            if (childFragmentManager.findFragmentByTag(LoadTestBottomSheet.TAG) == null) {
                LoadTestBottomSheet.newInstance().show(childFragmentManager, LoadTestBottomSheet.TAG)
            }
        }
        binding.webPanelRow.setOnClickListener {
            startActivity(WebToolActivity.createIntent(requireContext(), WebToolActivity.MODE_PANEL))
        }
        binding.languageRow.setOnClickListener {
            if (!allowClick()) return@setOnClickListener
            showLanguageDialog()
        }
        binding.updateRow.setOnClickListener {
            if (activeUpdateDialog?.isShowing == true) return@setOnClickListener
            val dialog = UpdateDialog.show(requireContext(), viewLifecycleOwner) {
                refreshUpdateStatus()
                (activity as? MainHostActions)?.refreshUpdateBadge()
            }
            activeUpdateDialog = dialog
        }

        refreshNetworkCounts()
        refreshUpdateStatus()
        refreshLanguageSummary()
        refreshDomainsDnsSummary()
        refreshSyncSummary()
        renderMultiNodeStatus(VpnStateBus.multiNodeStatus.value)
        renderLogsCount(VpnStateBus.logs.value)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    VpnStateBus.multiNodeStatus.collect { status ->
                        renderMultiNodeStatus(status)
                    }
                }
                launch {
                    VpnStateBus.logs.collect { lines ->
                        renderLogsCount(lines)
                    }
                }
                launch {
                    VpnStateBus.syncStatusMap.collect { statusMap ->
                        refreshDomainsDnsSummary()
                        refreshSyncSummary(statusMap)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null && !isHidden) {
            refreshNetworkCounts()
            refreshUpdateStatus()
            refreshLanguageSummary()
            refreshDomainsDnsSummary()
            refreshSyncSummary()
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && _binding != null) {
            refreshNetworkCounts()
            refreshUpdateStatus()
            refreshLanguageSummary()
            refreshDomainsDnsSummary()
            refreshSyncSummary()
        }
    }

    override fun onDestroyView() {
        activeUpdateDialog?.dismiss()
        activeUpdateDialog = null
        activeSyncDialog?.dismiss()
        activeSyncDialog = null
        activeLanguageDialog?.dismiss()
        activeLanguageDialog = null
        _binding = null
        super.onDestroyView()
    }

    internal fun refreshUpdateStatus() {
        val b = _binding ?: return
        val ctx = context ?: return
        val currentVersion = resolveVersionName()
        val available = UpdateChecker.getCachedAvailableVersion(ctx, currentVersion)
        if (available != null) {
            b.updateSubtitleText.text = getString(
                R.string.more_update_available_sub,
                available,
                currentVersion
            )
            b.updateAvailableBadge.visibility = View.VISIBLE
        } else {
            b.updateSubtitleText.text = getString(R.string.more_update_current, currentVersion)
            b.updateAvailableBadge.visibility = View.GONE
        }
    }

    private fun refreshNetworkCounts() {
        val b = _binding ?: return
        val networks = store.loadNetworks()
        val activeCount = networks.count { it.enabled }
        b.networksSubtitleText.text = getString(
            R.string.more_networks_subtitle,
            activeCount,
            networks.size
        )
    }

    private fun renderMultiNodeStatus(status: MultiNodeStatus?) {
        val b = _binding ?: return
        val tunIp = status?.tunIp?.trim()?.takeIf { it.isNotEmpty() } ?: "—"
        b.infoTunIpText.text = getString(R.string.more_info_tun_ip, tunIp)
        refreshNetworkCounts()
    }

    private fun renderLogsCount(lines: List<String>) {
        val b = _binding ?: return
        b.logsSubtitleText.text = getString(R.string.more_logs_subtitle, lines.size)
    }

    private fun allowClick(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastActionElapsedMs < 350L) return false
        lastActionElapsedMs = now
        return true
    }

    private fun resolveTargetNetworkId(): String {
        val selected = VpnStateBus.selectedNetworkId.value?.trim().orEmpty()
        if (selected.isNotEmpty()) return selected
        return store.getDefaultNetworkId()
            ?: store.loadNetworks().firstOrNull()?.id
            ?: ""
    }

    private fun refreshDomainsDnsSummary() {
        val b = _binding ?: return
        val netId = resolveTargetNetworkId()
        val meshOn = store.isMeshDnsEnabled()
        val syncedRules = if (netId.isNotEmpty()) {
            val runtimeStatus = VpnStateBus.syncStatusMap.value[netId]
            if (runtimeStatus != null) {
                runtimeStatus.syncedDomainRoutes
            } else {
                store.loadSyncedDomainRoutes(netId)
            }
        } else {
            emptyList()
        }
        val localRules = if (netId.isNotEmpty()) store.loadLocalDomainRoutes(netId) else emptyList()
        val totalRules = DomainRouteMerger.mergeForCore(syncedRules, localRules).size
        b.domainsDnsSubtitleText.text = if (meshOn) {
            getString(R.string.more_domains_dns_on, totalRules)
        } else {
            getString(R.string.more_domains_dns_off, totalRules)
        }
    }

    private fun refreshSyncSummary(
        statusMap: Map<String, NetworkSyncRuntimeStatus> = VpnStateBus.syncStatusMap.value
    ) {
        val b = _binding ?: return
        val netId = resolveTargetNetworkId()
        if (netId.isEmpty()) {
            b.syncStatusSubtitleText.text = getString(R.string.more_sync_not_configured)
            b.syncPendingBanner.visibility = View.GONE
            return
        }
        val cfg = store.loadSyncConfig(netId)
        val stored = store.buildStoredSyncStatus(netId)
        val runtime = statusMap[netId] ?: stored
        val certDate = SyncStatusFormatter.formatCertDate(runtime.certNotAfterEpochSec)

        b.syncStatusSubtitleText.text = when {
            runtime.revoked ->
                getString(R.string.more_sync_status_revoked)
            runtime.lastError.isNotBlank() ->
                getString(R.string.more_sync_status_error, runtime.lastError)
            runtime.lastRollbackReason.isNotBlank() ->
                getString(R.string.more_sync_status_rollback, runtime.lastRollbackReason)
            !cfg.isConfigured() && !runtime.enabled && runtime.currentRev <= 0L ->
                getString(R.string.more_sync_not_configured)
            certDate.isNotEmpty() ->
                getString(R.string.more_sync_status_rev_cert, runtime.currentRev, certDate)
            else ->
                getString(R.string.more_sync_status_rev, runtime.currentRev)
        }

        val dismissedRev = store.getDismissedPendingRev(netId)
        val showPending = runtime.pendingApproval &&
            (runtime.pendingRev <= 0L || runtime.pendingRev > dismissedRev)
        if (showPending) {
            b.syncPendingBanner.visibility = View.VISIBLE
            b.syncPendingBannerText.text = getString(
                R.string.more_sync_pending_banner,
                runtime.pendingRev.coerceAtLeast(runtime.currentRev)
            )
        } else {
            b.syncPendingBanner.visibility = View.GONE
        }
    }

    private fun showSyncSettingsDialog() {
        val netId = resolveTargetNetworkId()
        if (netId.isEmpty()) {
            Toast.makeText(requireContext(), R.string.more_sync_no_network, Toast.LENGTH_SHORT).show()
            return
        }
        if (activeSyncDialog?.isShowing == true) return

        val ctx = requireContext()
        val density = resources.displayMetrics.density
        val pad = (16f * density).roundToInt()
        val existing = store.loadSyncConfig(netId)

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (8f * density).roundToInt(), pad, 0)
        }
        val urlInput = EditText(ctx).apply {
            hint = ctx.getString(R.string.more_sync_url_hint)
            setText(existing.controlPlaneUrl)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            maxLines = 1
        }
        val pubKeyInput = EditText(ctx).apply {
            hint = ctx.getString(R.string.more_sync_pubkey_hint)
            setText(existing.controlPlanePublicKey)
            inputType = InputType.TYPE_CLASS_TEXT
            maxLines = 2
        }
        val netIdInput = EditText(ctx).apply {
            hint = ctx.getString(R.string.more_sync_network_id_hint)
            setText(existing.cpNetworkId)
            inputType = InputType.TYPE_CLASS_TEXT
            maxLines = 1
        }
        val nodeIdInput = EditText(ctx).apply {
            hint = ctx.getString(R.string.more_sync_node_id_hint)
            setText(existing.cpNodeId)
            inputType = InputType.TYPE_CLASS_TEXT
            maxLines = 1
        }
        container.addView(urlInput)
        container.addView(pubKeyInput)
        container.addView(netIdInput)
        container.addView(nodeIdInput)

        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.more_sync_settings_title)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                urlInput.error = null
                pubKeyInput.error = null
                netIdInput.error = null
                nodeIdInput.error = null

                val url = urlInput.text.toString().trim()
                val pubKey = pubKeyInput.text.toString().trim()
                val cpNetId = netIdInput.text.toString().trim()
                val cpNodeId = nodeIdInput.text.toString().trim()

                val allBlank = url.isEmpty() && pubKey.isEmpty() && cpNetId.isEmpty() && cpNodeId.isEmpty()
                if (!allBlank) {
                    if (!SyncConfigValidator.isValidControlPlaneUrl(url)) {
                        urlInput.error = ctx.getString(R.string.more_sync_invalid_url)
                        return@setOnClickListener
                    }
                    if (!SyncConfigValidator.isValidEd25519PublicKeyBase64(pubKey)) {
                        pubKeyInput.error = ctx.getString(R.string.more_sync_invalid_pubkey)
                        return@setOnClickListener
                    }
                    if (cpNetId.isEmpty()) {
                        netIdInput.error = ctx.getString(R.string.more_sync_required_field)
                        return@setOnClickListener
                    }
                    if (cpNodeId.isEmpty()) {
                        nodeIdInput.error = ctx.getString(R.string.more_sync_required_field)
                        return@setOnClickListener
                    }
                }

                val nextCfg = NetworkSyncConfig(
                    controlPlaneUrl = url,
                    controlPlanePublicKey = pubKey,
                    cpNetworkId = cpNetId,
                    cpNodeId = cpNodeId
                )
                store.saveSyncConfig(netId, nextCfg)
                if (!nextCfg.isConfigured()) {
                    store.clearSyncedBundleState(netId)
                    val cleared = store.buildStoredSyncStatus(netId)
                    if (VpnStateBus.syncStatusMap.value.containsKey(netId)) {
                        VpnStateBus.updateSyncStatus(netId) { current ->
                            cleared.copy(routeSetStatus = current?.routeSetStatus)
                        }
                    }
                }
                val state = VpnStateBus.state.value
                if (state.running || state.connecting) {
                    DabulaVpnService.configureSync(ctx, netId)
                }
                refreshSyncSummary()
                Toast.makeText(ctx, R.string.more_sync_settings_saved, Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.setOnDismissListener {
            if (activeSyncDialog === dialog) activeSyncDialog = null
        }
        activeSyncDialog = dialog
        dialog.show()
    }

    private fun refreshLanguageSummary() {
        val b = _binding ?: return
        val labelRes = when (AppLanguageHelper.selectedTagFromAppLocales()) {
            AppLanguageHelper.TAG_ENGLISH -> R.string.more_language_english
            AppLanguageHelper.TAG_RUSSIAN -> R.string.more_language_russian
            else -> R.string.more_language_system
        }
        b.languageSubtitleText.setText(labelRes)
    }

    private fun showLanguageDialog() {
        if (activeLanguageDialog?.isShowing == true) return
        val ctx = requireContext()
        val tags = arrayOf(
            AppLanguageHelper.TAG_SYSTEM,
            AppLanguageHelper.TAG_ENGLISH,
            AppLanguageHelper.TAG_RUSSIAN
        )
        val labels = arrayOf(
            getString(R.string.more_language_system),
            getString(R.string.more_language_english),
            getString(R.string.more_language_russian)
        )
        val currentTag = AppLanguageHelper.selectedTagFromAppLocales()
        val checkedIndex = tags.indexOf(currentTag).coerceAtLeast(0)

        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.more_language_dialog_title)
            .setSingleChoiceItems(labels, checkedIndex) { d, which ->
                val chosenTag = tags[which]
                d.dismiss()
                if (chosenTag != currentTag) {
                    AppLanguageHelper.applyLanguageTag(chosenTag)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnDismissListener {
            if (activeLanguageDialog === dialog) activeLanguageDialog = null
        }
        activeLanguageDialog = dialog
        dialog.show()
    }

    private fun resolveVersionName(): String {
        val ctx = requireContext()
        @Suppress("DEPRECATION")
        val version = runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        }.getOrNull().orEmpty().trim()
        return version.ifEmpty { "—" }
    }
}
