package org.dabula.vpn.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.dabula.vpn.R
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.databinding.ActivityMainBinding
import org.dabula.vpn.update.UpdateChecker
import org.dabula.vpn.vpn.DabulaVpnService
import org.dabula.vpn.vpn.VpnStateBus

class MainActivity : AppCompatActivity(), MainHostActions {

    private lateinit var binding: ActivityMainBinding
    private lateinit var store: ProfileStore
    private lateinit var importCoordinator: ProfileImportCoordinator

    private var homeFragment: HomeFragment? = null
    private var appsFragment: AppsFragment? = null
    private var statsFragment: StatsFragment? = null
    private var moreFragment: MoreFragment? = null

    private var currentTabId: Int = R.id.nav_home
    private var pendingAddNetworkScan: Boolean = false
    private var suppressNavSelection: Boolean = false

    private val vpnPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                DabulaVpnService.start(this)
            } else {
                Snackbar.make(binding.root, R.string.vpn_permission_denied, Snackbar.LENGTH_SHORT)
                    .show()
            }
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            requestVpnPermissionAndStart()
        }

    private val qrScannerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val wasAddNetwork = pendingAddNetworkScan
            pendingAddNetworkScan = false
            if (result.resultCode == RESULT_OK) {
                val data = result.data
                val replacedName = data?.getStringExtra(QrScanActivity.EXTRA_RESULT_REPLACED_NAME)
                val needsRestart =
                    data?.getBooleanExtra(QrScanActivity.EXTRA_RESULT_NEEDS_RESTART, true) ?: true

                if (!replacedName.isNullOrBlank()) {
                    Snackbar.make(
                        binding.root,
                        getString(R.string.qr_replaced_toast, replacedName),
                        Snackbar.LENGTH_SHORT
                    ).show()
                    onNetworksMutated(requiresVpnRestart = needsRestart)
                } else if (wasAddNetwork || needsRestart) {
                    onNetworksMutated(requiresVpnRestart = needsRestart)
                } else {
                    refreshFragmentsAfterMutation()
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets()

        store = ProfileStore.getInstance(this)
        importCoordinator = ProfileImportCoordinator(
            activity = this,
            store = store,
            hostActions = this,
            anchorView = binding.root
        )
        currentTabId = savedInstanceState?.getInt(STATE_CURRENT_TAB_ID, R.id.nav_home)
            ?: R.id.nav_home

        setupFragments(savedInstanceState)

        if (savedInstanceState == null) {
            importCoordinator.handleIncomingIntent(intent)
        }
        refreshUpdateBadge()
        triggerBackgroundUpdateCheck()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        importCoordinator.handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        VpnStateBus.setUiForeground(true)
        if (VpnStateBus.state.value.running) {
            DabulaVpnService.requestStatusRefresh(this)
        }
    }

    override fun onStop() {
        VpnStateBus.setUiForeground(false)
        super.onStop()
    }

    override fun onDestroy() {
        importCoordinator.dismiss()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(STATE_CURRENT_TAB_ID, currentTabId)
        super.onSaveInstanceState(outState)
    }

    private fun applyWindowInsets() {
        val initialBottomNavPadding = binding.bottomNav.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, windowInsets ->
            val bars = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            val imeBottom = (ime.bottom - bars.bottom).coerceAtLeast(0)
            v.setPadding(bars.left, bars.top, bars.right, imeBottom)
            windowInsets
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.bottomNav) { v, windowInsets ->
            val bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(
                v.paddingLeft,
                v.paddingTop,
                v.paddingRight,
                initialBottomNavPadding + bars.bottom
            )
            windowInsets
        }
    }

    private fun setupFragments(savedInstanceState: Bundle?) {
        if (savedInstanceState != null) {
            homeFragment = supportFragmentManager.findFragmentByTag(TAG_HOME) as? HomeFragment
            appsFragment = supportFragmentManager.findFragmentByTag(TAG_APPS) as? AppsFragment
            statsFragment = supportFragmentManager.findFragmentByTag(TAG_STATS) as? StatsFragment
            moreFragment = supportFragmentManager.findFragmentByTag(TAG_MORE) as? MoreFragment
        }

        val activeTarget = getOrCreateFragment(currentTabId)
        val tx = supportFragmentManager.beginTransaction()
        if (!activeTarget.isAdded) {
            tx.add(R.id.fragmentContainer, activeTarget, tagForTab(currentTabId))
        }
        for (frag in listOfNotNull(homeFragment, appsFragment, statsFragment, moreFragment)) {
            if (frag === activeTarget) {
                if (frag.isHidden) {
                    tx.show(frag)
                }
                tx.setMaxLifecycle(frag, Lifecycle.State.RESUMED)
            } else {
                if (!frag.isHidden) {
                    tx.hide(frag)
                }
                tx.setMaxLifecycle(frag, Lifecycle.State.CREATED)
            }
        }
        tx.commit()

        binding.bottomNav.setOnItemSelectedListener { item ->
            if (suppressNavSelection) {
                return@setOnItemSelectedListener true
            }
            val targetId = item.itemId
            if (targetId == currentTabId) {
                return@setOnItemSelectedListener true
            }
            if (currentTabId == R.id.nav_apps && appsFragment?.hasPendingBypassChanges() == true) {
                showPendingBypassSwitchDialog(targetId)
                return@setOnItemSelectedListener false
            }
            showTab(targetId)
            true
        }
    }

    private fun tagForTab(menuItemId: Int): String {
        return when (menuItemId) {
            R.id.nav_apps -> TAG_APPS
            R.id.nav_stats -> TAG_STATS
            R.id.nav_more -> TAG_MORE
            else -> TAG_HOME
        }
    }

    private fun getOrCreateFragment(menuItemId: Int): Fragment {
        return when (menuItemId) {
            R.id.nav_apps -> appsFragment ?: AppsFragment().also { appsFragment = it }
            R.id.nav_stats -> statsFragment ?: StatsFragment().also { statsFragment = it }
            R.id.nav_more -> moreFragment ?: MoreFragment().also { moreFragment = it }
            else -> homeFragment ?: HomeFragment().also { homeFragment = it }
        }
    }

    private fun showTab(menuItemId: Int) {
        val prev = when (currentTabId) {
            R.id.nav_apps -> appsFragment
            R.id.nav_stats -> statsFragment
            R.id.nav_more -> moreFragment
            else -> homeFragment
        }
        val target = getOrCreateFragment(menuItemId)
        currentTabId = menuItemId

        val tx = supportFragmentManager.beginTransaction()
        if (prev != null && prev !== target) {
            if (!prev.isHidden) {
                tx.hide(prev)
            }
            tx.setMaxLifecycle(prev, Lifecycle.State.CREATED)
        }
        for (frag in listOfNotNull(homeFragment, appsFragment, statsFragment, moreFragment)) {
            if (frag !== target && frag !== prev) {
                if (!frag.isHidden) {
                    tx.hide(frag)
                }
                tx.setMaxLifecycle(frag, Lifecycle.State.CREATED)
            }
        }
        if (!target.isAdded) {
            tx.add(R.id.fragmentContainer, target, tagForTab(menuItemId))
        } else if (target.isHidden) {
            tx.show(target)
        }
        tx.setMaxLifecycle(target, Lifecycle.State.RESUMED)
        tx.commit()
    }

    private fun showPendingBypassSwitchDialog(targetMenuItemId: Int) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.apps_leave_pending_title)
            .setMessage(R.string.apps_leave_pending_message)
            .setPositiveButton(R.string.apps_leave_apply) { _, _ ->
                appsFragment?.applyPendingBypassChanges()
                selectTabProgrammatically(targetMenuItemId)
            }
            .setNeutralButton(R.string.apps_leave_discard) { _, _ ->
                appsFragment?.discardPendingBypassChanges()
                selectTabProgrammatically(targetMenuItemId)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun selectTabProgrammatically(menuItemId: Int) {
        suppressNavSelection = true
        binding.bottomNav.selectedItemId = menuItemId
        suppressNavSelection = false
        showTab(menuItemId)
    }

    override fun requestConnect() {
        val networks = store.loadNetworks()
        if (networks.isEmpty() && !store.hasProfile()) {
            openQrScanner(addNetwork = false)
            return
        }
        if (networks.isNotEmpty() && networks.none { it.enabled }) {
            Snackbar.make(binding.root, R.string.networks_none_enabled_prompt, Snackbar.LENGTH_SHORT)
                .setAction(R.string.networks_dialog_title) { openNetworksSheet() }
                .show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        requestVpnPermissionAndStart()
    }

    override fun requestDisconnect() {
        DabulaVpnService.stop(this)
    }

    override fun openQrScanner(addNetwork: Boolean) {
        pendingAddNetworkScan = addNetwork
        val intent = Intent(this, QrScanActivity::class.java).apply {
            if (addNetwork) {
                putExtra(QrScanActivity.EXTRA_ADD_NETWORK, true)
            }
        }
        qrScannerLauncher.launch(intent)
    }

    override fun openNetworksSheet() {
        if (supportFragmentManager.isStateSaved) return
        if (supportFragmentManager.findFragmentByTag(TAG_NETWORKS_SHEET) != null) return
        NetworksBottomSheet.newInstance().show(supportFragmentManager, TAG_NETWORKS_SHEET)
    }

    override fun navigateToTab(menuItemId: Int) {
        if (menuItemId == currentTabId) return
        binding.bottomNav.selectedItemId = menuItemId
    }

    override fun onNetworksMutated(requiresVpnRestart: Boolean) {
        val state = VpnStateBus.state.value
        if ((state.running || state.connecting) && requiresVpnRestart) {
            val hasEnabled = store.loadNetworks().any { it.enabled }
            if (hasEnabled) {
                DabulaVpnService.reapplySplit(this)
                Snackbar.make(
                    binding.root,
                    R.string.networks_updated_restarting,
                    Snackbar.LENGTH_SHORT
                ).show()
            } else {
                DabulaVpnService.stop(this)
                Snackbar.make(
                    binding.root,
                    R.string.networks_updated_stopped,
                    Snackbar.LENGTH_SHORT
                ).show()
            }
        }
        refreshFragmentsAfterMutation()
    }

    override fun refreshUpdateBadge() {
        val currentVersion = UpdateChecker.resolveInstalledVersion(this)
        val hasUpdate = UpdateChecker.getCachedAvailableVersion(this, currentVersion) != null
        if (hasUpdate) {
            val badge = binding.bottomNav.getOrCreateBadge(R.id.nav_more)
            badge.isVisible = true
            badge.clearNumber()
        } else {
            binding.bottomNav.removeBadge(R.id.nav_more)
        }
        moreFragment?.takeIf { it.isAdded }?.refreshUpdateStatus()
    }

    private fun triggerBackgroundUpdateCheck() {
        val appCtx = applicationContext
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val currentVersion = UpdateChecker.resolveInstalledVersion(appCtx)
                UpdateChecker.purgeStaleUpdateApks(appCtx, currentVersion)
                UpdateChecker.checkForUpdateIfDue(appCtx, currentVersion)
            }
            if (result != null && !isFinishing && !isDestroyed) {
                refreshUpdateBadge()
            }
        }
    }

    private fun refreshFragmentsAfterMutation() {
        homeFragment?.takeIf { it.isAdded }?.refreshNetworks()
        appsFragment?.takeIf { it.isAdded && !it.isHidden }?.refreshFromHost()
        moreFragment?.takeIf { it.isAdded && !it.isHidden }?.onHiddenChanged(false)
    }

    private fun requestVpnPermissionAndStart() {
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            DabulaVpnService.start(this)
        }
    }

    companion object {
        private const val TAG_HOME = "tab_home"
        private const val TAG_APPS = "tab_apps"
        private const val TAG_STATS = "tab_stats"
        private const val TAG_MORE = "tab_more"
        private const val TAG_NETWORKS_SHEET = "networks_bottom_sheet"
        private const val STATE_CURRENT_TAB_ID = "state_current_tab_id"
    }
}
