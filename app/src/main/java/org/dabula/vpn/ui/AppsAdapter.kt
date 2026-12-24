package org.dabula.vpn.ui

import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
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

class AppsAdapter(
    private val packageManager: PackageManager,
    private val coroutineScope: CoroutineScope,
    private val onRowClick: (AppEntry) -> Unit
) : ListAdapter<AppsAdapter.RowItem, AppsAdapter.ViewHolder>(DiffCallback) {

    data class RowItem(
        val app: AppEntry,
        val routingKind: AppRoutingKind,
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

            val (pillText, bgRes, fgRes) = when (item.routingKind) {
                AppRoutingKind.DEFAULT_VPN -> Triple(
                    ctx.getString(R.string.apps_badge_vpn),
                    R.color.dabula_badge_default_bg,
                    R.color.dabula_badge_default_fg
                )

                AppRoutingKind.DIRECT -> Triple(
                    ctx.getString(R.string.apps_badge_direct),
                    R.color.dabula_badge_direct_bg,
                    R.color.dabula_badge_direct_fg
                )

                AppRoutingKind.CUSTOM -> {
                    val summary = formatCustomSummary(ctx, item)
                    Triple(
                        summary,
                        R.color.dabula_badge_custom_bg,
                        R.color.dabula_badge_custom_fg
                    )
                }
            }

            binding.appStatusPill.text = pillText
            binding.appStatusPill.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(ctx, bgRes))
            binding.appStatusPill.setTextColor(ContextCompat.getColor(ctx, fgRes))

            binding.root.setOnClickListener {
                onRowClick(item.app)
            }
        }

        private fun formatCustomSummary(ctx: android.content.Context, item: RowItem): String {
            val norm = item.route.normalized()
            val hasCustomNet = norm.networkId.isNotBlank()
            val netLabel = if (hasCustomNet) {
                item.networkNamesById[norm.networkId] ?: norm.networkId
            } else {
                ""
            }
            val exitLabel = when {
                norm.exits.isEmpty() -> ""
                norm.exits.size == 1 -> {
                    val ip = norm.exits.first()
                    item.exitNamesByIp[ip]?.trim()?.ifEmpty { ip } ?: ip
                }

                else -> ctx.getString(R.string.apps_badge_custom_count, norm.exits.size)
            }
            return when {
                hasCustomNet && exitLabel.isNotEmpty() -> "$netLabel · $exitLabel"
                hasCustomNet -> netLabel
                exitLabel.isNotEmpty() -> exitLabel
                else -> ctx.getString(R.string.apps_badge_vpn)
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
