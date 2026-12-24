package org.dabula.vpn.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.InetAddresses
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.system.OsConstants
import androidx.core.app.NotificationCompat
import go.Seq
import org.dabula.vpn.R
import org.dabula.vpn.core.mobile.Mobile
import org.dabula.vpn.core.mobile.MultiNode
import org.dabula.vpn.core.mobile.PlatformCallback
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.data.StatsDatabase
import org.dabula.vpn.model.LiveStatsSnapshot
import org.dabula.vpn.model.MultiNodeConfigBuilder
import org.dabula.vpn.model.MultiNodeStatus
import org.dabula.vpn.model.NetworkRuntimeStatus
import org.dabula.vpn.model.NodeStatusSnapshot
import org.dabula.vpn.model.StatsDelta
import org.dabula.vpn.ui.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class DabulaVpnService : VpnService() {

    private val worker = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "dabula-vpn-worker")
    }
    private val loadTestExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "dabula-load-test")
    }
    private val loadTestInFlight = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var store: ProfileStore
    private lateinit var statsDb: StatsDatabase
    private lateinit var connectivityManager: ConnectivityManager
    private lateinit var notificationManager: NotificationManager
    private var powerManager: PowerManager? = null

    @Volatile
    private var destroyed = false

    @Volatile
    private var activeNode: MultiNode? = null

    @Volatile
    private var activeNetworkIds: Set<String> = emptySet()

    @Volatile
    private var currentDefaultNetworkId: String = ""

    @Volatile
    private var lastStatsDrainElapsedMs: Long = 0L

    @Volatile
    private var lastStatusPollElapsedMs: Long = 0L

    @Volatile
    private var statusTask: ScheduledFuture<*>? = null

    @Volatile
    private var lastNotifKey: String? = null

    @Volatile
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val physicalNetworks = ConcurrentHashMap<Long, Pair<Network, NetworkCapabilities?>>()
    private val networkSelectionLock = Any()

    @Volatile
    private var hasSeenUnderlyingNetwork: Boolean = false

    @Volatile
    private var lastUnderlyingNetHandle: Long = -1L

    @Volatile
    private var lastLinkSig: String = ""

    private val lastSyncedExits = HashMap<String, List<Pair<String, String>>>()
    private val rebindRunnable = Runnable {
        executeSafely {
            runCatching { activeNode?.rebind() }
                .onFailure { err ->
                    VpnStateBus.appendLog("warn", "Network rebind failed: ${err.message}")
                }
        }
    }

    private fun executeSafely(block: () -> Unit) {
        if (destroyed || worker.isShutdown) return
        try {
            worker.execute {
                if (!destroyed) {
                    block()
                }
            }
        } catch (_: RejectedExecutionException) {
            // Service is shutting down.
        }
    }

    override fun onCreate() {
        super.onCreate()
        Seq.setContext(applicationContext)
        store = ProfileStore.getInstance(applicationContext)
        statsDb = StatsDatabase.getInstance(applicationContext)
        connectivityManager = getSystemService(ConnectivityManager::class.java)
        notificationManager = getSystemService(NotificationManager::class.java)
        powerManager = getSystemService(PowerManager::class.java)
        ensureNotificationChannel()
        executeSafely {
            runCatching {
                statsDb.pruneOlderThan(keepDays = STATS_RETENTION_DAYS)
            }.onFailure { err ->
                VpnStateBus.appendLog("warn", "Stats prune failed: ${err.message}")
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                executeSafely { stopTunnel(stopService = true) }
            }

            ACTION_RELOAD_APP_EXITS, ACTION_RELOAD_ROUTES -> {
                executeSafely { applyAppRoutesLocked() }
            }

            ACTION_REFRESH_STATUS -> {
                executeSafely {
                    refreshStatusLocked()
                    refreshLiveStatsLocked()
                }
            }

            ACTION_SET_DEFAULT_NETWORK -> {
                val netId = intent.getStringExtra(EXTRA_NETWORK_ID)?.trim().orEmpty()
                if (netId.isNotEmpty()) {
                    executeSafely { applyDefaultNetworkLocked(netId) }
                }
            }

            ACTION_SELECT_EXIT -> {
                val exitIp = intent.getStringExtra(EXTRA_EXIT_IP).orEmpty()
                val requestedNetId = intent.getStringExtra(EXTRA_NETWORK_ID)?.trim()
                executeSafely {
                    selectExitLocked(requestedNetId, exitIp)
                }
            }

            ACTION_SET_EXIT_POOL -> {
                val exitsJson = intent.getStringExtra(EXTRA_EXIT_POOL_JSON).orEmpty()
                val requestedNetId = intent.getStringExtra(EXTRA_NETWORK_ID)?.trim()
                executeSafely {
                    setExitPoolLocked(exitsJson, requestedNetId)
                }
            }

            ACTION_RUN_LOAD_TEST -> {
                val configJson = intent.getStringExtra(EXTRA_LOAD_TEST_CONFIG).orEmpty()
                val requestedNetId = intent.getStringExtra(EXTRA_NETWORK_ID)?.trim()
                runLoadTestInBackground(configJson, requestedNetId)
            }

            ACTION_REAPPLY_SPLIT -> {
                startForegroundCompat(buildNotification(connecting = true, vpnIp = "", activeExit = ""))
                executeSafely {
                    stopTunnel(stopService = false)
                    startTunnel()
                }
            }

            ACTION_START, VpnService.SERVICE_INTERFACE, null -> {
                startForegroundCompat(buildNotification(connecting = true, vpnIp = "", activeExit = ""))
                executeSafely { startTunnel() }
            }
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        executeSafely { stopTunnel(stopService = true) }
        super.onRevoke()
    }

    override fun onDestroy() {
        destroyed = true
        unregisterNetworkCallback()
        cancelStatusPolling()
        lastNotifKey = null
        val nodeToStop = activeNode
        activeNode = null
        activeNetworkIds = emptySet()
        currentDefaultNetworkId = ""
        lastSyncedExits.clear()
        worker.shutdownNow()
        loadTestExecutor.shutdownNow()
        loadTestInFlight.set(false)
        VpnStateBus.setLoadTestRunning(false)
        VpnStateBus.clearPinnedExits()
        VpnStateBus.clearAppliedSplitConfig()
        VpnStateBus.updateMultiNodeStatus(null)
        VpnStateBus.updateLiveStats(null)
        if (nodeToStop != null) {
            val stopLatch = beginNodeStopLatch()
            Thread({
                try {
                    runCatching { nodeToStop.stop() }
                        .onFailure { err ->
                            VpnStateBus.appendLog("warn", "Node stop error: ${err.message}")
                        }
                    runCatching { drainAndPersistStats(nodeToStop) }
                } finally {
                    finishNodeStopLatch(stopLatch)
                }
            }, "dabula-vpn-stop").apply {
                isDaemon = true
                start()
            }
        }
        super.onDestroy()
    }

    private fun startTunnel() {
        if (destroyed) return
        if (activeNode != null) {
            refreshStatusLocked()
            if (isUiActive()) {
                refreshLiveStatsLocked()
            }
            return
        }

        store.storageError?.let { storageErr ->
            failStart(storageErr)
            return
        }

        val allNetworks = store.loadNetworks()
        val enabledNetworks = allNetworks
            .filter { it.enabled && it.id.isNotBlank() && it.qr.isNotBlank() }
            .take(MultiNodeConfigBuilder.MAX_ACTIVE_NETWORKS)
        if (enabledNetworks.isEmpty()) {
            val msg = if (allNetworks.isEmpty()) {
                getString(R.string.no_profile)
            } else {
                getString(R.string.networks_updated_stopped)
            }
            failStart(msg)
            return
        }

        val enabledIds = enabledNetworks.map { it.id.trim() }.toSet()
        val storedDefaultId = store.getDefaultNetworkId()?.trim().orEmpty()
        val defaultNetId = if (storedDefaultId in enabledIds) {
            storedDefaultId
        } else {
            enabledNetworks.first().id.trim()
        }

        val initialPins = enabledNetworks
            .mapNotNull { net ->
                val netId = net.id.trim()
                val pin = net.preferredExitIp.trim()
                if (netId.isNotEmpty() && pin.isNotEmpty()) netId to pin else null
            }
            .toMap()
        VpnStateBus.setPinnedExits(initialPins)
        lastSyncedExits.clear()
        VpnStateBus.updateState {
            it.copy(
                running = false,
                connecting = true,
                statusText = getString(R.string.status_connecting),
                lastError = null
            )
        }
        requestTileRefresh()

        val configJson = try {
            val appRoutes = store.buildResolvedAppRoutes(packageManager, enabledIds, defaultNetId)
            MultiNodeConfigBuilder.buildStartConfigJson(
                tunIp = MultiNodeConfigBuilder.DEFAULT_TUN_IP,
                defaultNetworkId = defaultNetId,
                networks = enabledNetworks,
                appRoutes = appRoutes
            )
        } catch (err: Exception) {
            failStart(err.message ?: "Invalid multi-network configuration")
            return
        }

        if (!awaitInFlightNodeStop()) {
            failStart("Previous VPN tunnel is still stopping; please retry")
            return
        }
        if (destroyed) return

        val pfd = try {
            buildTunInterface(MultiNodeConfigBuilder.DEFAULT_TUN_IP)
        } catch (err: Exception) {
            failStart(err.message ?: "TUN setup failed")
            return
        }

        val callback = object : PlatformCallback {
            override fun protectSocket(fd: Long): Boolean {
                return this@DabulaVpnService.protect(fd.toInt())
            }

            override fun resolveConnectionUID(
                proto: Long,
                srcIP: String,
                srcPort: Long,
                dstIP: String,
                dstPort: Long
            ): Long {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    return -1L
                }
                val ipProto = proto.toInt()
                if (ipProto != OsConstants.IPPROTO_TCP && ipProto != OsConstants.IPPROTO_UDP) {
                    return -1L
                }
                val srcPortInt = srcPort.toInt()
                val dstPortInt = dstPort.toInt()
                if (srcPortInt !in 0..65535 || dstPortInt !in 0..65535) {
                    return -1L
                }
                return try {
                    val srcAddr = InetAddresses.parseNumericAddress(srcIP)
                    val dstAddr = InetAddresses.parseNumericAddress(dstIP)
                    connectivityManager.getConnectionOwnerUid(
                        ipProto,
                        InetSocketAddress(srcAddr, srcPortInt),
                        InetSocketAddress(dstAddr, dstPortInt)
                    ).toLong()
                } catch (_: Exception) {
                    -1L
                }
            }

            override fun onLog(level: String, line: String) {
                VpnStateBus.appendLog(level, line)
            }

            override fun onStateChanged(state: String) {
                val isRunning = state == "running"
                VpnStateBus.updateState { current ->
                    current.copy(
                        running = isRunning,
                        connecting = false,
                        statusText = if (isRunning) {
                            getString(R.string.status_connected)
                        } else {
                            getString(R.string.status_disconnected)
                        }
                    )
                }
                requestTileRefresh()
            }
        }

        if (destroyed) {
            runCatching { pfd.close() }
            return
        }
        if (!awaitInFlightNodeStop()) {
            runCatching { pfd.close() }
            failStart("Previous VPN tunnel is still stopping; please retry")
            return
        }

        var startedNode: MultiNode? = null
        try {
            val tunFd = pfd.detachFd()
            val node = Mobile.startMultiNode(configJson, tunFd.toLong(), filesDir.absolutePath, callback)
            startedNode = node
            if (destroyed) {
                runCatching { node.stop() }
                startedNode = null
                activeNode = null
                return
            }
            activeNode = node
            activeNetworkIds = enabledIds
            currentDefaultNetworkId = defaultNetId
            val nowElapsed = SystemClock.elapsedRealtime()
            lastStatsDrainElapsedMs = nowElapsed
            lastStatusPollElapsedMs = nowElapsed

            registerNetworkCallback()
            startStatusPolling()
            refreshStatusLocked()
            if (isUiActive()) {
                refreshLiveStatsLocked()
            }
        } catch (err: Throwable) {
            if (startedNode != null) {
                runCatching { startedNode.stop() }
            }
            activeNode = null
            activeNetworkIds = emptySet()
            currentDefaultNetworkId = ""
            unregisterNetworkCallback()
            cancelStatusPolling()
            VpnStateBus.clearAppliedSplitConfig()
            VpnStateBus.updateMultiNodeStatus(null)
            VpnStateBus.updateLiveStats(null)
            if (!destroyed) {
                failStart(err.message ?: "Failed to start VPN core")
            }
        }
    }

    private fun buildTunInterface(tunIp: String): android.os.ParcelFileDescriptor {
        val cleanIp = tunIp.trim()
        if (cleanIp.isEmpty()) {
            throw IllegalStateException(getString(R.string.missing_vpn_ip))
        }
        val addressPlan = SplitTunnelConfig.buildTunAddressPlan(cleanIp)
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(DEFAULT_MTU)

        for ((addr, prefix) in addressPlan.addresses) {
            builder.addAddress(addr, prefix)
        }
        for ((route, prefix) in addressPlan.routes) {
            builder.addRoute(route, prefix)
        }
        for (dns in addressPlan.dnsServers) {
            builder.addDnsServer(dns)
        }

        val splitMode = store.getSplitMode()
        val selectedPackages = store.getSelectedPackages()
        val plan = SplitTunnelConfig.plan(
            mode = splitMode,
            selectedPackages = selectedPackages,
            ownPackage = packageName
        )

        if (plan.allowedPackages.isNotEmpty()) {
            var allowedCount = 0
            for (pkg in plan.allowedPackages) {
                try {
                    builder.addAllowedApplication(pkg)
                    allowedCount++
                } catch (_: PackageManager.NameNotFoundException) {
                    // Skip uninstalled packages.
                }
            }
            if (allowedCount == 0) {
                try {
                    builder.addDisallowedApplication(packageName)
                } catch (_: PackageManager.NameNotFoundException) {
                }
            }
        } else {
            for (pkg in plan.disallowedPackages) {
                try {
                    builder.addDisallowedApplication(pkg)
                } catch (_: PackageManager.NameNotFoundException) {
                    // Skip uninstalled packages.
                }
            }
        }

        seedActivePhysicalNetwork()
        val pfd = builder.establish()
            ?: throw IllegalStateException(getString(R.string.vpn_permission_denied))
        VpnStateBus.setAppliedSplitConfig(splitMode, selectedPackages)
        return pfd
    }

    private fun applyAppRoutesLocked() {
        if (destroyed) return
        val node = activeNode ?: return
        val appRoutes = store.buildResolvedAppRoutes(
            packageManager = packageManager,
            activeNetworkIds = activeNetworkIds,
            effectiveDefaultNetworkId = currentDefaultNetworkId
        )
        val routesJson = MultiNodeConfigBuilder.buildAppRoutesJson(appRoutes)
        runCatching {
            node.setAppRoutes(routesJson)
        }.onFailure { err ->
            VpnStateBus.appendLog("error", "setAppRoutes failed: ${err.message}")
        }
    }

    private fun applyDefaultNetworkLocked(networkId: String) {
        if (destroyed) return
        val node = activeNode ?: return
        val cleanId = networkId.trim()
        if (cleanId.isEmpty() || cleanId !in activeNetworkIds) return
        runCatching {
            node.setDefaultNetwork(cleanId)
            currentDefaultNetworkId = cleanId
            store.setDefaultNetworkId(cleanId)
            applyAppRoutesLocked()
            refreshStatusLocked()
        }.onFailure { err ->
            VpnStateBus.appendLog("error", "setDefaultNetwork failed: ${err.message}")
        }
    }

    private fun selectExitLocked(requestedNetworkId: String?, exitIp: String) {
        if (destroyed) return
        val node = activeNode ?: return
        val netId = requestedNetworkId?.trim()?.takeIf { it.isNotEmpty() }
            ?: VpnStateBus.selectedNetworkId.value?.trim()?.takeIf { it in activeNetworkIds }
            ?: currentDefaultNetworkId
        if (netId.isEmpty()) return
        val cleanExitIp = exitIp.trim()
        runCatching {
            store.setPreferredExit(netId, cleanExitIp)
            node.selectExit(netId, cleanExitIp)
            VpnStateBus.setPinnedExit(netId, cleanExitIp)
            refreshStatusLocked()
        }.onFailure { err ->
            VpnStateBus.appendLog("error", "Select exit failed: ${err.message}")
        }
    }

    private fun setExitPoolLocked(exitsJson: String, requestedNetworkId: String?) {
        if (destroyed) return
        val node = activeNode ?: return
        val netId = requestedNetworkId?.trim()?.takeIf { it.isNotEmpty() }
            ?: VpnStateBus.selectedNetworkId.value?.trim()?.takeIf { it in activeNetworkIds }
            ?: currentDefaultNetworkId
        if (netId.isEmpty()) return
        val payload = exitsJson.trim().ifEmpty { "[]" }
        runCatching {
            node.setExitPool(netId, payload)
            refreshStatusLocked()
        }.onFailure { err ->
            VpnStateBus.appendLog("error", "setExitPool failed: ${err.message}")
        }
    }

    private fun runLoadTestInBackground(configJson: String, requestedNetworkId: String?) {
        if (destroyed || loadTestExecutor.isShutdown) return
        val node = activeNode
        if (node == null) {
            val errJson = JSONObject().put("error", getString(R.string.load_test_connect_first)).toString()
            VpnStateBus.setLastLoadTestJson(errJson)
            VpnStateBus.setLoadTestRunning(false)
            if (!VpnStateBus.state.value.connecting) {
                stopSelf()
            }
            return
        }
        if (!loadTestInFlight.compareAndSet(false, true)) {
            return
        }
        val targetNetId = requestedNetworkId?.trim()?.takeIf { it.isNotEmpty() }
            ?: VpnStateBus.selectedNetworkId.value?.trim()?.takeIf { it in activeNetworkIds }
            ?: currentDefaultNetworkId
        val cleanConfig = configJson.trim().ifEmpty { "{}" }
        VpnStateBus.setLoadTestRunning(true)
        try {
            loadTestExecutor.execute {
                try {
                    if (destroyed) return@execute
                    val resultJson = try {
                        node.runExitLoadTest(targetNetId, cleanConfig)
                    } catch (err: Throwable) {
                        val msg = err.message?.trim().orEmpty().ifEmpty { err.javaClass.simpleName }
                        VpnStateBus.appendLog("error", "Exit load test failed: $msg")
                        JSONObject().put("error", msg).toString()
                    }
                    VpnStateBus.setLastLoadTestJson(resultJson)
                } finally {
                    loadTestInFlight.set(false)
                    VpnStateBus.setLoadTestRunning(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            loadTestInFlight.set(false)
            VpnStateBus.setLoadTestRunning(false)
        }
    }

    private fun isUiActive(): Boolean {
        return VpnStateBus.uiForeground.value && (powerManager?.isInteractive != false)
    }

    private fun pollStatusAndStatsLocked() {
        if (destroyed) return
        val node = activeNode ?: return
        val nowElapsed = SystemClock.elapsedRealtime()
        if (isUiActive()) {
            refreshStatusLocked()
            refreshLiveStatsLocked()
            if (nowElapsed - lastStatsDrainElapsedMs >= STATS_DRAIN_INTERVAL_MS) {
                drainAndPersistStats(node)
                lastStatsDrainElapsedMs = nowElapsed
            }
        } else {
            if (nowElapsed - lastStatusPollElapsedMs >= BACKGROUND_POLL_INTERVAL_MS) {
                refreshStatusLocked()
            }
            if (nowElapsed - lastStatsDrainElapsedMs >= STATS_DRAIN_INTERVAL_MS) {
                drainAndPersistStats(node)
                lastStatsDrainElapsedMs = nowElapsed
            }
        }
    }

    private fun drainAndPersistStats(node: MultiNode) {
        val raw = runCatching { node.drainStatsDeltasJSON() }
            .onFailure { err ->
                VpnStateBus.appendLog("warn", "Stats drain failed: ${err.message}")
            }
            .getOrNull() ?: return
        val deltas = runCatching { StatsDelta.parseListJson(raw) }
            .onFailure { err ->
                VpnStateBus.appendLog("warn", "Stats parse failed: ${err.message}")
            }
            .getOrNull() ?: return
        if (deltas.isNotEmpty()) {
            runCatching {
                statsDb.recordDeltas(deltas, System.currentTimeMillis() / 1000L)
            }.onFailure { err ->
                VpnStateBus.appendLog("warn", "Stats persist failed: ${err.message}")
            }
        }
    }

    private fun refreshStatusLocked() {
        if (destroyed) return
        val node = activeNode ?: return
        lastStatusPollElapsedMs = SystemClock.elapsedRealtime()
        val raw = runCatching { node.getStatusJSON() }.getOrNull() ?: return
        val multiStatus = runCatching { MultiNodeStatus.fromJson(raw) }.getOrNull() ?: return
        VpnStateBus.updateMultiNodeStatus(multiStatus)

        if (multiStatus.defaultNetworkId.isNotBlank()) {
            currentDefaultNetworkId = multiStatus.defaultNetworkId
        }
        for (net in multiStatus.networks) {
            if (net.exits.isNotEmpty()) {
                val pairs = net.exits.mapNotNull { entry ->
                    val ip = entry.ip.trim()
                    if (ip.isEmpty()) null else ip to entry.name.trim()
                }
                if (pairs.isNotEmpty() && lastSyncedExits[net.id] != pairs) {
                    lastSyncedExits[net.id] = pairs
                    store.updateCachedExits(net.id, net.exits)
                }
            }
        }
        val primaryNet = multiStatus.defaultOrPrimaryNetwork()
        val prev = VpnStateBus.state.value
        val activeExit = primaryNet?.activeExit.orEmpty()
        val activeExitName = if (activeExit.isNotBlank()) {
            val match = primaryNet?.exits?.firstOrNull { it.ip == activeExit }
            match?.name?.trim()?.takeIf { it.isNotEmpty() }
                ?: primaryNet?.activeExitName?.trim().orEmpty()
        } else {
            ""
        }
        val vpnIp = primaryNet?.vpnIp.orEmpty()
        val panelUrl = primaryNet?.panelUrl() ?: NodeStatusSnapshot.DEFAULT_PANEL_URL
        val mapUrl = primaryNet?.mapUrl() ?: NodeStatusSnapshot.DEFAULT_MAP_URL
        val exits = primaryNet?.exits ?: emptyList()

        VpnStateBus.updateState {
            it.copy(
                running = multiStatus.running,
                connecting = false,
                statusText = if (multiStatus.running) {
                    getString(R.string.status_connected)
                } else {
                    getString(R.string.status_disconnected)
                },
                vpnIp = vpnIp.ifBlank { it.vpnIp },
                activeExit = activeExit,
                activeExitName = activeExitName,
                panelUrl = panelUrl,
                mapUrl = mapUrl,
                exits = exits,
                lastError = null
            )
        }

        val connecting = !multiStatus.running
        val exitLabel = formatExitLabel(primaryNet)
        val notifKey = "$connecting\u0000$vpnIp\u0000$exitLabel"
        if (notifKey != lastNotifKey) {
            lastNotifKey = notifKey
            notificationManager.notify(
                NOTIFICATION_ID,
                buildNotification(connecting = connecting, vpnIp = vpnIp, activeExit = exitLabel)
            )
        }
        if (prev.activeExit != activeExit ||
            prev.activeExitName != activeExitName ||
            prev.running != multiStatus.running
        ) {
            requestTileRefresh()
        }
    }

    private fun refreshLiveStatsLocked() {
        if (destroyed) return
        val node = activeNode ?: return
        val windowSec = VpnStateBus.liveStatsWindowSec.value.toLong()
        val liveRaw = runCatching { node.getLiveStatsJSON(windowSec) }.getOrNull()
        val liveSnap = liveRaw?.let { runCatching { LiveStatsSnapshot.fromJson(it) }.getOrNull() }
        if (liveSnap != null) {
            VpnStateBus.updateLiveStats(liveSnap)
        }
    }

    private fun formatExitLabel(net: NetworkRuntimeStatus?): String {
        if (net == null || net.activeExit.isBlank()) return ""
        val match = net.exits.firstOrNull { it.ip == net.activeExit }
        return match?.displayLabel()
            ?: net.activeExitName.ifBlank { net.activeExit }
    }

    private fun stopTunnel(stopService: Boolean) {
        unregisterNetworkCallback()
        cancelStatusPolling()
        lastNotifKey = null
        val node = activeNode
        activeNode = null
        activeNetworkIds = emptySet()
        currentDefaultNetworkId = ""
        if (node != null) {
            val stopLatch = beginNodeStopLatch()
            try {
                runCatching { node.stop() }
                    .onFailure { err ->
                        VpnStateBus.appendLog("warn", "Node stop error: ${err.message}")
                    }
                runCatching { drainAndPersistStats(node) }
            } finally {
                finishNodeStopLatch(stopLatch)
            }
        }
        VpnStateBus.clearPinnedExits()
        lastSyncedExits.clear()
        VpnStateBus.clearAppliedSplitConfig()
        VpnStateBus.updateMultiNodeStatus(null)
        VpnStateBus.updateLiveStats(null)
        VpnStateBus.updateState {
            it.copy(
                running = false,
                connecting = false,
                statusText = getString(R.string.status_disconnected),
                activeExit = "",
                activeExitName = "",
                exits = store.getProfileSummary()?.exits ?: emptyList()
            )
        }
        requestTileRefresh()
        if (stopService) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun failStart(message: String) {
        unregisterNetworkCallback()
        cancelStatusPolling()
        lastNotifKey = null
        activeNode = null
        activeNetworkIds = emptySet()
        currentDefaultNetworkId = ""
        VpnStateBus.clearPinnedExits()
        lastSyncedExits.clear()
        VpnStateBus.clearAppliedSplitConfig()
        VpnStateBus.updateMultiNodeStatus(null)
        VpnStateBus.updateLiveStats(null)
        VpnStateBus.appendLog("error", message)
        VpnStateBus.updateState {
            it.copy(
                running = false,
                connecting = false,
                statusText = getString(R.string.status_error),
                lastError = message
            )
        }
        requestTileRefresh()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startStatusPolling() {
        cancelStatusPolling()
        if (destroyed || worker.isShutdown) return
        try {
            statusTask = worker.scheduleWithFixedDelay(
                { runCatching { pollStatusAndStatsLocked() } },
                STATUS_POLL_INTERVAL_SECONDS,
                STATUS_POLL_INTERVAL_SECONDS,
                TimeUnit.SECONDS
            )
        } catch (_: RejectedExecutionException) {
            // Service is shutting down.
        }
    }

    private fun cancelStatusPolling() {
        statusTask?.cancel(false)
        statusTask = null
    }

    private fun isVpnCapabilities(caps: NetworkCapabilities?): Boolean {
        if (caps == null) return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
    }

    private fun toCandidate(handle: Long, caps: NetworkCapabilities?): PhysicalNetworkCandidate {
        val isVpn = isVpnCapabilities(caps)
        val hasInternet = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ?: true
        val validated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val transportRank = when {
            caps == null -> UnderlyingNetworkSelector.TRANSPORT_RANK_OTHER
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                UnderlyingNetworkSelector.TRANSPORT_RANK_ETHERNET
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                UnderlyingNetworkSelector.TRANSPORT_RANK_WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                UnderlyingNetworkSelector.TRANSPORT_RANK_CELLULAR
            else -> UnderlyingNetworkSelector.TRANSPORT_RANK_OTHER
        }
        return PhysicalNetworkCandidate(
            handle = handle,
            isVpn = isVpn,
            hasInternet = hasInternet,
            validated = validated,
            transportRank = transportRank
        )
    }

    private fun seedActivePhysicalNetwork() {
        val activeNet = runCatching { connectivityManager.activeNetwork }.getOrNull() ?: return
        val caps = runCatching { connectivityManager.getNetworkCapabilities(activeNet) }.getOrNull() ?: return
        if (isVpnCapabilities(caps)) return
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return
        synchronized(networkSelectionLock) {
            physicalNetworks[activeNet.networkHandle] = activeNet to caps
        }
    }

    private fun syncBestUnderlyingNetwork(reason: String) {
        synchronized(networkSelectionLock) {
            if (destroyed) return
            val candidates = physicalNetworks.entries.map { (handle, pair) ->
                val (net, cachedCaps) = pair
                val caps = cachedCaps ?: runCatching {
                    connectivityManager.getNetworkCapabilities(net)
                }.getOrNull()
                toCandidate(handle, caps)
            }
            val bestHandle = UnderlyingNetworkSelector.selectBestHandle(candidates)
            val bestNet = bestHandle?.let { physicalNetworks[it]?.first }
            val targetHandle = bestHandle ?: -1L
            if (targetHandle != lastUnderlyingNetHandle) {
                runCatching {
                    setUnderlyingNetworks(if (bestNet != null) arrayOf(bestNet) else null)
                }
                if (lastUnderlyingNetHandle == -1L && !hasSeenUnderlyingNetwork) {
                    lastUnderlyingNetHandle = targetHandle
                    hasSeenUnderlyingNetwork = true
                    lastLinkSig = ""
                    VpnStateBus.appendLog("info", "Underlying network init ($reason): handle=$targetHandle")
                } else {
                    lastUnderlyingNetHandle = targetHandle
                    if (bestNet != null) {
                        hasSeenUnderlyingNetwork = true
                    }
                    lastLinkSig = ""
                    VpnStateBus.appendLog(
                        "info",
                        "Underlying network switch ($reason): handle=${if (bestNet != null) targetHandle else "none"}"
                    )
                    scheduleDebouncedRebind(
                        delayMs = if (bestNet != null) REBIND_SWITCH_DEBOUNCE_MS else REBIND_DEBOUNCE_MS
                    )
                }
            }
        }
    }

    private fun registerNetworkCallback() {
        if (networkCallback != null) {
            unregisterNetworkCallback()
        }
        if (physicalNetworks.isEmpty()) {
            seedActivePhysicalNetwork()
        }
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (destroyed) return
                val caps = runCatching { connectivityManager.getNetworkCapabilities(network) }.getOrNull()
                if (isVpnCapabilities(caps)) return
                synchronized(networkSelectionLock) {
                    if (destroyed || networkCallback !== this) return
                    physicalNetworks[network.networkHandle] = network to caps
                    syncBestUnderlyingNetwork(reason = "available")
                }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (destroyed) return
                synchronized(networkSelectionLock) {
                    if (destroyed || networkCallback !== this) return
                    if (isVpnCapabilities(networkCapabilities)) {
                        physicalNetworks.remove(network.networkHandle)
                    } else {
                        physicalNetworks[network.networkHandle] = network to networkCapabilities
                    }
                    syncBestUnderlyingNetwork(reason = "caps")
                }
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                if (destroyed) return
                synchronized(networkSelectionLock) {
                    if (destroyed || networkCallback !== this) return
                    if (network.networkHandle != lastUnderlyingNetHandle) return
                    val sig = linkProperties.interfaceName.orEmpty() + "|" +
                        linkProperties.linkAddresses.joinToString { it.address?.hostAddress.orEmpty() }
                    if (lastLinkSig.isNotEmpty() && sig != lastLinkSig) {
                        lastLinkSig = sig
                        scheduleDebouncedRebind(delayMs = REBIND_LINK_CHANGE_DEBOUNCE_MS)
                    } else {
                        lastLinkSig = sig
                    }
                }
            }

            override fun onLost(network: Network) {
                if (destroyed) return
                synchronized(networkSelectionLock) {
                    if (destroyed || networkCallback !== this) return
                    physicalNetworks.remove(network.networkHandle)
                    syncBestUnderlyingNetwork(reason = "lost")
                }
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        synchronized(networkSelectionLock) {
            networkCallback = cb
        }
        runCatching {
            connectivityManager.registerNetworkCallback(request, cb)
        }.onFailure { err ->
            VpnStateBus.appendLog("warn", "NetworkCallback registration failed: ${err.message}")
        }
        syncBestUnderlyingNetwork(reason = "init")
    }

    private fun unregisterNetworkCallback() {
        mainHandler.removeCallbacks(rebindRunnable)
        val cb: ConnectivityManager.NetworkCallback?
        synchronized(networkSelectionLock) {
            physicalNetworks.clear()
            lastUnderlyingNetHandle = -1L
            hasSeenUnderlyingNetwork = false
            lastLinkSig = ""
            cb = networkCallback
            networkCallback = null
        }
        if (cb != null) {
            runCatching { connectivityManager.unregisterNetworkCallback(cb) }
        }
    }

    private fun scheduleDebouncedRebind(delayMs: Long = REBIND_DEBOUNCE_MS) {
        mainHandler.removeCallbacks(rebindRunnable)
        mainHandler.postDelayed(rebindRunnable, delayMs)
    }

    private fun requestTileRefresh() {
        runCatching {
            TileService.requestListeningState(
                applicationContext,
                ComponentName(applicationContext, DabulaTileService::class.java)
            )
        }
    }

    private fun ensureNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_desc)
            setShowBadge(false)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun startForegroundCompat(notification: Notification) {
        lastNotifKey = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(
        connecting: Boolean,
        vpnIp: String,
        activeExit: String
    ): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DabulaVpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (connecting) {
            getString(R.string.notification_title_connecting)
        } else {
            getString(R.string.notification_title_running)
        }
        val contentText = when {
            vpnIp.isNotBlank() && activeExit.isNotBlank() ->
                getString(R.string.notification_text_exit, vpnIp, activeExit)
            vpnIp.isNotBlank() ->
                getString(R.string.notification_text_ip, vpnIp)
            else -> getString(R.string.status_connecting)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn_tile)
            .setContentTitle(title)
            .setContentText(contentText)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, getString(R.string.disconnect), stopIntent)
            .build()
    }

    companion object {
        const val ACTION_START = "org.dabula.vpn.action.START"
        const val ACTION_STOP = "org.dabula.vpn.action.STOP"
        const val ACTION_RELOAD_APP_EXITS = "org.dabula.vpn.action.RELOAD_APP_EXITS"
        const val ACTION_RELOAD_ROUTES = "org.dabula.vpn.action.RELOAD_ROUTES"
        const val ACTION_REAPPLY_SPLIT = "org.dabula.vpn.action.REAPPLY_SPLIT"
        const val ACTION_SELECT_EXIT = "org.dabula.vpn.action.SELECT_EXIT"
        const val ACTION_SET_EXIT_POOL = "org.dabula.vpn.action.SET_EXIT_POOL"
        const val ACTION_SET_DEFAULT_NETWORK = "org.dabula.vpn.action.SET_DEFAULT_NETWORK"
        const val ACTION_REFRESH_STATUS = "org.dabula.vpn.action.REFRESH_STATUS"
        const val ACTION_RUN_LOAD_TEST = "org.dabula.vpn.action.RUN_LOAD_TEST"
        const val EXTRA_EXIT_IP = "extra_exit_ip"
        const val EXTRA_EXIT_POOL_JSON = "extra_exit_pool_json"
        const val EXTRA_NETWORK_ID = "extra_network_id"
        const val EXTRA_LOAD_TEST_CONFIG = "extra_load_test_config"

        private const val CHANNEL_ID = "dabula_vpn_status"
        private const val NOTIFICATION_ID = 4288
        private const val DEFAULT_MTU = 1280
        private const val STATUS_POLL_INTERVAL_SECONDS = 2L
        private const val BACKGROUND_POLL_INTERVAL_MS = 15_000L
        private const val STATS_DRAIN_INTERVAL_MS = 15_000L
        private const val STATS_RETENTION_DAYS = 90
        private const val REBIND_DEBOUNCE_MS = 600L
        private const val REBIND_SWITCH_DEBOUNCE_MS = 150L
        private const val REBIND_LINK_CHANGE_DEBOUNCE_MS = 300L
        private const val STOP_WAIT_TIMEOUT_MS = 5_000L

        private val nodeLifecycleLock = Any()

        @Volatile
        private var activeStopLatch: CountDownLatch? = null

        private fun beginNodeStopLatch(): CountDownLatch {
            val latch = CountDownLatch(1)
            synchronized(nodeLifecycleLock) {
                activeStopLatch = latch
            }
            return latch
        }

        private fun finishNodeStopLatch(latch: CountDownLatch) {
            latch.countDown()
            synchronized(nodeLifecycleLock) {
                if (activeStopLatch === latch) {
                    activeStopLatch = null
                }
            }
        }

        private fun awaitInFlightNodeStop(): Boolean {
            val latch = synchronized(nodeLifecycleLock) { activeStopLatch } ?: return true
            return try {
                latch.await(STOP_WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
        }

        fun start(context: Context) {
            sendAction(context, ACTION_START)
        }

        fun stop(context: Context) {
            sendAction(context, ACTION_STOP)
        }

        fun reloadAppExits(context: Context) {
            sendAction(context, ACTION_RELOAD_APP_EXITS)
        }

        fun reloadRoutes(context: Context) {
            sendAction(context, ACTION_RELOAD_ROUTES)
        }

        fun selectExit(context: Context, exitIp: String, networkId: String? = null) {
            sendAction(context, ACTION_SELECT_EXIT, exitIp = exitIp, networkId = networkId)
        }

        fun setExitPool(context: Context, networkId: String, exits: List<String>) {
            val arr = JSONArray()
            for (ip in exits) {
                val clean = ip.trim()
                if (clean.isNotEmpty()) arr.put(clean)
            }
            sendAction(
                context = context,
                action = ACTION_SET_EXIT_POOL,
                networkId = networkId,
                exitPoolJson = arr.toString()
            )
        }

        fun setDefaultNetwork(context: Context, networkId: String) {
            sendAction(context, ACTION_SET_DEFAULT_NETWORK, networkId = networkId)
        }

        fun reapplySplit(context: Context) {
            sendAction(context, ACTION_REAPPLY_SPLIT)
        }

        fun requestStatusRefresh(context: Context) {
            sendAction(context, ACTION_REFRESH_STATUS)
        }

        fun runLoadTest(context: Context, configJson: String, networkId: String? = null) {
            sendAction(
                context = context,
                action = ACTION_RUN_LOAD_TEST,
                networkId = networkId,
                loadTestConfigJson = configJson
            )
        }

        fun sendAction(
            context: Context,
            action: String,
            exitIp: String? = null,
            networkId: String? = null,
            exitPoolJson: String? = null,
            loadTestConfigJson: String? = null
        ) {
            val intent = Intent(context, DabulaVpnService::class.java).apply {
                this.action = action
                if (exitIp != null) putExtra(EXTRA_EXIT_IP, exitIp)
                if (networkId != null) putExtra(EXTRA_NETWORK_ID, networkId)
                if (exitPoolJson != null) putExtra(EXTRA_EXIT_POOL_JSON, exitPoolJson)
                if (loadTestConfigJson != null) putExtra(EXTRA_LOAD_TEST_CONFIG, loadTestConfigJson)
            }
            if (action == ACTION_START || action == ACTION_REAPPLY_SPLIT) {
                try {
                    context.startForegroundService(intent)
                } catch (err: IllegalStateException) {
                    VpnStateBus.appendLog("error", "Cannot start VPN foreground service: ${err.message}")
                }
            } else if (action == ACTION_STOP) {
                try {
                    context.startService(intent)
                } catch (_: IllegalStateException) {
                    runCatching {
                        context.stopService(Intent(context, DabulaVpnService::class.java))
                    }
                }
            } else {
                try {
                    context.startService(intent)
                } catch (err: IllegalStateException) {
                    VpnStateBus.appendLog("warn", "Cannot deliver $action: ${err.message}")
                }
            }
        }
    }
}
