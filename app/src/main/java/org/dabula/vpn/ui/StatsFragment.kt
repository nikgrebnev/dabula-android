package org.dabula.vpn.ui

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.dabula.vpn.R
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.data.StatsDatabase
import org.dabula.vpn.databinding.FragmentStatsBinding
import org.dabula.vpn.databinding.ItemStatsAppRowBinding
import org.dabula.vpn.databinding.ItemStatsExitRowBinding
import org.dabula.vpn.model.AppTrafficTotal
import org.dabula.vpn.model.ExitTrafficTotal
import org.dabula.vpn.model.LiveStatsSnapshot
import org.dabula.vpn.model.StoredNetworkProfile
import org.dabula.vpn.model.TrafficFormatter
import org.dabula.vpn.model.VolumeBucket
import org.dabula.vpn.vpn.VpnStateBus
import java.util.concurrent.ConcurrentHashMap

class StatsFragment : Fragment() {

    private enum class HistoryPeriod {
        H24,
        D7,
        D30
    }

    private data class CachedAppInfo(
        val label: String,
        val icon: Drawable?
    )

    private data class ResolvedAppRow(
        val item: AppTrafficTotal,
        val appInfo: CachedAppInfo
    )

    private data class HistoryLoadResult(
        val buckets: List<VolumeBucket>,
        val daily: Boolean,
        val totalRx: Long,
        val totalTx: Long,
        val exits: List<ExitTrafficTotal>,
        val apps: List<ResolvedAppRow>,
        val networkNamesById: Map<String, String>
    )

    private var _binding: FragmentStatsBinding? = null
    private val binding get() = _binding!!

    private lateinit var store: ProfileStore
    private lateinit var statsDb: StatsDatabase

    private var selectedPeriod: HistoryPeriod = HistoryPeriod.H24
    private var selectedNetworkFilterId: String? = null
    private var renderedFilterSignature: List<Pair<String, String>>? = null
    private var ignoreLiveChipChange: Boolean = false
    private var ignoreHistoryPeriodChange: Boolean = false
    private var ignoreNetworkFilterChange: Boolean = false
    private var historyLoadJob: Job? = null

    private val appInfoCache = ConcurrentHashMap<Int, CachedAppInfo>()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentStatsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val context = requireContext()
        store = ProfileStore.getInstance(context)
        statsDb = StatsDatabase.getInstance(context)

        val emptyLabel = getString(R.string.stats_no_traffic)
        binding.liveSpeedChart.mode = TrafficChartView.Mode.SPEED_LINE
        binding.liveSpeedChart.setEmptyLabel(emptyLabel)

        binding.historyVolumeChart.mode = TrafficChartView.Mode.VOLUME_BAR
        binding.historyVolumeChart.setEmptyLabel(emptyLabel)

        syncLiveWindowChip(VpnStateBus.liveStatsWindowSec.value)
        syncHistoryPeriodChip()
        rebuildNetworkFilterChips()
        renderLiveStats(VpnStateBus.liveStats.value)

        binding.liveWindowChips.setOnCheckedStateChangeListener { _, checkedIds ->
            if (ignoreLiveChipChange) return@setOnCheckedStateChangeListener
            val windowSec = when (checkedIds.firstOrNull()) {
                R.id.chipLive15m -> 900
                R.id.chipLive1h -> 3600
                else -> 60
            }
            VpnStateBus.setLiveStatsWindowSec(windowSec)
        }

        binding.historyPeriodChips.setOnCheckedStateChangeListener { _, checkedIds ->
            if (ignoreHistoryPeriodChange) return@setOnCheckedStateChangeListener
            selectedPeriod = when (checkedIds.firstOrNull()) {
                R.id.chipHistory7d -> HistoryPeriod.D7
                R.id.chipHistory30d -> HistoryPeriod.D30
                else -> HistoryPeriod.H24
            }
            refreshHistoryStats()
        }

