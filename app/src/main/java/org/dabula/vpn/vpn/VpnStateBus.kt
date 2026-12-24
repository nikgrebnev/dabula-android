package org.dabula.vpn.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.dabula.vpn.model.VpnRuntimeState

object VpnStateBus {
    private const val MAX_LOG_LINES = 200

    private val _state = MutableStateFlow(VpnRuntimeState())
    val state: StateFlow<VpnRuntimeState> = _state.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    fun updateState(transform: (VpnRuntimeState) -> VpnRuntimeState) {
        _state.update(transform)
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
