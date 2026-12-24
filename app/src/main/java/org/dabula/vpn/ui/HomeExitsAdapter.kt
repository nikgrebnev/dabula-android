package org.dabula.vpn.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.dabula.vpn.R
import org.dabula.vpn.databinding.ItemExitCardBinding
import org.dabula.vpn.databinding.ItemExitNetworkHeaderBinding
import org.dabula.vpn.model.ExitEntry
import java.util.Locale
import kotlin.math.roundToInt

sealed interface HomeExitRow {
    val stableId: String

    data class NetworkHeader(
        val networkId: String,
        val name: String,
        val isDefault: Boolean,
        val vpnIp: String,
        val poolSize: Int = 0,
        val totalExits: Int = 0
    ) : HomeExitRow {
        override val stableId: String = "header:$networkId"
    }

    data class AutoOption(
        val networkId: String,
        val isSelected: Boolean,
        val activeExitLabel: String?,
        val activeRttMs: Double?,
        val enabled: Boolean,
        val poolSize: Int = 0,
        val totalExits: Int = 0
    ) : HomeExitRow {
        override val stableId: String = "auto:$networkId"
    }

    data class ExitItem(
        val networkId: String,
        val exit: ExitEntry,
        val isSelected: Boolean,
        val isActiveUnderAuto: Boolean,
        val connected: Boolean,
        val inExitGroup: Boolean = true,
        val isAutoMode: Boolean = false
    ) : HomeExitRow {
        override val stableId: String = "exit:$networkId:${exit.ip}"
    }
}

