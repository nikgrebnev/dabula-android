package org.dabula.vpn.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.chip.Chip
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.dabula.vpn.R
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.databinding.FragmentLoopbackWebBinding
import org.dabula.vpn.model.MultiNodeStatus
import org.dabula.vpn.model.NetworkRuntimeStatus
import org.dabula.vpn.model.NodeStatusSnapshot
import org.dabula.vpn.model.VpnRuntimeState
import org.dabula.vpn.vpn.LoopbackUrlValidator
import org.dabula.vpn.vpn.VpnStateBus
import java.io.ByteArrayInputStream

abstract class LoopbackWebFragment : Fragment() {

    private var _binding: FragmentLoopbackWebBinding? = null
    private val binding get() = _binding!!

    private lateinit var store: ProfileStore
    private var lastLoadedUrl: String? = null
    private var wasRunning: Boolean = false
    private var mainFrameRetryCount: Int = 0
    private var pendingRetryRunnable: Runnable? = null

    private var renderedSwitcherItems: List<Pair<String, String>>? = null
    private var ignoreChipChange: Boolean = false

    protected abstract fun selectUrl(state: VpnRuntimeState): String

    protected abstract fun selectNetworkUrl(
        network: NetworkRuntimeStatus?,
        state: VpnRuntimeState
    ): String

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentLoopbackWebBinding.inflate(inflater, container, false)
        return binding.root
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        store = ProfileStore.getInstance(requireContext())

