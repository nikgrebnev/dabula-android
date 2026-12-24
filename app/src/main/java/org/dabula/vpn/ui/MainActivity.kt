package org.dabula.vpn.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch
import org.dabula.vpn.R
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.databinding.ActivityMainBinding
import org.dabula.vpn.model.VpnRuntimeState
import org.dabula.vpn.vpn.DabulaVpnService
import org.dabula.vpn.vpn.VpnStateBus

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var store: ProfileStore

    private lateinit var vpnFragment: VpnWebFragment
    private lateinit var mapFragment: MapWebFragment
    private lateinit var appsFragment: AppsFragment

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
            if (result.resultCode == RESULT_OK) {
                renderProfileAndState(VpnStateBus.state.value)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets()

        store = ProfileStore.getInstance(this)

        setupFragments(savedInstanceState)
        setupControls()
        observeVpnState()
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
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, initialBottomNavPadding + bars.bottom)
            windowInsets
        }
    }

    override fun onResume() {
        super.onResume()
        renderProfileAndState(VpnStateBus.state.value)
    }

    private fun setupFragments(savedInstanceState: Bundle?) {
        if (savedInstanceState == null) {
            vpnFragment = VpnWebFragment()
            mapFragment = MapWebFragment()
            appsFragment = AppsFragment()
            supportFragmentManager.beginTransaction()
                .add(R.id.fragmentContainer, vpnFragment, TAG_VPN)
                .add(R.id.fragmentContainer, mapFragment, TAG_MAP)
                .hide(mapFragment)
                .add(R.id.fragmentContainer, appsFragment, TAG_APPS)
                .hide(appsFragment)
                .commit()
        } else {
            val existingVpn = supportFragmentManager.findFragmentByTag(TAG_VPN) as? VpnWebFragment
            val existingMap = supportFragmentManager.findFragmentByTag(TAG_MAP) as? MapWebFragment
            val existingApps = supportFragmentManager.findFragmentByTag(TAG_APPS) as? AppsFragment

            vpnFragment = existingVpn ?: VpnWebFragment()
            mapFragment = existingMap ?: MapWebFragment()
            appsFragment = existingApps ?: AppsFragment()

            val selectedId = binding.bottomNav.selectedItemId
            val activeTarget: Fragment = when (selectedId) {
                R.id.nav_map -> mapFragment
                R.id.nav_apps -> appsFragment
                else -> vpnFragment
            }

            val tx = supportFragmentManager.beginTransaction()
            var changed = false
            if (existingVpn == null) {
                tx.add(R.id.fragmentContainer, vpnFragment, TAG_VPN)
                changed = true
            }
            if (existingMap == null) {
                tx.add(R.id.fragmentContainer, mapFragment, TAG_MAP)
                changed = true
            }
            if (existingApps == null) {
                tx.add(R.id.fragmentContainer, appsFragment, TAG_APPS)
                changed = true
            }
            if (changed) {
                tx.hide(vpnFragment)
                    .hide(mapFragment)
                    .hide(appsFragment)
                    .show(activeTarget)
                    .commit()
            }
        }

        binding.bottomNav.setOnItemSelectedListener { item ->
            val target: Fragment = when (item.itemId) {
                R.id.nav_map -> mapFragment
                R.id.nav_apps -> appsFragment
                else -> vpnFragment
            }
            switchFragment(target)
            true
        }
    }

    private fun switchFragment(target: Fragment) {
        supportFragmentManager.beginTransaction()
            .hide(vpnFragment)
            .hide(mapFragment)
            .hide(appsFragment)
            .show(target)
            .commit()
    }

    private fun setupControls() {
        binding.scanQrButton.setOnClickListener { openQrScanner() }
        binding.connectButton.setOnClickListener {
            val state = VpnStateBus.state.value
            if (state.running || state.connecting) {
                DabulaVpnService.stop(this)
            } else {
                startVpnFromUi()
            }
        }
    }

    private fun observeVpnState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                VpnStateBus.state.collect { state ->
                    renderProfileAndState(state)
                }
            }
        }
    }

    private fun renderProfileAndState(state: VpnRuntimeState) {
        val summary = store.getProfileSummary()
        binding.profileSubtitle.text = if (summary != null) {
            getString(R.string.profile_badge, summary.name.ifBlank { "Dabula" }, summary.vpnIp)
        } else {
            getString(R.string.no_profile)
        }

        val errorMsg = state.lastError?.takeIf { it.isNotBlank() } ?: store.storageError

        val dotColorRes = when {
            errorMsg != null -> R.color.dabula_status_error
            state.running -> R.color.dabula_status_connected
            state.connecting -> R.color.dabula_status_connecting
            else -> R.color.dabula_status_disconnected
        }
        (binding.statusDot.background as? GradientDrawable)?.setColor(
            ContextCompat.getColor(this, dotColorRes)
        )

        binding.statusText.text = when {
            errorMsg != null -> getString(R.string.status_error)
            state.running -> getString(R.string.status_connected)
            state.connecting -> getString(R.string.status_connecting)
            else -> getString(R.string.status_disconnected)
        }

        if (state.running) {
            val exitMatch = state.exits.firstOrNull { it.ip == state.activeExit }
            val exitLabel = exitMatch?.displayLabel()
                ?: state.activeExit.ifBlank { getString(R.string.active_exit_auto) }
            binding.activeExitBadge.visibility = View.VISIBLE
            binding.activeExitBadge.text = getString(R.string.active_exit_badge, exitLabel)
        } else {
            binding.activeExitBadge.visibility = View.GONE
        }

        if (errorMsg != null) {
            binding.errorBanner.visibility = View.VISIBLE
            binding.errorBanner.text = errorMsg
        } else {
            binding.errorBanner.visibility = View.GONE
        }

        binding.connectButton.text = if (state.running || state.connecting) {
            getString(R.string.disconnect)
        } else {
            getString(R.string.connect)
        }
        binding.connectButton.isEnabled = state.running || state.connecting || store.hasProfile()
    }

    fun openQrScanner() {
        qrScannerLauncher.launch(Intent(this, QrScanActivity::class.java))
    }

    fun startVpnFromUi() {
        if (!store.hasProfile()) {
            openQrScanner()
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

    private fun requestVpnPermissionAndStart() {
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            DabulaVpnService.start(this)
        }
    }

    companion object {
        private const val TAG_VPN = "tab_vpn"
        private const val TAG_MAP = "tab_map"
        private const val TAG_APPS = "tab_apps"
    }
}
