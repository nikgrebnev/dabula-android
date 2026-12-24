package org.dabula.vpn.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import org.dabula.vpn.R
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.databinding.FragmentMoreBinding
import org.dabula.vpn.model.MultiNodeStatus
import org.dabula.vpn.vpn.VpnStateBus

class MoreFragment : Fragment() {

    private var _binding: FragmentMoreBinding? = null
    private val binding get() = _binding!!

    private lateinit var store: ProfileStore

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentMoreBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        store = ProfileStore.getInstance(requireContext())

        binding.infoUidRoutingText.setText(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                R.string.more_info_uid_routing_ok
            } else {
                R.string.more_info_uid_routing_no
            }
        )
        binding.infoVersionText.text = getString(R.string.more_info_version, resolveVersionName())

        binding.networksRow.setOnClickListener {
            (activity as? MainHostActions)?.openNetworksSheet()
        }
        binding.mapRow.setOnClickListener {
            startActivity(WebToolActivity.createIntent(requireContext(), WebToolActivity.MODE_MAP))
        }
        binding.alwaysOnVpnRow.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(
                    requireContext(),
                    R.string.more_always_on_unavailable,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        binding.logsRow.setOnClickListener {
            if (childFragmentManager.findFragmentByTag(LogsBottomSheet.TAG) == null) {
                LogsBottomSheet.newInstance().show(childFragmentManager, LogsBottomSheet.TAG)
            }
        }
        binding.loadTestRow.setOnClickListener {
            if (childFragmentManager.findFragmentByTag(LoadTestBottomSheet.TAG) == null) {
                LoadTestBottomSheet.newInstance().show(childFragmentManager, LoadTestBottomSheet.TAG)
            }
        }
        binding.webPanelRow.setOnClickListener {
            startActivity(WebToolActivity.createIntent(requireContext(), WebToolActivity.MODE_PANEL))
        }

        refreshNetworkCounts()
        renderMultiNodeStatus(VpnStateBus.multiNodeStatus.value)
        renderLogsCount(VpnStateBus.logs.value)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    VpnStateBus.multiNodeStatus.collect { status ->
                        renderMultiNodeStatus(status)
                    }
                }
                launch {
                    VpnStateBus.logs.collect { lines ->
                        renderLogsCount(lines)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null && !isHidden) {
            refreshNetworkCounts()
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && _binding != null) {
            refreshNetworkCounts()
        }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun refreshNetworkCounts() {
        val b = _binding ?: return
        val networks = store.loadNetworks()
        val activeCount = networks.count { it.enabled }
        b.networksSubtitleText.text = getString(
            R.string.more_networks_subtitle,
            activeCount,
            networks.size
        )
    }

    private fun renderMultiNodeStatus(status: MultiNodeStatus?) {
        val b = _binding ?: return
        val tunIp = status?.tunIp?.trim()?.takeIf { it.isNotEmpty() } ?: "—"
        b.infoTunIpText.text = getString(R.string.more_info_tun_ip, tunIp)
        refreshNetworkCounts()
    }

    private fun renderLogsCount(lines: List<String>) {
        val b = _binding ?: return
        b.logsSubtitleText.text = getString(R.string.more_logs_subtitle, lines.size)
    }

    private fun resolveVersionName(): String {
        val ctx = requireContext()
        @Suppress("DEPRECATION")
        val version = runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        }.getOrNull().orEmpty().trim()
        return version.ifEmpty { "—" }
    }
}
