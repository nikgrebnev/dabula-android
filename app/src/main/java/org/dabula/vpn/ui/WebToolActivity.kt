package org.dabula.vpn.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.chip.Chip
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.dabula.vpn.R
import org.dabula.vpn.databinding.ActivityWebToolBinding
import org.dabula.vpn.model.MultiNodeStatus
import org.dabula.vpn.model.NetworkRuntimeStatus
import org.dabula.vpn.model.NodeStatusSnapshot
import org.dabula.vpn.model.VpnRuntimeState
import org.dabula.vpn.vpn.LoopbackUrlValidator
import org.dabula.vpn.vpn.VpnStateBus
import java.io.ByteArrayInputStream

class WebToolActivity : AppCompatActivity() {

    private lateinit var binding: ActivityWebToolBinding
    private lateinit var mode: String

    private var lastLoadedUrl: String? = null
    private var currentTargetUrl: String? = null
    private var wasRunning: Boolean = false
    private var hasMainFrameError: Boolean = false
    private var mainFrameRetryCount: Int = 0
    private var pendingRetryRunnable: Runnable? = null

    private var renderedSwitcherItems: List<Pair<String, String>>? = null
    private var ignoreChipChange: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityWebToolBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets()

        mode = intent.getStringExtra(EXTRA_MODE)?.takeIf { it == MODE_MAP } ?: MODE_PANEL

        setupToolbar()
        setupWebView()
        setupBackNavigation()

        binding.retryButton.setOnClickListener {
            retryOrReload()
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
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

    override fun onDestroy() {
        cancelPendingRetry()
        binding.webView.stopLoading()
        (binding.webView.parent as? ViewGroup)?.removeView(binding.webView)
        binding.webView.destroy()
        super.onDestroy()
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, windowInsets ->
            val bars = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            windowInsets
        }
    }

