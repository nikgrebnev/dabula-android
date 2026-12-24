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
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch
import org.dabula.vpn.R
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.databinding.FragmentLoopbackWebBinding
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

    protected abstract fun selectUrl(state: VpnRuntimeState): String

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
                if (LoopbackUrlValidator.isAllowedUrl(target)) {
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
                if (LoopbackUrlValidator.isAllowedSubresourceUrl(target)) {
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
                if (!VpnStateBus.state.value.running || !LoopbackUrlValidator.isAllowedUrl(target)) {
                    return
                }
                if (mainFrameRetryCount < 1) {
                    mainFrameRetryCount++
                    cancelPendingRetry()
                    val retryTask = Runnable {
                        val b = _binding ?: return@Runnable
                        if (VpnStateBus.state.value.running && LoopbackUrlValidator.isAllowedUrl(target)) {
                            b.webView.loadUrl(target!!)
                        }
                    }
                    pendingRetryRunnable = retryTask
                    binding.webView.postDelayed(retryTask, AUTO_RETRY_DELAY_MS)
                } else {
                    Snackbar.make(binding.root, R.string.webview_load_failed, Snackbar.LENGTH_LONG)
                        .setAction(R.string.retry) {
                            val b = _binding ?: return@setAction
                            if (VpnStateBus.state.value.running && LoopbackUrlValidator.isAllowedUrl(target)) {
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
                VpnStateBus.state.collect { state ->
                    renderState(state)
                }
            }
        }
    }

    override fun onDestroyView() {
        cancelPendingRetry()
        binding.webView.stopLoading()
        (binding.webView.parent as? ViewGroup)?.removeView(binding.webView)
        binding.webView.destroy()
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

    private fun renderState(state: VpnRuntimeState) {
        val targetUrl = selectUrl(state)
        if (state.running && LoopbackUrlValidator.isAllowedUrl(targetUrl)) {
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
}

class MapWebFragment : LoopbackWebFragment() {
    override fun selectUrl(state: VpnRuntimeState): String = state.mapUrl
}
