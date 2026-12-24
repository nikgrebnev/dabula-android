package org.dabula.vpn.ui

import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.dabula.vpn.R
import org.dabula.vpn.databinding.ItemAppEntryBinding
import org.dabula.vpn.model.AppEntry
import org.dabula.vpn.model.AppNetworkRoute
import org.dabula.vpn.model.SplitMode
import org.dabula.vpn.vpn.SplitTunnelConfig

class AppsAdapter(
    private val packageManager: PackageManager,
    private val ownPackage: String,
    private val coroutineScope: CoroutineScope,
    private val onToggleSplit: (AppEntry, Boolean) -> Unit,
    private val onEditExits: (AppEntry) -> Unit
) : ListAdapter<AppsAdapter.RowItem, AppsAdapter.ViewHolder>(DiffCallback) {

    data class RowItem(
        val app: AppEntry,
        val splitMode: SplitMode,
        val splitSelected: Boolean,
        val route: AppNetworkRoute,
        val networkNamesById: Map<String, String>,
        val exitNamesByIp: Map<String, String>
    )

    private val iconCache = LruCache<String, Drawable>(160)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemAppEntryBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onViewRecycled(holder: ViewHolder) {
        holder.cancelIconLoad()
        super.onViewRecycled(holder)
    }

    inner class ViewHolder(
        private val binding: ItemAppEntryBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private var iconJob: Job? = null
        private var boundPackageName: String? = null

        fun cancelIconLoad() {
            iconJob?.cancel()
            iconJob = null
            boundPackageName = null
        }

        fun bind(item: RowItem) {
            val ctx = binding.root.context
            val pkg = item.app.packageName
            boundPackageName = pkg
            iconJob?.cancel()
            iconJob = null

            binding.appLabel.text = item.app.label
            binding.appPackage.text = pkg

            val cachedIcon = iconCache.get(pkg)
            if (cachedIcon != null) {
                binding.appIcon.setImageDrawable(cachedIcon)
            } else {
                binding.appIcon.setImageDrawable(null)
                iconJob = coroutineScope.launch {
                    val loaded = withContext(Dispatchers.IO) {
                        runCatching { packageManager.getApplicationIcon(pkg) }.getOrNull()
                    }
                    if (loaded != null) {
                        iconCache.put(pkg, loaded)
                    }
                    if (boundPackageName == pkg) {
                        binding.appIcon.setImageDrawable(loaded)
                    }
                }
            }

            val showCheckbox = item.splitMode != SplitMode.ALL
            binding.appSplitCheckbox.visibility = if (showCheckbox) View.VISIBLE else View.GONE
            binding.appSplitCheckbox.setOnCheckedChangeListener(null)
            binding.appSplitCheckbox.isChecked = item.splitSelected
            binding.appSplitCheckbox.isEnabled = pkg != ownPackage
            binding.appSplitCheckbox.setOnCheckedChangeListener { _, checked ->
                onToggleSplit(item.app, checked)
            }

            val routed = SplitTunnelConfig.isPackageRoutedThroughVpn(
                packageName = pkg,
                mode = item.splitMode,
                selectedPackages = if (item.splitSelected) setOf(pkg) else emptySet(),
                ownPackage = ownPackage
            )

            val supportsPerAppExits = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            binding.appExitsButton.isEnabled = routed && supportsPerAppExits
            binding.appExitsButton.visibility = if (routed) View.VISIBLE else View.GONE

            binding.appExitSummary.text = if (!routed) {
                ctx.getString(R.string.app_route_direct_bypass)
            } else {
                val netLabel = if (item.route.networkId.isBlank()) {
                    ctx.getString(R.string.app_route_default_network)
                } else {
                    item.networkNamesById[item.route.networkId] ?: item.route.networkId
                }
                val exitLabel = when {
                    item.route.exits.isEmpty() -> ctx.getString(R.string.app_route_exit_auto)
                    item.route.exits.size == 1 -> {
                        val ip = item.route.exits.first()
                        item.exitNamesByIp[ip]?.trim()?.ifEmpty { ip } ?: ip
                    }
                    else -> ctx.getString(R.string.app_exits_count, item.route.exits.size)
                }
                ctx.getString(R.string.app_route_summary_format, netLabel, exitLabel)
            }

            binding.appExitsButton.setOnClickListener {
                onEditExits(item.app)
            }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<RowItem>() {
        override fun areItemsTheSame(oldItem: RowItem, newItem: RowItem): Boolean {
            return oldItem.app.packageName == newItem.app.packageName
        }

        override fun areContentsTheSame(oldItem: RowItem, newItem: RowItem): Boolean {
            return oldItem == newItem
        }
    }
}