    private fun setupToolbar() {
        binding.webToolToolbar.setTitle(
            if (mode == MODE_MAP) R.string.more_map_title else R.string.more_web_panel_title
        )
        binding.webToolToolbar.setNavigationOnClickListener { finish() }
        binding.webToolToolbar.menu.add(0, MENU_ID_REFRESH, 0, R.string.retry).apply {
            setIcon(R.drawable.ic_refresh)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        }
        binding.webToolToolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == MENU_ID_REFRESH) {
                retryOrReload()
                true
            } else {
                false
            }
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (binding.webView.visibility == View.VISIBLE && binding.webView.canGoBack()) {
                        binding.webView.goBack()
                    } else {
                        finish()
                    }
                }
            }
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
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
                Toast.makeText(
                    this@WebToolActivity,
                    R.string.blocked_external_url,
                    Toast.LENGTH_SHORT
                ).show()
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
                if (request?.isForMainFrame != true || isFinishing || isDestroyed) return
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
                        if (isFinishing || isDestroyed) return@Runnable
                        if (VpnStateBus.state.value.running &&
                            LoopbackUrlValidator.isAllowedUrl(
                                target,
                                VpnStateBus.allowedLoopbackPorts()
                            )
                        ) {
                            binding.webView.loadUrl(target!!)
                        }
                    }
                    pendingRetryRunnable = retryTask
                    binding.webView.postDelayed(retryTask, AUTO_RETRY_DELAY_MS)
                } else {
                    hasMainFrameError = true
                    binding.webView.visibility = View.GONE
                    binding.placeholderContainer.visibility = View.GONE
                    binding.errorContainer.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun cancelPendingRetry() {
        pendingRetryRunnable?.let { runnable ->
            binding.webView.removeCallbacks(runnable)
        }
        pendingRetryRunnable = null
    }

    private fun retryOrReload() {
        val target = currentTargetUrl
        val running = VpnStateBus.state.value.running
        val allowedPorts = VpnStateBus.allowedLoopbackPorts()
        if (!running || !LoopbackUrlValidator.isAllowedUrl(target, allowedPorts)) {
            return
        }
        cancelPendingRetry()
        mainFrameRetryCount = 0
        hasMainFrameError = false
        binding.errorContainer.visibility = View.GONE
        binding.placeholderContainer.visibility = View.GONE
        binding.webView.visibility = View.VISIBLE
        lastLoadedUrl = target
        binding.webView.loadUrl(target!!)
    }

    private fun renderNetworkSwitcher(
        multiNodeStatus: MultiNodeStatus?,
        selectedId: String?
    ): String? {
        val runtimeNetworks = multiNodeStatus?.networks.orEmpty()
        val items = runtimeNetworks.map { net -> net.id to net.name.ifBlank { net.id } }

        if (items.size <= 1) {
            binding.networkSwitcherBar.visibility = View.GONE
            renderedSwitcherItems = null
            return items.firstOrNull()?.first
        }

        binding.networkSwitcherBar.visibility = View.VISIBLE
        val effectiveSelectedId = selectedId?.takeIf { id -> items.any { it.first == id } }
            ?: multiNodeStatus?.defaultOrPrimaryNetwork()?.id?.takeIf { id -> items.any { it.first == id } }
            ?: items.first().first

        if (renderedSwitcherItems != items) {
            renderedSwitcherItems = items
            ignoreChipChange = true
            binding.networkSwitcherChips.setOnCheckedStateChangeListener(null)
            binding.networkSwitcherChips.removeAllViews()

            for ((id, name) in items) {
                val chip = Chip(
                    this,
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

    private fun selectTargetUrl(
        network: NetworkRuntimeStatus?,
        state: VpnRuntimeState
    ): String {
        val baseUrl = if (mode == MODE_MAP) {
            network?.mapUrl()
                ?: state.mapUrl.ifBlank { NodeStatusSnapshot.DEFAULT_MAP_URL }
        } else {
            network?.panelUrl()
                ?: state.panelUrl.ifBlank { NodeStatusSnapshot.DEFAULT_PANEL_URL }
        }
        return AppLanguageHelper.appendLangParam(
            baseUrl,
            AppLanguageHelper.resolveWebLanguage(resources.configuration)
        )
    }

    private fun renderState(
        state: VpnRuntimeState,
        multiNodeStatus: MultiNodeStatus?,
        selectedId: String?
    ) {
        val activeNetworkId = renderNetworkSwitcher(multiNodeStatus, selectedId)
        val activeNetwork = multiNodeStatus?.findNetwork(activeNetworkId)
            ?: multiNodeStatus?.defaultOrPrimaryNetwork()
        val targetUrl = selectTargetUrl(activeNetwork, state)
        currentTargetUrl = targetUrl
        val allowedPorts = VpnStateBus.allowedLoopbackPorts()

        if (state.running && LoopbackUrlValidator.isAllowedUrl(targetUrl, allowedPorts)) {
            binding.placeholderContainer.visibility = View.GONE
            if (!wasRunning || lastLoadedUrl != targetUrl) {
                cancelPendingRetry()
                mainFrameRetryCount = 0
                hasMainFrameError = false
                binding.errorContainer.visibility = View.GONE
                binding.webView.visibility = View.VISIBLE
                lastLoadedUrl = targetUrl
                binding.webView.loadUrl(targetUrl)
            } else if (!hasMainFrameError) {
                binding.errorContainer.visibility = View.GONE
                binding.webView.visibility = View.VISIBLE
            }
            wasRunning = true
            return
        }

        cancelPendingRetry()
        mainFrameRetryCount = 0
        hasMainFrameError = false
        if (wasRunning || lastLoadedUrl != null) {
            binding.webView.stopLoading()
            binding.webView.loadUrl("about:blank")
            lastLoadedUrl = null
        }
        wasRunning = false
        binding.webView.visibility = View.GONE
        binding.errorContainer.visibility = View.GONE
        binding.placeholderContainer.visibility = View.VISIBLE
    }

    companion object {
        const val EXTRA_MODE = "extra_mode"
        const val MODE_MAP = "map"
        const val MODE_PANEL = "panel"
        private const val MENU_ID_REFRESH = 1
        private const val AUTO_RETRY_DELAY_MS = 400L

        fun createIntent(context: Context, mode: String): Intent {
            return Intent(context, WebToolActivity::class.java).putExtra(EXTRA_MODE, mode)
        }
    }
}