class HomeExitsAdapter(
    private val onSelectExit: (networkId: String, exitIp: String) -> Unit,
    private val onEditExitGroup: (networkId: String) -> Unit
) : ListAdapter<HomeExitRow, RecyclerView.ViewHolder>(DiffCallback) {

    override fun getItemViewType(position: Int): Int {
        return when (getItem(position)) {
            is HomeExitRow.NetworkHeader -> VIEW_TYPE_HEADER
            is HomeExitRow.AutoOption, is HomeExitRow.ExitItem -> VIEW_TYPE_EXIT
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_HEADER -> HeaderViewHolder(
                ItemExitNetworkHeaderBinding.inflate(inflater, parent, false),
                onEditExitGroup
            )
            else -> ExitViewHolder(
                ItemExitCardBinding.inflate(inflater, parent, false),
                onSelectExit
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is HomeExitRow.NetworkHeader -> (holder as HeaderViewHolder).bind(row)
            is HomeExitRow.AutoOption -> (holder as ExitViewHolder).bindAuto(row)
            is HomeExitRow.ExitItem -> (holder as ExitViewHolder).bindExit(row)
        }
    }

    private class HeaderViewHolder(
        private val binding: ItemExitNetworkHeaderBinding,
        private val onEditExitGroup: (networkId: String) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(row: HomeExitRow.NetworkHeader) {
            val ctx = binding.root.context
            binding.networkHeaderName.text = row.name
            binding.networkHeaderDefaultBadge.visibility =
                if (row.isDefault) View.VISIBLE else View.GONE
            if (row.vpnIp.isNotBlank()) {
                binding.networkHeaderIp.visibility = View.VISIBLE
                binding.networkHeaderIp.text = row.vpnIp
            } else {
                binding.networkHeaderIp.visibility = View.GONE
            }
            binding.networkHeaderGroupButton.text = if (row.poolSize in 1 until row.totalExits) {
                ctx.getString(R.string.home_exit_group_button_count, row.poolSize, row.totalExits)
            } else {
                ctx.getString(R.string.home_exit_group_button)
            }
            binding.networkHeaderGroupButton.setOnClickListener {
                onEditExitGroup(row.networkId)
            }
        }
    }

    private class ExitViewHolder(
        private val binding: ItemExitCardBinding,
        private val onSelectExit: (networkId: String, exitIp: String) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bindAuto(row: HomeExitRow.AutoOption) {
            val ctx = binding.root.context
            applySelectionStyle(isSelected = row.isSelected, isLive = row.enabled)

            val primary = ContextCompat.getColor(ctx, R.color.dabula_primary)
            val onSurfaceVariant = ContextCompat.getColor(ctx, R.color.dabula_on_surface_variant)
            val onPrimaryContainer = ContextCompat.getColor(ctx, R.color.dabula_on_primary_container)

            binding.exitIcon.visibility = View.VISIBLE
            binding.exitIcon.setImageResource(R.drawable.ic_auto_awesome)
            binding.exitIcon.imageTintList = ColorStateList.valueOf(
                if (row.isSelected) primary else onSurfaceVariant
            )
            binding.exitLeadingDot.visibility = View.GONE

            binding.exitTitle.text = ctx.getString(R.string.home_exit_auto)
            binding.exitSubtitle.visibility = View.VISIBLE
            val hasGroupSubset = row.poolSize in 1 until row.totalExits
            val showActiveAuto = shouldShowAutoActiveDetails(row)
            binding.exitSubtitle.text = if (showActiveAuto) {
                if (hasGroupSubset) {
                    ctx.getString(
                        R.string.home_exit_auto_group_sub,
                        row.activeExitLabel,
                        row.poolSize,
                        row.totalExits
                    )
                } else {
                    ctx.getString(R.string.home_exit_auto_sub_active, row.activeExitLabel)
                }
            } else {
                if (hasGroupSubset) {
                    ctx.getString(R.string.home_exit_auto_group_idle, row.poolSize)
                } else {
                    ctx.getString(R.string.home_exit_auto_sub_idle)
                }
            }
            if (row.isSelected) {
                binding.exitSubtitle.setTextColor(ColorUtils.setAlphaComponent(onPrimaryContainer, 204))
            }

            binding.exitOutOfGroupBadge.visibility = View.GONE
            binding.exitActiveBadge.visibility = View.GONE

            val rtt = row.activeRttMs
            if (showActiveAuto && rtt != null && rtt > 0.0) {
                binding.exitHealthDot.visibility = View.VISIBLE
                val dotColorRes = if (rtt >= SLOW_RTT_THRESHOLD_MS) {
                    R.color.dabula_status_connecting
                } else {
                    R.color.dabula_status_connected
                }
                binding.exitHealthDot.backgroundTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(ctx, dotColorRes))
                binding.exitRttText.visibility = View.VISIBLE
                binding.exitRttText.text = ctx.getString(
                    R.string.home_exit_rtt_ms,
                    rtt.roundToInt().coerceAtLeast(1)
                )
            } else {
                binding.exitHealthDot.visibility = View.GONE
                binding.exitRttText.visibility = View.GONE
            }

            binding.exitCard.setOnClickListener {
                onSelectExit(row.networkId, "")
            }
        }

        fun bindExit(row: HomeExitRow.ExitItem) {
            val ctx = binding.root.context
            val exit = row.exit
            val dimExcludedInAuto = row.connected && !row.inExitGroup && !row.isSelected && row.isAutoMode
            applySelectionStyle(
                isSelected = row.isSelected,
                isLive = row.connected,
                dimExcluded = dimExcludedInAuto
            )

            val primary = ContextCompat.getColor(ctx, R.color.dabula_primary)
            val outline = ContextCompat.getColor(ctx, R.color.dabula_outline)
            val onPrimaryContainer = ContextCompat.getColor(ctx, R.color.dabula_on_primary_container)

            if (row.isSelected) {
                binding.exitIcon.visibility = View.VISIBLE
                binding.exitIcon.setImageResource(R.drawable.ic_check_circle)
                binding.exitIcon.imageTintList = ColorStateList.valueOf(primary)
                binding.exitLeadingDot.visibility = View.GONE
            } else {
                binding.exitIcon.visibility = View.GONE
                binding.exitLeadingDot.visibility = View.VISIBLE
                binding.exitLeadingDot.backgroundTintList = ColorStateList.valueOf(outline)
            }

            val cleanName = exit.name.trim()
            val hasName = cleanName.isNotEmpty()
            binding.exitTitle.text = if (hasName) cleanName else exit.ip

            val subtitle = formatExitSubtitle(
                exit = exit,
                connected = row.connected,
                showIp = hasName,
                directLabel = ctx.getString(R.string.exit_path_direct),
                viaTemplate = ctx.getString(R.string.exit_path_via),
                lossTemplate = ctx.getString(R.string.exit_loss_pct)
            )
            if (subtitle.isNotEmpty()) {
                binding.exitSubtitle.visibility = View.VISIBLE
                binding.exitSubtitle.text = subtitle
                if (row.isSelected) {
                    binding.exitSubtitle.setTextColor(
                        ColorUtils.setAlphaComponent(onPrimaryContainer, 204)
                    )
                }
            } else {
                binding.exitSubtitle.visibility = View.GONE
            }

            binding.exitOutOfGroupBadge.visibility =
                if (!row.inExitGroup) View.VISIBLE else View.GONE
            binding.exitActiveBadge.visibility =
                if (row.isActiveUnderAuto) View.VISIBLE else View.GONE

            binding.exitHealthDot.visibility = View.VISIBLE
            binding.exitRttText.visibility = View.VISIBLE

            if (!row.connected) {
                binding.exitHealthDot.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(ctx, R.color.dabula_status_disconnected)
                )
                binding.exitRttText.text = "—"
            } else if (!exit.healthy) {
                binding.exitHealthDot.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(ctx, R.color.dabula_status_error)
                )
                binding.exitRttText.text = ctx.getString(R.string.home_exit_offline)
            } else {
                val dotColorRes = if (exit.rttMs >= SLOW_RTT_THRESHOLD_MS) {
                    R.color.dabula_status_connecting
                } else {
                    R.color.dabula_status_connected
                }
                binding.exitHealthDot.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(ctx, dotColorRes)
                )
                binding.exitRttText.text = if (exit.rttMs > 0.0) {
                    ctx.getString(
                        R.string.home_exit_rtt_ms,
                        exit.rttMs.roundToInt().coerceAtLeast(1)
                    )
                } else {
                    "—"
                }
            }

            binding.exitCard.setOnClickListener {
                onSelectExit(row.networkId, exit.ip)
            }
        }

        private fun applySelectionStyle(
            isSelected: Boolean,
            isLive: Boolean,
            dimExcluded: Boolean = false
        ) {
            val ctx = binding.root.context
            val density = ctx.resources.displayMetrics.density
            if (isSelected) {
                binding.exitCard.strokeWidth = (2f * density).roundToInt().coerceAtLeast(1)
                binding.exitCard.strokeColor = ContextCompat.getColor(ctx, R.color.dabula_primary)
                binding.exitCard.setCardBackgroundColor(
                    ContextCompat.getColor(ctx, R.color.dabula_primary_container)
                )
                val onPrimaryContainer =
                    ContextCompat.getColor(ctx, R.color.dabula_on_primary_container)
                binding.exitTitle.setTextColor(onPrimaryContainer)
                binding.exitSubtitle.setTextColor(
                    ColorUtils.setAlphaComponent(onPrimaryContainer, 204)
                )
                binding.exitRttText.setTextColor(
                    ColorUtils.setAlphaComponent(onPrimaryContainer, 216)
                )
            } else {
                binding.exitCard.strokeWidth = (1f * density).roundToInt().coerceAtLeast(1)
                binding.exitCard.strokeColor =
                    ContextCompat.getColor(ctx, R.color.dabula_outline_variant)
                binding.exitCard.setCardBackgroundColor(
                    ContextCompat.getColor(ctx, R.color.dabula_surface_container)
                )
                binding.exitTitle.setTextColor(ContextCompat.getColor(ctx, R.color.dabula_on_surface))
                binding.exitSubtitle.setTextColor(
                    ContextCompat.getColor(ctx, R.color.dabula_on_surface_variant)
                )
                binding.exitRttText.setTextColor(
                    ContextCompat.getColor(ctx, R.color.dabula_on_surface_variant)
                )
            }
            binding.exitContent.alpha = when {
                !isLive -> DISCONNECTED_ALPHA
                dimExcluded -> EXCLUDED_AUTO_ALPHA
                else -> 1.0f
            }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<HomeExitRow>() {
        override fun areItemsTheSame(oldItem: HomeExitRow, newItem: HomeExitRow): Boolean {
            return oldItem.stableId == newItem.stableId
        }

        override fun areContentsTheSame(oldItem: HomeExitRow, newItem: HomeExitRow): Boolean {
            return oldItem == newItem
        }
    }

    companion object {
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_EXIT = 1
        private const val SLOW_RTT_THRESHOLD_MS = 150.0
        private const val DISCONNECTED_ALPHA = 0.62f
        private const val EXCLUDED_AUTO_ALPHA = 0.72f

        internal fun shouldShowAutoActiveDetails(row: HomeExitRow.AutoOption): Boolean {
            return row.isSelected && row.enabled && !row.activeExitLabel.isNullOrBlank()
        }

        internal fun formatHopLabel(
            exit: ExitEntry,
            connected: Boolean,
            directLabel: String,
            viaTemplate: String
        ): String? {
            if (!connected || !exit.hasTunnel) return null
            val cleanChain = exit.chain.mapNotNull { it.trim().takeIf(String::isNotEmpty) }
            if (cleanChain.isNotEmpty()) {
                return String.format(
                    Locale.getDefault(),
                    viaTemplate,
                    cleanChain.joinToString(" → ")
                )
            }
            if (!exit.direct) {
                val hop = exit.viaName.trim().ifBlank { exit.via.trim() }
                return if (hop.isNotBlank()) {
                    String.format(Locale.getDefault(), viaTemplate, hop)
                } else {
                    null
                }
            }
            return directLabel
        }

        internal fun formatExitSubtitle(
            exit: ExitEntry,
            connected: Boolean,
            showIp: Boolean,
            directLabel: String,
            viaTemplate: String,
            lossTemplate: String
        ): String {
            val hopLabel = formatHopLabel(
                exit = exit,
                connected = connected,
                directLabel = directLabel,
                viaTemplate = viaTemplate
            )
            val lossLabel = if (connected && exit.hasTunnel && exit.lossPct >= 1.0) {
                String.format(
                    Locale.getDefault(),
                    lossTemplate,
                    exit.lossPct.roundToInt().coerceIn(1, 100)
                )
            } else {
                null
            }
            val parts = ArrayList<String>(2)
            if (hopLabel != null) parts.add(hopLabel)
            if (lossLabel != null) parts.add(lossLabel)
            val cleanIp = exit.ip.trim()
            if (showIp && cleanIp.isNotEmpty() && lossLabel == null) {
                parts.add(cleanIp)
            }
            return parts.joinToString(" · ")
        }
    }
}
