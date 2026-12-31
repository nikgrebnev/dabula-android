package org.dabula.vpn.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.dabula.vpn.model.LiveStatsSnapshot
import org.dabula.vpn.model.MultiNodeStatus
import org.dabula.vpn.model.NetworkSyncRuntimeStatus
import org.dabula.vpn.model.SplitMode
import org.dabula.vpn.model.VpnRuntimeState

object VpnStateBus {
    private const val MAX_LOG_LINES = 200

    private val _state = MutableStateFlow(VpnRuntimeState())
    val state: StateFlow<VpnRuntimeState> = _state.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _multiNodeStatus = MutableStateFlow<MultiNodeStatus?>(null)
    val multiNodeStatus: StateFlow<MultiNodeStatus?> = _multiNodeStatus.asStateFlow()

    private val _liveStats = MutableStateFlow<LiveStatsSnapshot?>(null)
    val liveStats: StateFlow<LiveStatsSnapshot?> = _liveStats.asStateFlow()

    private val _selectedNetworkId = MutableStateFlow<String?>(null)
    val selectedNetworkId: StateFlow<String?> = _selectedNetworkId.asStateFlow()

    private val _liveStatsWindowSec = MutableStateFlow(60)
    val liveStatsWindowSec: StateFlow<Int> = _liveStatsWindowSec.asStateFlow()

    private val _pinnedExits = MutableStateFlow<Map<String, String>>(emptyMap())
    val pinnedExits: StateFlow<Map<String, String>> = _pinnedExits.asStateFlow()

    private val _appliedSplitConfig = MutableStateFlow<Pair<SplitMode, Set<String>>?>(null)
    val appliedSplitConfig: StateFlow<Pair<SplitMode, Set<String>>?> = _appliedSplitConfig.asStateFlow()

    private val _uiForeground = MutableStateFlow(false)
    val uiForeground: StateFlow<Boolean> = _uiForeground.asStateFlow()

    private val _loadTestRunning = MutableStateFlow(false)
    val loadTestRunning: StateFlow<Boolean> = _loadTestRunning.asStateFlow()

    private val _lastLoadTestJson = MutableStateFlow<String?>(null)
    val lastLoadTestJson: StateFlow<String?> = _lastLoadTestJson.asStateFlow()

    private val _syncStatusMap = MutableStateFlow<Map<String, NetworkSyncRuntimeStatus>>(emptyMap())
    val syncStatusMap: StateFlow<Map<String, NetworkSyncRuntimeStatus>> = _syncStatusMap.asStateFlow()

    fun updateSyncStatus(networkId: String, status: NetworkSyncRuntimeStatus) {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return
        _syncStatusMap.update { current ->
            current + (cleanId to status.copy(networkId = cleanId))
        }
    }

    fun updateSyncStatus(
        networkId: String,
        transform: (NetworkSyncRuntimeStatus?) -> NetworkSyncRuntimeStatus
    ) {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return
        _syncStatusMap.update { current ->
            val next = transform(current[cleanId]).copy(networkId = cleanId)
            current + (cleanId to next)
        }
    }

    fun removeSyncStatus(networkId: String) {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return
        _syncStatusMap.update { current -> current - cleanId }
    }

    fun clearSyncStatus() {
        _syncStatusMap.value = emptyMap()
    }

    fun setUiForeground(foreground: Boolean) {
        _uiForeground.value = foreground
    }

    fun setLoadTestRunning(running: Boolean) {
        _loadTestRunning.value = running
    }

    fun setLastLoadTestJson(json: String?) {
        _lastLoadTestJson.value = json
    }

    fun updateState(transform: (VpnRuntimeState) -> VpnRuntimeState) {
        _state.update(transform)
    }

    fun updateMultiNodeStatus(status: MultiNodeStatus?) {
        _multiNodeStatus.value = status
    }

    fun updateLiveStats(snapshot: LiveStatsSnapshot?) {
        _liveStats.value = snapshot
    }

    fun selectNetwork(networkId: String?) {
        _selectedNetworkId.value = networkId?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun setPinnedExit(networkId: String, exitIp: String) {
        val cleanNetId = networkId.trim()
        if (cleanNetId.isEmpty()) return
        val cleanExitIp = exitIp.trim()
        _pinnedExits.update { current ->
            if (cleanExitIp.isEmpty()) {
                current - cleanNetId
            } else {
                current + (cleanNetId to cleanExitIp)
            }
        }
    }

    fun setPinnedExits(pins: Map<String, String>) {
        val normalized = linkedMapOf<String, String>()
        for ((netId, exitIp) in pins) {
            val cleanNetId = netId.trim()
            val cleanExitIp = exitIp.trim()
            if (cleanNetId.isNotEmpty() && cleanExitIp.isNotEmpty()) {
                normalized[cleanNetId] = cleanExitIp
            }
        }
        _pinnedExits.value = normalized.toMap()
    }

    fun clearPinnedExits() {
        _pinnedExits.value = emptyMap()
    }

    fun setAppliedSplitConfig(mode: SplitMode, packages: Set<String>) {
        _appliedSplitConfig.value = mode to packages.toSet()
    }

    fun clearAppliedSplitConfig() {
        _appliedSplitConfig.value = null
    }

    fun setLiveStatsWindowSec(sec: Int) {
        _liveStatsWindowSec.value = when (sec) {
            60, 900, 3600 -> sec
            else -> 60
        }
    }

    fun allowedLoopbackPorts(): Set<Int> {
        val dynamicPorts = _multiNodeStatus.value?.allowedLoopbackPorts().orEmpty()
        return LoopbackUrlValidator.BASELINE_PORTS + dynamicPorts
    }

    fun appendLog(level: String, line: String) {
        val formatted = "[$level] $line"
        _logs.update { current ->
            val next = if (current.size >= MAX_LOG_LINES) {
                current.drop(current.size - MAX_LOG_LINES + 1) + formatted
            } else {
                current + formatted
            }
            next
        }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }
}