        binding.resetStatsButton.setOnClickListener {
            confirmAndResetStats()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    VpnStateBus.liveStats.collect { snapshot ->
                        renderLiveStats(snapshot)
                    }
                }
                launch {
                    VpnStateBus.liveStatsWindowSec.collect { sec ->
                        syncLiveWindowChip(sec)
                    }
                }
                launch {
                    while (isActive) {
                        if (!isHidden) {
                            rebuildNetworkFilterChips()
                            refreshHistoryStats()
                        }
                        delay(HISTORY_REFRESH_INTERVAL_MS)
                    }
                }
            }
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && _binding != null) {
            rebuildNetworkFilterChips()
            refreshHistoryStats()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isHidden && _binding != null) {
            rebuildNetworkFilterChips()
            refreshHistoryStats()
        }
    }

    override fun onDestroyView() {
        historyLoadJob?.cancel()
        historyLoadJob = null
        renderedFilterSignature = null
        _binding = null
        super.onDestroyView()
    }

    private fun syncLiveWindowChip(windowSec: Int) {
        val b = _binding ?: return
        val targetChipId = when (windowSec) {
            900 -> R.id.chipLive15m
            3600 -> R.id.chipLive1h
            else -> R.id.chipLive1m
        }
        if (b.liveWindowChips.checkedChipId != targetChipId) {
            ignoreLiveChipChange = true
            b.liveWindowChips.check(targetChipId)
            ignoreLiveChipChange = false
        }
    }

    private fun syncHistoryPeriodChip() {
        val b = _binding ?: return
        val targetChipId = when (selectedPeriod) {
            HistoryPeriod.H24 -> R.id.chipHistory24h
            HistoryPeriod.D7 -> R.id.chipHistory7d
            HistoryPeriod.D30 -> R.id.chipHistory30d
        }
        ignoreHistoryPeriodChange = true
        b.historyPeriodChips.check(targetChipId)
        ignoreHistoryPeriodChange = false
    }

    private fun rebuildNetworkFilterChips() {
        val b = _binding ?: return
        val networks = store.loadNetworks()
        val signature = networks.map { it.id to networkDisplayName(it) }
        val activeFilter = selectedNetworkFilterId?.takeIf { id -> networks.any { it.id == id } }
        if (selectedNetworkFilterId != activeFilter) {
            selectedNetworkFilterId = activeFilter
        }
        if (renderedFilterSignature == signature) {
            return
        }
        renderedFilterSignature = signature

        ignoreNetworkFilterChange = true
        b.networkFilterChips.setOnCheckedStateChangeListener(null)
        b.networkFilterChips.removeAllViews()

        val inflater = LayoutInflater.from(requireContext())
        var checkedViewId = View.NO_ID

        val allChip = createFilterChip(inflater, b.networkFilterChips, getString(R.string.stats_filter_all))
        allChip.tag = ""
        b.networkFilterChips.addView(allChip)
        if (selectedNetworkFilterId == null) {
            checkedViewId = allChip.id
        }

        for (net in networks) {
            val chip = createFilterChip(inflater, b.networkFilterChips, networkDisplayName(net))
            chip.tag = net.id
            b.networkFilterChips.addView(chip)
            if (selectedNetworkFilterId == net.id) {
                checkedViewId = chip.id
            }
        }

        if (checkedViewId == View.NO_ID) {
            checkedViewId = allChip.id
            selectedNetworkFilterId = null
        }
        b.networkFilterChips.check(checkedViewId)
        ignoreNetworkFilterChange = false

        b.networkFilterChips.setOnCheckedStateChangeListener { group, checkedIds ->
            if (ignoreNetworkFilterChange) return@setOnCheckedStateChangeListener
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val chip = group.findViewById<Chip>(checkedId) ?: return@setOnCheckedStateChangeListener
            val netId = (chip.tag as? String)?.trim()?.takeIf { it.isNotEmpty() }
            if (selectedNetworkFilterId != netId) {
                selectedNetworkFilterId = netId
                refreshHistoryStats()
            }
        }
    }

    private fun createFilterChip(
        inflater: LayoutInflater,
        parent: ViewGroup,
        text: String
    ): Chip {
        val chip = Chip(
            requireContext(),
            null,
            com.google.android.material.R.attr.chipStyle
        ).apply {
            id = View.generateViewId()
            this.text = text
            isCheckable = true
            isClickable = true
        }
        return chip
    }

    private fun renderLiveStats(snapshot: LiveStatsSnapshot?) {
        val b = _binding ?: return
        val rxBps = snapshot?.totalRxBps ?: 0L
        val txBps = snapshot?.totalTxBps ?: 0L
        b.liveRxSpeedText.text = getString(R.string.stats_rx_format, TrafficFormatter.formatBps(rxBps))
        b.liveTxSpeedText.text = getString(R.string.stats_tx_format, TrafficFormatter.formatBps(txBps))
        b.liveSpeedChart.setSpeedPoints(snapshot?.points.orEmpty())
    }

    private fun refreshHistoryStats() {
        if (_binding == null) return
        val period = selectedPeriod
        val netFilter = selectedNetworkFilterId
        val appContext = requireContext().applicationContext
        val systemLabel = appContext.getString(R.string.stats_uid_system)
        val unknownOtherLabel = appContext.getString(R.string.stats_uid_unknown_other)

        historyLoadJob?.cancel()
        historyLoadJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val nowSec = System.currentTimeMillis() / 1000L
                val (sinceSec, daily) = when (period) {
                    HistoryPeriod.H24 -> (nowSec - 23L * TrafficFormatter.SECONDS_PER_HOUR) to false
                    HistoryPeriod.D7 -> (nowSec - 6L * TrafficFormatter.SECONDS_PER_DAY) to true
                    HistoryPeriod.D30 -> (nowSec - 29L * TrafficFormatter.SECONDS_PER_DAY) to true
                }
                val buckets = statsDb.queryVolumeBuckets(
                    sinceEpochSec = sinceSec,
                    nowSec = nowSec,
                    daily = daily,
                    networkId = netFilter
                )
                val totalRx = buckets.sumOf { it.rxBytes }
                val totalTx = buckets.sumOf { it.txBytes }
                val exits = statsDb.queryTotalsByExit(
                    sinceEpochSec = sinceSec,
                    networkId = netFilter
                )
                val topApps = statsDb.queryTotalsByApp(
                    sinceEpochSec = sinceSec,
                    networkId = netFilter,
                    limit = TOP_APPS_LIMIT
                )
                val pm = appContext.packageManager
                val resolvedApps = topApps.map { row ->
                    ResolvedAppRow(
                        item = row,
                        appInfo = resolveAppInfo(appContext, pm, row.uid, systemLabel, unknownOtherLabel)
                    )
                }
                val netNames = store.loadNetworks().associate { it.id to networkDisplayName(it) }
                HistoryLoadResult(
                    buckets = buckets,
                    daily = daily,
                    totalRx = totalRx,
                    totalTx = totalTx,
                    exits = exits,
                    apps = resolvedApps,
                    networkNamesById = netNames
                )
            }
            renderHistoryResult(result)
        }
    }

    private fun resolveAppInfo(
        appContext: Context,
        pm: PackageManager,
        uid: Int,
        systemLabel: String,
        unknownOtherLabel: String
    ): CachedAppInfo {
        appInfoCache[uid]?.let { return it }
        val resolved = when {
            uid == 0 -> CachedAppInfo(label = systemLabel, icon = null)
            uid < 0 -> CachedAppInfo(label = unknownOtherLabel, icon = null)
            else -> {
                val packages = runCatching { pm.getPackagesForUid(uid) }.getOrNull()
                val primaryPkg = packages?.firstOrNull()
                if (primaryPkg.isNullOrBlank()) {
                    CachedAppInfo(label = appContext.getString(R.string.stats_unknown_uid, uid), icon = null)
                } else {
                    val label = runCatching {
                        @Suppress("DEPRECATION")
                        val appInfo = pm.getApplicationInfo(primaryPkg, 0)
                        pm.getApplicationLabel(appInfo).toString()
                    }.getOrDefault(primaryPkg)
                    val icon = runCatching { pm.getApplicationIcon(primaryPkg) }.getOrNull()
                    CachedAppInfo(label = label, icon = icon)
                }
            }
        }
        appInfoCache[uid] = resolved
        return resolved
    }

    private fun renderHistoryResult(result: HistoryLoadResult) {
        val b = _binding ?: return
        b.periodRxTotalText.text = getString(
            R.string.stats_rx_format,
            TrafficFormatter.formatBytes(result.totalRx)
        )
        b.periodTxTotalText.text = getString(
            R.string.stats_tx_format,
            TrafficFormatter.formatBytes(result.totalTx)
        )
        b.historyVolumeChart.setVolumeBuckets(result.buckets, daily = result.daily)

        val inflater = LayoutInflater.from(requireContext())

        b.exitsStatsContainer.removeAllViews()
        if (result.exits.isEmpty()) {
            b.exitsStatsEmptyText.visibility = View.VISIBLE
        } else {
            b.exitsStatsEmptyText.visibility = View.GONE
            for (exit in result.exits) {
                val rowBinding = ItemStatsExitRowBinding.inflate(inflater, b.exitsStatsContainer, false)
                val netName = result.networkNamesById[exit.networkId]
                    ?: exit.networkId.ifBlank { getString(R.string.stats_other_label) }
                rowBinding.statsExitNetworkName.text = netName
                rowBinding.statsExitIp.text = exit.exitIp.ifBlank {
                    if (exit.networkId.isBlank()) {
                        getString(R.string.stats_other_label)
                    } else {
                        getString(R.string.stats_direct_exit)
                    }
                }
                rowBinding.statsExitTraffic.text = getString(
                    R.string.stats_rx_tx_format,
                    TrafficFormatter.formatBytes(exit.rxBytes),
                    TrafficFormatter.formatBytes(exit.txBytes)
                )
                b.exitsStatsContainer.addView(rowBinding.root)
            }
        }

        b.topAppsContainer.removeAllViews()
        if (result.apps.isEmpty()) {
            b.topAppsEmptyText.visibility = View.VISIBLE
        } else {
            b.topAppsEmptyText.visibility = View.GONE
            for (resolved in result.apps) {
                val rowBinding = ItemStatsAppRowBinding.inflate(inflater, b.topAppsContainer, false)
                rowBinding.statsAppIcon.setImageDrawable(resolved.appInfo.icon)
                rowBinding.statsAppName.text = resolved.appInfo.label
                val netName = result.networkNamesById[resolved.item.primaryNetworkId]
                    ?: resolved.item.primaryNetworkId.ifBlank { getString(R.string.stats_other_label) }
                val exitLabel = resolved.item.primaryExitIp.ifBlank {
                    if (resolved.item.primaryNetworkId.isBlank()) {
                        getString(R.string.stats_other_label)
                    } else {
                        getString(R.string.stats_direct_exit)
                    }
                }
                rowBinding.statsAppSub.text = getString(R.string.app_route_summary_format, netName, exitLabel)
                rowBinding.statsAppTraffic.text = getString(
                    R.string.stats_rx_tx_format,
                    TrafficFormatter.formatBytes(resolved.item.rxBytes),
                    TrafficFormatter.formatBytes(resolved.item.txBytes)
                )
                b.topAppsContainer.addView(rowBinding.root)
            }
        }
    }

    private fun confirmAndResetStats() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.stats_reset_confirm_title)
            .setMessage(R.string.stats_reset_confirm_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.stats_reset_confirm_action) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        statsDb.resetAll()
                    }
                    if (_binding != null) {
                        refreshHistoryStats()
                        Snackbar.make(binding.root, R.string.stats_reset_done, Snackbar.LENGTH_SHORT)
                            .show()
                    }
                }
            }
            .show()
    }

    private fun networkDisplayName(net: StoredNetworkProfile): String {
        return net.name.ifBlank { net.certName.ifBlank { net.id } }
    }

    companion object {
        private const val TOP_APPS_LIMIT = 15
        private const val HISTORY_REFRESH_INTERVAL_MS = 15_000L
    }
}
