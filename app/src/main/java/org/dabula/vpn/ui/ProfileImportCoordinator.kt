package org.dabula.vpn.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.dabula.vpn.R
import org.dabula.vpn.core.mobile.Mobile
import org.dabula.vpn.data.DeepLinkParser
import org.dabula.vpn.data.MultiNetworkStorage
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.databinding.DialogImportProfileBinding
import org.dabula.vpn.model.MultiNodeConfigBuilder
import org.dabula.vpn.model.NetworkIdGenerator
import org.dabula.vpn.model.ProfileSummary
import org.dabula.vpn.model.StoredNetworkProfile

class ProfileImportCoordinator(
    private val activity: AppCompatActivity,
    private val store: ProfileStore,
    private val hostActions: MainHostActions,
    private val anchorView: View
) {
    private var activeDialog: AlertDialog? = null
    private var isInspecting: Boolean = false

    fun handleIncomingIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        if (shouldIgnoreIntentFlags(intent.flags)) {
            return false
        }

        val action = intent.action
        val payload: String?
        when (action) {
            Intent.ACTION_VIEW -> {
                val dataUri = intent.dataString
                val isDabulaScheme =
                    intent.data?.scheme?.equals(DeepLinkParser.SCHEME_DABULA, ignoreCase = true) == true ||
                        dataUri?.startsWith("${DeepLinkParser.SCHEME_DABULA}:", ignoreCase = true) == true
                if (!isDabulaScheme) return false
                payload = DeepLinkParser.parseUri(dataUri)
            }
            Intent.ACTION_SEND -> {
                val type = intent.type.orEmpty()
                if (!type.startsWith("text/", ignoreCase = true)) return false
                val sharedText = runCatching {
                    intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                }.getOrNull() ?: runCatching {
                    intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                }.getOrNull()
                payload = DeepLinkParser.parseSharedText(sharedText)
            }
            else -> return false
        }

        clearIntentExtras(intent)

        if (payload == null) {
            showImportError(activity.getString(R.string.import_invalid_link))
            return true
        }
        inspectAndPrompt(payload)
        return true
    }

    fun dismiss() {
        activeDialog?.dismiss()
        activeDialog = null
    }

    private fun clearIntentExtras(intent: Intent) {
        intent.data = null
        runCatching { intent.replaceExtras(null as Bundle?) }
        intent.clipData = null
        intent.action = Intent.ACTION_MAIN
    }

    private fun inspectAndPrompt(cleanedPayload: String) {
        if (isInspecting || activity.isFinishing || activity.isDestroyed) return
        isInspecting = true

        activity.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val summaryJson = Mobile.inspectQR(cleanedPayload)
                    val summary = ProfileSummary.fromJson(summaryJson)
                    val existingMatch = store.findMatchingNetwork(cleanedPayload, summary)
                    val nextId = NetworkIdGenerator.nextId(store.loadNetworks().map { it.id })
                    Triple(summary, existingMatch, nextId)
                }
            }
            isInspecting = false
            if (activity.isFinishing || activity.isDestroyed) return@launch

            result.onSuccess { (summary, existingMatch, nextId) ->
                if (existingMatch != null) {
                    promptReplaceExistingNetwork(cleanedPayload, summary, existingMatch, nextId)
                } else {
                    promptConfirmNewNetwork(cleanedPayload, summary, nextId)
                }
            }.onFailure { err ->
                showImportError(
                    activity.getString(R.string.qr_invalid, err.message ?: "unknown")
                )
            }
        }
    }

    private fun promptReplaceExistingNetwork(
        cleanedQr: String,
        summary: ProfileSummary,
        existingMatch: StoredNetworkProfile,
        fallbackNewId: String
    ) {
        val displayName = existingMatch.name.ifBlank {
            existingMatch.certName.ifBlank { existingMatch.id }
        }
        val newIp = summary.vpnIp.trim()
        val oldIp = existingMatch.vpnIp.trim()
        val message = buildString {
            append(activity.getString(R.string.qr_replace_message, displayName))
            if (newIp.isNotEmpty() && oldIp.isNotEmpty() && newIp != oldIp) {
                append(activity.getString(R.string.qr_replace_ip_change, oldIp, newIp))
            }
        }

        showDialog(
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.qr_replace_title)
                .setMessage(message)
                .setCancelable(true)
                .setPositiveButton(activity.getString(R.string.qr_replace_positive, displayName)) { _, _ ->
                    performReplace(existingMatch, cleanedQr, summary, displayName)
                }
                .setNeutralButton(R.string.qr_replace_add_new) { _, _ ->
                    promptConfirmNewNetwork(cleanedQr, summary, fallbackNewId)
                }
                .setNegativeButton(R.string.cancel, null)
                .create()
        )
    }

    private fun performReplace(
        existingMatch: StoredNetworkProfile,
        cleanedQr: String,
        summary: ProfileSummary,
        fallbackName: String
    ) {
        activity.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    store.replaceNetworkQr(existingMatch.id, cleanedQr, summary)
                }
            }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            result.onSuccess { replaced ->
                val resolvedName = replaced?.name?.ifBlank { fallbackName } ?: fallbackName
                val needsRestart = replaced?.enabled ?: existingMatch.enabled
                hostActions.onNetworksMutated(requiresVpnRestart = needsRestart)
                Snackbar.make(
                    anchorView,
                    activity.getString(R.string.qr_replaced_toast, resolvedName),
                    Snackbar.LENGTH_SHORT
                ).show()
            }.onFailure { err ->
                showImportError(
                    activity.getString(R.string.qr_invalid, err.message ?: "unknown")
                )
            }
        }
    }

    private fun promptConfirmNewNetwork(
        cleanedQr: String,
        summary: ProfileSummary,
        generatedId: String
    ) {
        val certName = summary.name.trim()
        val defaultName = certName.ifBlank { generatedId }
        val vpnIp = summary.vpnIp.trim().ifEmpty { "—" }

        val dialogBinding = DialogImportProfileBinding.inflate(activity.layoutInflater)
        dialogBinding.importCertNameText.text = activity.getString(
            R.string.import_cert_name,
            certName.ifEmpty { activity.getString(R.string.import_cert_name_unknown) }
        )
        dialogBinding.importVpnIpText.text = activity.getString(R.string.network_vpn_ip_format, vpnIp)
        dialogBinding.importNodesCountText.text = activity.getString(
            R.string.import_nodes_count,
            summary.exits.size,
            summary.lighthouses.size
        )
        dialogBinding.networkNameInput.setText(defaultName)
        dialogBinding.networkNameInput.setSelection(defaultName.length)

        showDialog(
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.import_dialog_title)
                .setView(dialogBinding.root)
                .setCancelable(true)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.import_action) { _, _ ->
                    val chosenName = dialogBinding.networkNameInput.text
                        ?.toString()
                        ?.trim()
                        ?.ifEmpty { defaultName }
                        ?: defaultName
                    performAddNew(cleanedQr, summary, certName, chosenName)
                }
                .create()
        )
    }

    private fun performAddNew(
        cleanedQr: String,
        summary: ProfileSummary,
        certName: String,
        chosenName: String
    ) {
        val cachedExits = MultiNetworkStorage.normalizeCachedExits(summary.exits)
        activity.lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val currentNetworks = store.loadNetworks()
                    val freshId = NetworkIdGenerator.nextId(currentNetworks.map { it.id })
                    val enabledCount = currentNetworks.count { it.enabled }
                    val shouldEnable = enabledCount < MultiNodeConfigBuilder.MAX_ACTIVE_NETWORKS
                    val profile = store.addOrUpdateNetwork(
                        StoredNetworkProfile(
                            id = freshId,
                            name = chosenName,
                            qr = cleanedQr,
                            enabled = shouldEnable,
                            vpnIp = summary.vpnIp.trim(),
                            certName = certName,
                            expiresAtEpochSec = summary.notAfter,
                            addedAtEpochMs = System.currentTimeMillis(),
                            cachedExits = cachedExits
                        )
                    )
                    profile to shouldEnable
                }
            }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            saved.onSuccess { (profile, enabled) ->
                val displayName = profile.name.ifBlank { profile.vpnIp }
                hostActions.onNetworksMutated(requiresVpnRestart = enabled)
                val snackbarMsg = if (enabled) {
                    activity.getString(R.string.qr_saved, displayName)
                } else {
                    activity.getString(
                        R.string.qr_saved_disabled_limit,
                        displayName,
                        MultiNodeConfigBuilder.MAX_ACTIVE_NETWORKS
                    )
                }
                Snackbar.make(
                    anchorView,
                    snackbarMsg,
                    if (enabled) Snackbar.LENGTH_SHORT else Snackbar.LENGTH_LONG
                ).show()
            }.onFailure { err ->
                showImportError(
                    activity.getString(R.string.qr_invalid, err.message ?: "unknown")
                )
            }
        }
    }

    private fun showImportError(message: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        showDialog(
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.import_error_title)
                .setMessage(message)
                .setPositiveButton(R.string.ok, null)
                .create()
        )
    }

    private fun showDialog(dialog: AlertDialog) {
        activeDialog?.dismiss()
        activeDialog = dialog
        dialog.setOnDismissListener {
            if (activeDialog === dialog) {
                activeDialog = null
            }
        }
        dialog.show()
    }

    companion object {
        internal fun shouldIgnoreIntentFlags(flags: Int): Boolean {
            return (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        }
    }
}
