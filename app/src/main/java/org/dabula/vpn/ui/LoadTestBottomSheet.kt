package org.dabula.vpn.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.launch
import org.dabula.vpn.R
import org.dabula.vpn.databinding.BottomSheetLoadTestBinding
import org.dabula.vpn.vpn.DabulaVpnService
import org.dabula.vpn.vpn.VpnStateBus
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class LoadTestBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetLoadTestBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetLoadTestBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        val sheet = (dialog as? BottomSheetDialog)
            ?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?: return
        val behavior = BottomSheetBehavior.from(sheet)
        behavior.state = BottomSheetBehavior.STATE_EXPANDED
        behavior.skipCollapsed = true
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

        binding.runTestButton.setOnClickListener {
            if (VpnStateBus.loadTestRunning.value) return@setOnClickListener
            if (!VpnStateBus.state.value.running) {
                Toast.makeText(requireContext(), R.string.load_test_connect_first, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val configJson = selectedPresetConfigJson()
            val netId = VpnStateBus.selectedNetworkId.value
            DabulaVpnService.runLoadTest(requireContext(), configJson, netId)
        }

        binding.copyReportButton.setOnClickListener {
            val raw = VpnStateBus.lastLoadTestJson.value.orEmpty()
            val report = formatLoadTestReport(raw)
            if (report.isBlank()) return@setOnClickListener
            val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText(getString(R.string.load_test_sheet_title), report))
            Toast.makeText(requireContext(), R.string.load_test_copied, Toast.LENGTH_SHORT).show()
        }

        renderState(
            running = VpnStateBus.loadTestRunning.value,
            rawJson = VpnStateBus.lastLoadTestJson.value
        )

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    VpnStateBus.loadTestRunning.collect { running ->
                        renderState(running = running, rawJson = VpnStateBus.lastLoadTestJson.value)
                    }
                }
                launch {
                    VpnStateBus.lastLoadTestJson.collect { rawJson ->
                        renderState(running = VpnStateBus.loadTestRunning.value, rawJson = rawJson)
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun selectedPresetConfigJson(): String {
        return when (binding.modeChipGroup.checkedChipId) {
            R.id.chipModeAll -> PRESET_ALL_EXITS_JSON
            R.id.chipModeSustained -> PRESET_SUSTAINED_JSON
            else -> PRESET_ACTIVE_EXIT_JSON
        }
    }

    private fun renderState(running: Boolean, rawJson: String?) {
        val b = _binding ?: return
        b.runTestButton.isEnabled = !running
        b.runTestButton.setText(if (running) R.string.load_test_running else R.string.load_test_start)
        b.loadTestProgress.visibility = if (running) View.VISIBLE else View.GONE
        b.chipModeActive.isEnabled = !running
        b.chipModeAll.isEnabled = !running
        b.chipModeSustained.isEnabled = !running

        val formatted = rawJson?.let { formatLoadTestReport(it) }.orEmpty()
        val hasReport = formatted.isNotBlank()
        b.copyReportButton.isEnabled = hasReport
        b.copyReportButton.alpha = if (hasReport) 1.0f else 0.4f

        if (!hasReport) {
            b.reportContentText.setText(if (running) R.string.load_test_running else R.string.load_test_empty)
            b.reportContentText.setTextColor(
                ContextCompat.getColor(requireContext(), R.color.dabula_on_surface_variant)
            )
            return
        }

        b.reportContentText.setTextColor(
            ContextCompat.getColor(requireContext(), R.color.dabula_on_surface)
        )
        b.reportContentText.text = formatted
    }

    companion object {
        const val TAG = "LoadTestBottomSheet"

        const val PRESET_ACTIVE_EXIT_JSON =
            """{"bytes":1048576,"concurrency":2,"check_ip":true,"timeout_sec":20}"""
        const val PRESET_ALL_EXITS_JSON =
            """{"exits":["all"],"bytes":1048576,"concurrency":1,"check_ip":true,"timeout_sec":15}"""
        const val PRESET_SUSTAINED_JSON =
            """{"bytes":1048576,"duration_sec":30,"concurrency":2,"check_ip":true,"timeout_sec":15}"""

        fun newInstance(): LoadTestBottomSheet = LoadTestBottomSheet()

        fun formatLoadTestReport(rawJson: String): String {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty()) return ""

            val root = runCatching { JSONObject(trimmed) }.getOrElse {
                return trimmed
            }

            val lines = mutableListOf<String>()
            val networkId = root.optString("network_id", "").trim()
            val topError = root.optString("error", "").trim()
            val durationMs = root.optLong("duration_ms", 0L)
            val totalBytes = root.optLong("total_bytes", 0L)
            val avgMbps = root.optDouble("avg_mbps", 0.0)
            val results = root.optJSONArray("results") ?: JSONArray()
            val topSamples = root.optJSONArray("samples")

            if (networkId.isNotEmpty()) {
                lines += "Network: $networkId"
            }
            if (results.length() > 0 || totalBytes > 0L || avgMbps > 0.0) {
                val summaryParts = mutableListOf(
                    "Avg: ${formatMbps(avgMbps)}",
                    "Total: ${formatBytes(totalBytes)}"
                )
                if (durationMs > 0L) {
                    summaryParts += formatDuration(durationMs)
                }
                lines += summaryParts.joinToString(" · ")
            }
            if (topError.isNotEmpty()) {
                lines += "Error: $topError"
            }

            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                if (lines.isNotEmpty()) lines += ""

                val exitIp = item.optString("exit_ip", "").trim()
                val exitName = item.optString("exit_name", "").trim()
                val title = when {
                    exitName.isNotEmpty() && exitIp.isNotEmpty() -> "$exitName ($exitIp)"
                    exitName.isNotEmpty() -> exitName
                    exitIp.isNotEmpty() -> exitIp
                    else -> "Active exit"
                }

                val telemetry = item.optJSONObject("after") ?: item.optJSONObject("before")
                val pathLabel = formatPathLabel(telemetry)
                val header = if (pathLabel.isNotEmpty()) "$title · $pathLabel" else title
                lines += header

                val extIp = item.optString("external_ip", "").trim()
                val extIpErr = item.optString("external_ip_error", "").trim()
                when {
                    extIp.isNotEmpty() -> lines += "  IP: $extIp"
                    extIpErr.isNotEmpty() -> lines += "  IP error: $extIpErr"
                }

                val mbps = item.optDouble("mbps", 0.0)
                val ttfbMs = item.optDouble("ttfb_ms", 0.0)
                val bytes = item.optLong("bytes", 0L)
                val chunksOk = item.optInt("chunks_ok", 0)
                val chunksFailed = item.optInt("chunks_failed", 0)
                val itemErr = item.optString("error", "").trim()

                lines += "  Speed: ${formatMbps(mbps)} · TTFB ${formatMs(ttfbMs)} · ${formatBytes(bytes)}"
                lines += "  Chunks: $chunksOk ok / $chunksFailed failed"
                if (itemErr.isNotEmpty()) {
                    lines += "  Error: $itemErr"
                }

                val itemSamples = item.optJSONArray("samples")
                    ?: if (results.length() == 1) topSamples else null
                if (itemSamples != null && itemSamples.length() > 0) {
                    lines += "  Timeline (${itemSamples.length()} samples):"
                    for (j in 0 until itemSamples.length()) {
                        val s = itemSamples.optJSONObject(j) ?: continue
                        val elapsedSec = s.optDouble("elapsed_sec", 0.0)
                        val sMbps = s.optDouble("mbps", 0.0)
                        val sTtfbMs = s.optDouble("ttfb_ms", 0.0)
                        val sBytes = s.optLong("bytes", 0L)
                        val sDirect = s.optBoolean("direct", false)
                        val sVia = s.optString("via", "").trim()
                        val sErr = s.optString("error", "").trim()

                        val sPath = when {
                            sDirect -> "direct"
                            sVia.isNotEmpty() -> "via $sVia"
                            else -> ""
                        }
                        val parts = mutableListOf(
                            String.format(Locale.US, "+%.1fs", elapsedSec),
                            formatMbps(sMbps),
                            "TTFB ${formatMs(sTtfbMs)}",
                            formatBytes(sBytes)
                        )
                        if (sPath.isNotEmpty()) parts += sPath
                        if (sErr.isNotEmpty()) parts += "err: $sErr"
                        lines += "    ${parts.joinToString(" · ")}"
                    }
                }
            }

            if (results.length() == 0 && topSamples != null && topSamples.length() > 0) {
                if (lines.isNotEmpty()) lines += ""
                lines += "Timeline (${topSamples.length()} samples):"
                for (j in 0 until topSamples.length()) {
                    val s = topSamples.optJSONObject(j) ?: continue
                    val elapsedSec = s.optDouble("elapsed_sec", 0.0)
                    val sMbps = s.optDouble("mbps", 0.0)
                    val sTtfbMs = s.optDouble("ttfb_ms", 0.0)
                    val sBytes = s.optLong("bytes", 0L)
                    val sErr = s.optString("error", "").trim()
                    val parts = mutableListOf(
                        String.format(Locale.US, "+%.1fs", elapsedSec),
                        formatMbps(sMbps),
                        "TTFB ${formatMs(sTtfbMs)}",
                        formatBytes(sBytes)
                    )
                    if (sErr.isNotEmpty()) parts += "err: $sErr"
                    lines += "  ${parts.joinToString(" · ")}"
                }
            }

            return lines.joinToString("\n")
        }

        private fun formatPathLabel(telemetry: JSONObject?): String {
            if (telemetry == null) return ""
            val direct = telemetry.optBoolean("direct", false)
            if (direct) return "direct"
            val viaName = telemetry.optString("via_name", "").trim()
            if (viaName.isNotEmpty()) return "via $viaName"
            val via = telemetry.optString("via", "").trim()
            if (via.isNotEmpty()) return "via $via"
            return ""
        }

        private fun formatMbps(mbps: Double): String {
            val safe = if (mbps.isFinite() && mbps >= 0.0) mbps else 0.0
            return String.format(Locale.US, "%.2f Mbps", safe)
        }

        private fun formatMs(ms: Double): String {
            val safe = if (ms.isFinite() && ms >= 0.0) ms else 0.0
            return String.format(Locale.US, "%.0f ms", safe)
        }

        private fun formatDuration(durationMs: Long): String {
            val safeMs = durationMs.coerceAtLeast(0L)
            return if (safeMs >= 1000L) {
                String.format(Locale.US, "%.1fs", safeMs / 1000.0)
            } else {
                "${safeMs}ms"
            }
        }

        private fun formatBytes(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return when {
                safe >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB", safe / (1024.0 * 1024.0))
                safe >= 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
                else -> "$safe B"
            }
        }
    }
}
