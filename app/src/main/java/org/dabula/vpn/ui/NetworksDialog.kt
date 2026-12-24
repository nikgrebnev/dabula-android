package org.dabula.vpn.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import org.dabula.vpn.R
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.databinding.DialogNetworkNameBinding
import org.dabula.vpn.databinding.DialogNetworksBinding
import org.dabula.vpn.databinding.ItemNetworkRowBinding
import org.dabula.vpn.model.MultiNodeConfigBuilder
import org.dabula.vpn.model.StoredNetworkProfile
import org.dabula.vpn.vpn.DabulaVpnService
import org.dabula.vpn.vpn.VpnStateBus

object NetworksDialog {

    fun show(
        context: Context,
        store: ProfileStore,
        onAddNetwork: () -> Unit,
        onNetworksChanged: (topologyChanged: Boolean) -> Unit
    ) {
        val inflater = LayoutInflater.from(context)
        val dialogBinding = DialogNetworksBinding.inflate(inflater)

        val dialog: AlertDialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.networks_dialog_title)
            .setView(dialogBinding.root)
            .setPositiveButton(android.R.string.ok, null)
            .create()

        fun renderList() {
            val networks = store.loadNetworks()
            val defaultId = store.getDefaultNetworkId()
            dialogBinding.networksListContainer.removeAllViews()

            if (networks.isEmpty()) {
                dialogBinding.networksEmptyText.visibility = View.VISIBLE
                return
            }
            dialogBinding.networksEmptyText.visibility = View.GONE

            for (net in networks) {
                val rowBinding = ItemNetworkRowBinding.inflate(
                    inflater,
                    dialogBinding.networksListContainer,
                    false
                )
                val displayName = net.name.ifBlank { net.certName.ifBlank { net.id } }
                val isDefault = net.id == defaultId

                rowBinding.networkName.text = displayName
                rowBinding.networkDefaultBadge.visibility = if (isDefault) View.VISIBLE else View.GONE
                rowBinding.networkVpnIp.text = if (net.vpnIp.isNotBlank()) {
                    context.getString(R.string.network_vpn_ip_format, net.vpnIp)
                } else {
                    context.getString(R.string.network_vpn_ip_unknown)
                }

                rowBinding.networkEnabledSwitch.setOnCheckedChangeListener(null)
                rowBinding.networkEnabledSwitch.isChecked = net.enabled
                rowBinding.networkEnabledSwitch.setOnCheckedChangeListener { switchView, checked ->
                    if (checked) {
                        val otherEnabledCount = store.loadNetworks()
                            .count { it.enabled && it.id != net.id }
                        if (otherEnabledCount >= MultiNodeConfigBuilder.MAX_ACTIVE_NETWORKS) {
                            switchView.isChecked = false
                            renderList()
                            Snackbar.make(
                                dialogBinding.root,
                                context.getString(
                                    R.string.networks_max_enabled_limit,
                                    MultiNodeConfigBuilder.MAX_ACTIVE_NETWORKS
                                ),
                                Snackbar.LENGTH_SHORT
                            ).show()
                            return@setOnCheckedChangeListener
                        }
                    }
                    runCatching {
                        store.setNetworkEnabled(net.id, checked)
                    }.onFailure { err ->
                        Snackbar.make(
                            dialogBinding.root,
                            err.message ?: "Storage error",
                            Snackbar.LENGTH_SHORT
                        ).show()
                        renderList()
                    }.onSuccess {
                        renderList()
                        onNetworksChanged(true)
                    }
                }

                val canSetDefault = !isDefault && net.enabled
                rowBinding.networkSetDefaultButton.isEnabled = canSetDefault
                rowBinding.networkSetDefaultButton.visibility = if (canSetDefault) View.VISIBLE else View.GONE
                rowBinding.networkSetDefaultButton.setOnClickListener {
                    runCatching {
                        store.setDefaultNetworkId(net.id)
                    }.onSuccess { updated ->
                        if (updated) {
                            if (VpnStateBus.state.value.running) {
                                DabulaVpnService.setDefaultNetwork(context, net.id)
                            }
                            renderList()
                            onNetworksChanged(false)
                        }
                    }.onFailure { err ->
                        Snackbar.make(
                            dialogBinding.root,
                            err.message ?: "Storage error",
                            Snackbar.LENGTH_SHORT
                        ).show()
                    }
                }

                rowBinding.networkRenameButton.setOnClickListener {
                    showRenameDialog(context, store, net) {
                        renderList()
                        onNetworksChanged(false)
                    }
                }

                rowBinding.networkDeleteButton.setOnClickListener {
                    showDeleteConfirmDialog(context, store, net, displayName) {
                        renderList()
                        onNetworksChanged(true)
                    }
                }

                dialogBinding.networksListContainer.addView(rowBinding.root)
            }
        }

        dialogBinding.addNetworkButton.setOnClickListener {
            dialog.dismiss()
            onAddNetwork()
        }

        renderList()
        dialog.show()
    }

    private fun showRenameDialog(
        context: Context,
        store: ProfileStore,
        network: StoredNetworkProfile,
        onRenamed: () -> Unit
    ) {
        val nameBinding = DialogNetworkNameBinding.inflate(LayoutInflater.from(context))
        nameBinding.networkNameInput.setText(network.name.ifBlank { network.certName.ifBlank { network.id } })
        nameBinding.networkNameInput.setSelection(nameBinding.networkNameInput.text?.length ?: 0)

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.network_rename_title)
            .setView(nameBinding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                val newName = nameBinding.networkNameInput.text?.toString()?.trim().orEmpty()
                if (newName.isNotEmpty()) {
                    runCatching { store.renameNetwork(network.id, newName) }
                        .onSuccess { onRenamed() }
                }
            }
            .show()
    }

    private fun showDeleteConfirmDialog(
        context: Context,
        store: ProfileStore,
        network: StoredNetworkProfile,
        displayName: String,
        onDeleted: () -> Unit
    ) {
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.network_delete_title)
            .setMessage(context.getString(R.string.network_delete_message, displayName))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.network_delete) { _, _ ->
                runCatching { store.removeNetwork(network.id) }
                    .onSuccess { onDeleted() }
            }
            .show()
    }
}
