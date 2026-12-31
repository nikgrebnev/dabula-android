package org.dabula.vpn.ui

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import org.dabula.vpn.R
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.databinding.BottomSheetNetworksBinding
import org.dabula.vpn.databinding.DialogNetworkNameBinding
import org.dabula.vpn.databinding.ItemNetworkRowBinding
import org.dabula.vpn.model.MultiNodeConfigBuilder
import org.dabula.vpn.model.StoredNetworkProfile
import org.dabula.vpn.vpn.DabulaVpnService
import org.dabula.vpn.vpn.VpnStateBus

class NetworksBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetNetworksBinding? = null
    private val binding get() = _binding!!

    private lateinit var store: ProfileStore
    private lateinit var adapter: NetworksAdapter

    private val host: MainHostActions?
        get() = activity as? MainHostActions

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetNetworksBinding.inflate(inflater, container, false)
        return binding.root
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
        adapter = NetworksAdapter()

        binding.networksRecyclerView.apply {
            layoutManager = LinearLayoutManager(requireContext())
            itemAnimator = null
            adapter = this@NetworksBottomSheet.adapter
        }

        binding.addNetworkButton.setOnClickListener {
            dismiss()
            host?.openQrScanner(addNetwork = true)
        }

        renderList()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun renderList() {
        val b = _binding ?: return
        val networks = store.loadNetworks()
        val defaultId = store.getDefaultNetworkId()
        val enabledCount = networks.count { it.enabled }

        b.networksCountBadge.text = "$enabledCount/${networks.size}"

        if (networks.isEmpty()) {
            b.networksRecyclerView.visibility = View.GONE
            b.networksEmptyText.visibility = View.VISIBLE
            adapter.submitList(emptyList())
        } else {
            b.networksRecyclerView.visibility = View.VISIBLE
            b.networksEmptyText.visibility = View.GONE
            adapter.submitList(
                networks.map { net ->
                    NetworkRowItem(
                        profile = net,
                        isDefault = net.id == defaultId
                    )
                }
            )
        }
    }

    private fun handleToggleEnabled(profile: StoredNetworkProfile, checked: Boolean) {
        val b = _binding ?: return
        val ctx = requireContext()
        if (checked) {
            val otherEnabledCount = store.loadNetworks()
                .count { it.enabled && it.id != profile.id }
            if (otherEnabledCount >= MultiNodeConfigBuilder.MAX_ACTIVE_NETWORKS) {
                renderList()
                Snackbar.make(
                    b.root,
                    ctx.getString(
                        R.string.networks_max_enabled_limit,
                        MultiNodeConfigBuilder.MAX_ACTIVE_NETWORKS
                    ),
                    Snackbar.LENGTH_SHORT
                ).show()
                return
            }
        }
        runCatching {
            store.setNetworkEnabled(profile.id, checked)
        }.onSuccess {
            renderList()
            host?.onNetworksMutated(requiresVpnRestart = true)
        }.onFailure { err ->
            Snackbar.make(
                b.root,
                err.message ?: "Storage error",
                Snackbar.LENGTH_SHORT
            ).show()
            renderList()
        }
    }

    private fun handleSetDefault(profile: StoredNetworkProfile) {
        val b = _binding ?: return
        val ctx = requireContext()
        runCatching {
            store.setDefaultNetworkId(profile.id)
        }.onSuccess { updated ->
            if (updated) {
                if (VpnStateBus.state.value.running) {
                    DabulaVpnService.setDefaultNetwork(ctx, profile.id)
                }
                renderList()
                host?.onNetworksMutated(requiresVpnRestart = false)
            }
        }.onFailure { err ->
            Snackbar.make(
                b.root,
                err.message ?: "Storage error",
                Snackbar.LENGTH_SHORT
            ).show()
        }
    }

    private fun showRenameDialog(profile: StoredNetworkProfile) {
        val ctx = requireContext()
        val nameBinding = DialogNetworkNameBinding.inflate(LayoutInflater.from(ctx))
        val initial = profile.name.ifBlank { profile.certName.ifBlank { profile.id } }
        nameBinding.networkNameInput.setText(initial)
        nameBinding.networkNameInput.setSelection(initial.length)

        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.network_rename_title)
            .setView(nameBinding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                val newName = nameBinding.networkNameInput.text?.toString()?.trim().orEmpty()
                if (newName.isNotEmpty()) {
                    runCatching { store.renameNetwork(profile.id, newName) }
                        .onSuccess {
                            renderList()
                            host?.onNetworksMutated(requiresVpnRestart = false)
                        }
                }
            }
            .show()
    }

    private fun showDeleteConfirmDialog(profile: StoredNetworkProfile, displayName: String) {
        val ctx = requireContext()
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.network_delete_title)
            .setMessage(ctx.getString(R.string.network_delete_message, displayName))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.network_delete) { _, _ ->
                runCatching { store.removeNetwork(profile.id) }
                    .onSuccess {
                        DabulaVpnService.removeRouteSetOwner(ctx, profile.id)
                        renderList()
                        host?.onNetworksMutated(requiresVpnRestart = profile.enabled)
                    }
            }
            .show()
    }

    private data class NetworkRowItem(
        val profile: StoredNetworkProfile,
        val isDefault: Boolean
    )

    private inner class NetworksAdapter :
        ListAdapter<NetworkRowItem, NetworksAdapter.RowViewHolder>(DiffCallback) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowViewHolder {
            val binding = ItemNetworkRowBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return RowViewHolder(binding)
        }

        override fun onBindViewHolder(holder: RowViewHolder, position: Int) {
            holder.bind(getItem(position))
        }

        inner class RowViewHolder(
            private val rowBinding: ItemNetworkRowBinding
        ) : RecyclerView.ViewHolder(rowBinding.root) {

            fun bind(item: NetworkRowItem) {
                val ctx = rowBinding.root.context
                val net = item.profile
                val displayName = net.name.ifBlank { net.certName.ifBlank { net.id } }

                rowBinding.networkName.text = displayName
                rowBinding.networkDefaultBadge.visibility =
                    if (item.isDefault) View.VISIBLE else View.GONE
                rowBinding.networkVpnIp.text = if (net.vpnIp.isNotBlank()) {
                    ctx.getString(R.string.network_vpn_ip_format, net.vpnIp)
                } else {
                    ctx.getString(R.string.network_vpn_ip_unknown)
                }

                bindExpiryBadge(net.expiresAtEpochSec)

                rowBinding.networkEnabledSwitch.setOnCheckedChangeListener(null)
                rowBinding.networkEnabledSwitch.isChecked = net.enabled
                rowBinding.networkEnabledSwitch.setOnCheckedChangeListener { _, checked ->
                    handleToggleEnabled(net, checked)
                }

                val canSetDefault = !item.isDefault && net.enabled
                rowBinding.networkSetDefaultButton.isEnabled = canSetDefault
                rowBinding.networkSetDefaultButton.visibility =
                    if (canSetDefault) View.VISIBLE else View.GONE
                rowBinding.networkSetDefaultButton.setOnClickListener {
                    handleSetDefault(net)
                }

                rowBinding.networkRenameButton.setOnClickListener {
                    showRenameDialog(net)
                }

                rowBinding.networkDeleteButton.setOnClickListener {
                    showDeleteConfirmDialog(net, displayName)
                }
            }

            private fun bindExpiryBadge(expiresAtEpochSec: Long) {
                val ctx = rowBinding.root.context
                if (expiresAtEpochSec <= 0L) {
                    rowBinding.networkExpiryBadge.visibility = View.GONE
                    return
                }
                val nowSec = System.currentTimeMillis() / 1000L
                val remainingSec = expiresAtEpochSec - nowSec
                when {
                    remainingSec <= 0L -> {
                        rowBinding.networkExpiryBadge.visibility = View.VISIBLE
                        rowBinding.networkExpiryBadge.text =
                            ctx.getString(R.string.networks_expiry_expired)
                        rowBinding.networkExpiryBadge.backgroundTintList = ColorStateList.valueOf(
                            ContextCompat.getColor(ctx, R.color.dabula_status_error_container)
                        )
                        rowBinding.networkExpiryBadge.setTextColor(
                            ContextCompat.getColor(ctx, R.color.dabula_on_status_error_container)
                        )
                    }
                    remainingSec <= EXPIRY_WARNING_WINDOW_SEC -> {
                        val daysLeft = ((remainingSec + SECONDS_PER_DAY - 1L) / SECONDS_PER_DAY)
                            .toInt()
                            .coerceAtLeast(1)
                        rowBinding.networkExpiryBadge.visibility = View.VISIBLE
                        rowBinding.networkExpiryBadge.text =
                            ctx.getString(R.string.networks_expiry_soon, daysLeft)
                        rowBinding.networkExpiryBadge.backgroundTintList = ColorStateList.valueOf(
                            ContextCompat.getColor(ctx, R.color.dabula_status_connecting_container)
                        )
                        rowBinding.networkExpiryBadge.setTextColor(
                            ContextCompat.getColor(
                                ctx,
                                R.color.dabula_on_status_connecting_container
                            )
                        )
                    }
                    else -> {
                        rowBinding.networkExpiryBadge.visibility = View.GONE
                    }
                }
            }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<NetworkRowItem>() {
        override fun areItemsTheSame(oldItem: NetworkRowItem, newItem: NetworkRowItem): Boolean {
            return oldItem.profile.id == newItem.profile.id
        }

        override fun areContentsTheSame(oldItem: NetworkRowItem, newItem: NetworkRowItem): Boolean {
            return oldItem == newItem
        }
    }

    companion object {
        private const val SECONDS_PER_DAY = 86_400L
        private const val EXPIRY_WARNING_WINDOW_SEC = 7L * SECONDS_PER_DAY

        fun newInstance(): NetworksBottomSheet = NetworksBottomSheet()
    }
}
