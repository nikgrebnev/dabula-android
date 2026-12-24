package org.dabula.vpn.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.dabula.vpn.model.LiveStatsSnapshot
import org.dabula.vpn.model.MultiNodeStatus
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
}