        binding.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }

        binding.webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val target = request?.url?.toString()
                if (LoopbackUrlValidator.isAllowedUrl(target, VpnStateBus.allowedLoopbackPorts())) {
                    return false
                }
                Snackbar.make(binding.root, R.string.blocked_external_url, Snackbar.LENGTH_SHORT).show()
                return true
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val target = request?.url?.toString()
                if (LoopbackUrlValidator.isAllowedSubresourceUrl(
                        target,
                        VpnStateBus.allowedLoopbackPorts()
                    )
                ) {
                    return super.shouldInterceptRequest(view, request)
                }
                return WebResourceResponse(
                    "text/plain",
                    "utf-8",
                    403,
                    "Forbidden",
                    emptyMap(),
                    ByteArrayInputStream(ByteArray(0))
                )
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame != true || _binding == null) return
                val target = request.url?.toString()
                val allowedPorts = VpnStateBus.allowedLoopbackPorts()
                if (!VpnStateBus.state.value.running ||
                    !LoopbackUrlValidator.isAllowedUrl(target, allowedPorts)
                ) {
                    return
                }
                if (mainFrameRetryCount < 1) {
                    mainFrameRetryCount++
                    cancelPendingRetry()
                    val retryTask = Runnable {
                        val b = _binding ?: return@Runnable
                        if (VpnStateBus.state.value.running &&
                            LoopbackUrlValidator.isAllowedUrl(
                                target,
                                VpnStateBus.allowedLoopbackPorts()
                            )
                        ) {
                            b.webView.loadUrl(target!!)
                        }
                    }
                    pendingRetryRunnable = retryTask
                    binding.webView.postDelayed(retryTask, AUTO_RETRY_DELAY_MS)
                } else {
                    Snackbar.make(binding.root, R.string.webview_load_failed, Snackbar.LENGTH_LONG)
                        .setAction(R.string.retry) {
                            val b = _binding ?: return@setAction
                            if (VpnStateBus.state.value.running &&
                                LoopbackUrlValidator.isAllowedUrl(
                                    target,
                                    VpnStateBus.allowedLoopbackPorts()
                                )
                            ) {
                                b.webView.loadUrl(target!!)
                            }
                        }
                        .show()
                }
            }
        }

        binding.placeholderCtaButton.setOnClickListener {
            val activity = activity as? MainActivity ?: return@setOnClickListener
            if (store.hasProfile()) {
                activity.startVpnFromUi()
            } else {
                activity.openQrScanner()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    VpnStateBus.state,
                    VpnStateBus.multiNodeStatus,
                    VpnStateBus.selectedNetworkId
                ) { state, multiNodeStatus, selectedId ->
                    Triple(state, multiNodeStatus, selectedId)
                }.collect { (state, multiNodeStatus, selectedId) ->
                    renderState(state, multiNodeStatus, selectedId)
                }
            }
        }
    }

    override fun onDestroyView() {
        cancelPendingRetry()
        binding.webView.stopLoading()
        (binding.webView.parent as? ViewGroup)?.removeView(binding.webView)
        binding.webView.destroy()
        renderedSwitcherItems = null
        _binding = null
        lastLoadedUrl = null
        wasRunning = false
        mainFrameRetryCount = 0
        super.onDestroyView()
    }

    private fun cancelPendingRetry() {
        pendingRetryRunnable?.let { runnable ->
            _binding?.webView?.removeCallbacks(runnable)
        }
        pendingRetryRunnable = null
    }

    private fun renderNetworkSwitcher(
        multiNodeStatus: MultiNodeStatus?,
        selectedId: String?
    ): String? {
        val runtimeNetworks = multiNodeStatus?.networks.orEmpty()
        val items: List<Pair<String, String>> = if (runtimeNetworks.isNotEmpty()) {
            runtimeNetworks.map { net -> net.id to net.name.ifBlank { net.id } }
        } else {
            store.loadNetworks()
                .filter { it.enabled }
                .map { net -> net.id to net.name.ifBlank { net.certName.ifBlank { net.id } } }
        }

        if (items.size <= 1) {
            binding.networkSwitcherBar.visibility = View.GONE
            renderedSwitcherItems = null
            return items.firstOrNull()?.first
        }

        binding.networkSwitcherBar.visibility = View.VISIBLE
        val effectiveSelectedId = selectedId?.takeIf { id -> items.any { it.first == id } }
            ?: multiNodeStatus?.defaultOrPrimaryNetwork()?.id?.takeIf { id -> items.any { it.first == id } }
            ?: store.getDefaultNetworkId()?.takeIf { id -> items.any { it.first == id } }
            ?: items.first().first

        if (renderedSwitcherItems != items) {
            renderedSwitcherItems = items
            ignoreChipChange = true
            binding.networkSwitcherChips.setOnCheckedStateChangeListener(null)
            binding.networkSwitcherChips.removeAllViews()

            for ((id, name) in items) {
                val chip = Chip(
                    requireContext(),
                    null,
                    com.google.android.material.R.attr.chipStyle
                ).apply {
                    this.id = View.generateViewId()
                    text = name
                    tag = id
                    isCheckable = true
                    isClickable = true
                }
                binding.networkSwitcherChips.addView(chip)
                if (id == effectiveSelectedId) {
                    binding.networkSwitcherChips.check(chip.id)
                }
            }
            ignoreChipChange = false

            binding.networkSwitcherChips.setOnCheckedStateChangeListener { group, checkedIds ->
                if (ignoreChipChange) return@setOnCheckedStateChangeListener
                val checkedViewId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
                val chip = group.findViewById<Chip>(checkedViewId) ?: return@setOnCheckedStateChangeListener
                val chosenId = chip.tag as? String ?: return@setOnCheckedStateChangeListener
                VpnStateBus.selectNetwork(chosenId)
            }
        } else {
            val group = binding.networkSwitcherChips
            for (i in 0 until group.childCount) {
                val chip = group.getChildAt(i) as? Chip ?: continue
                if (chip.tag == effectiveSelectedId && !chip.isChecked) {
                    ignoreChipChange = true
                    group.check(chip.id)
                    ignoreChipChange = false
                    break
                }
            }
        }

        return effectiveSelectedId
    }

    private fun renderState(
        state: VpnRuntimeState,
        multiNodeStatus: MultiNodeStatus?,
        selectedId: String?
    ) {
        val activeNetworkId = renderNetworkSwitcher(multiNodeStatus, selectedId)
        val activeNetwork = multiNodeStatus?.findNetwork(activeNetworkId)
            ?: multiNodeStatus?.defaultOrPrimaryNetwork()
        val targetUrl = selectNetworkUrl(activeNetwork, state)
        val allowedPorts = VpnStateBus.allowedLoopbackPorts()

        if (state.running && LoopbackUrlValidator.isAllowedUrl(targetUrl, allowedPorts)) {
            binding.placeholderContainer.visibility = View.GONE
            binding.webView.visibility = View.VISIBLE
            if (!wasRunning || lastLoadedUrl != targetUrl) {
                cancelPendingRetry()
                mainFrameRetryCount = 0
                lastLoadedUrl = targetUrl
                binding.webView.loadUrl(targetUrl)
            }
            wasRunning = true
            return
        }

        cancelPendingRetry()
        mainFrameRetryCount = 0
        if (wasRunning || lastLoadedUrl != null) {
            binding.webView.stopLoading()
            binding.webView.loadUrl("about:blank")
            lastLoadedUrl = null
        }
        wasRunning = false
        binding.webView.visibility = View.GONE
        binding.placeholderContainer.visibility = View.VISIBLE
        if (store.hasProfile()) {
            binding.placeholderTitle.setText(R.string.placeholder_disconnected_title)
            binding.placeholderBody.setText(R.string.placeholder_disconnected_body)
            binding.placeholderCtaButton.setText(R.string.connect)
            binding.placeholderCtaButton.isEnabled = !state.connecting
        } else {
            binding.placeholderTitle.setText(R.string.placeholder_no_profile_title)
            binding.placeholderBody.setText(R.string.placeholder_no_profile_body)
            binding.placeholderCtaButton.setText(R.string.scan_qr)
            binding.placeholderCtaButton.isEnabled = true
        }
    }

    companion object {
        private const val AUTO_RETRY_DELAY_MS = 400L
    }
}

class VpnWebFragment : LoopbackWebFragment() {
    override fun selectUrl(state: VpnRuntimeState): String = state.panelUrl

    override fun selectNetworkUrl(
        network: NetworkRuntimeStatus?,
        state: VpnRuntimeState
    ): String {
        return network?.panelUrl()
            ?: state.panelUrl.ifBlank { NodeStatusSnapshot.DEFAULT_PANEL_URL }
    }
}

class MapWebFragment : LoopbackWebFragment() {
    override fun selectUrl(state: VpnRuntimeState): String = state.mapUrl

    override fun selectNetworkUrl(
        network: NetworkRuntimeStatus?,
        state: VpnRuntimeState
    ): String {
        return network?.mapUrl()
            ?: state.mapUrl.ifBlank { NodeStatusSnapshot.DEFAULT_MAP_URL }
    }
}
