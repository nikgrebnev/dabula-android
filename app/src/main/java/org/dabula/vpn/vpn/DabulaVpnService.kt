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
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.TileService
import android.system.OsConstants
import androidx.core.app.NotificationCompat
import go.Seq
import org.dabula.vpn.R
import org.dabula.vpn.core.mobile.Mobile
import org.dabula.vpn.core.mobile.Node
import org.dabula.vpn.core.mobile.PlatformCallback
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.model.NodeStatusSnapshot
import org.dabula.vpn.model.ProfileSummary
import org.dabula.vpn.ui.MainActivity
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class DabulaVpnService : VpnService() {

    private val worker = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "dabula-vpn-worker")
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var store: ProfileStore
    private lateinit var connectivityManager: ConnectivityManager
    private lateinit var notificationManager: NotificationManager

    @Volatile
    private var destroyed = false

    @Volatile
    private var activeNode: Node? = null

    @Volatile
    private var currentVpnIp: String = ""

    @Volatile
    private var knownExits: Set<String>? = null

    @Volatile
    private var statusTask: ScheduledFuture<*>? = null

    @Volatile
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val initialNetworkSeen = AtomicBoolean(false)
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
        connectivityManager = getSystemService(ConnectivityManager::class.java)
        notificationManager = getSystemService(NotificationManager::class.java)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                executeSafely { stopTunnel(stopService = true) }
            }

            ACTION_RELOAD_APP_EXITS -> {
                executeSafely { applyAppExitRulesLocked() }
            }

            ACTION_SELECT_EXIT -> {
                val exitIp = intent.getStringExtra(EXTRA_EXIT_IP) ?: ""
                executeSafely {
                    runCatching {
                        activeNode?.selectExit(exitIp)
                        refreshStatusLocked()
                    }.onFailure { err ->
                        VpnStateBus.appendLog("error", "Select exit failed: ${err.message}")
                    }
                }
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
        val nodeToStop = activeNode
        activeNode = null
        worker.shutdownNow()
        if (nodeToStop != null) {
            Thread({
                runCatching { nodeToStop.stop() }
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
            return
        }

        store.storageError?.let { storageErr ->
            failStart(storageErr)
            return
        }

        val qr = store.getQr()
        if (qr.isNullOrBlank()) {
            failStart(getString(R.string.no_profile))
            return
        }

        VpnStateBus.updateState {
            it.copy(
                running = false,
                connecting = true,
                statusText = getString(R.string.status_connecting),
                lastError = null
            )
        }
        requestTileRefresh()

        val summary: ProfileSummary
        try {
            val summaryJson = Mobile.inspectQR(qr)
            summary = ProfileSummary.fromJson(summaryJson)
            store.saveProfile(qr, summaryJson)
        } catch (err: Exception) {
            failStart(err.message ?: "Invalid profile")
            return
        }

        knownExits = summary.exits.map { it.ip }.toSet()
        currentVpnIp = summary.vpnIp.trim()

        val pfd = try {
            buildTunInterface(summary)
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

        var startedNode: Node? = null
        try {
            val tunFd = pfd.detachFd()
            val node = Mobile.startNode(qr, tunFd.toLong(), filesDir.absolutePath, callback)
            startedNode = node
            if (destroyed) {
                runCatching { node.stop() }
                startedNode = null
                activeNode = null
                return
            }
            activeNode = node

            applyAppExitRulesLocked()
            registerNetworkCallback()
            startStatusPolling()
            refreshStatusLocked()
        } catch (err: Throwable) {
            if (startedNode != null) {
                runCatching { startedNode.stop() }
            }
            activeNode = null
            unregisterNetworkCallback()
            cancelStatusPolling()
            if (!destroyed) {
                failStart(err.message ?: "Failed to start VPN core")
            }
        }
    }

    private fun buildTunInterface(summary: ProfileSummary): android.os.ParcelFileDescriptor {
        if (summary.vpnIp.isBlank()) {
            throw IllegalStateException(getString(R.string.missing_vpn_ip))
        }
        val addressPlan = SplitTunnelConfig.buildTunAddressPlan(summary.vpnIp)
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

        val plan = SplitTunnelConfig.plan(
            mode = store.getSplitMode(),
            selectedPackages = store.getSelectedPackages(),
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

        return builder.establish()
            ?: throw IllegalStateException(getString(R.string.vpn_permission_denied))
    }

    private fun applyAppExitRulesLocked() {
        if (destroyed) return
        val node = activeNode ?: return
        val state = VpnStateBus.state.value
        val liveExits = if (state.exits.isNotEmpty()) {
            state.exits.map { it.ip }.toSet()
        } else {
            knownExits
        }
        val selfIp = state.vpnIp.ifBlank { currentVpnIp }
        val rulesJson = store.buildAppExitRulesJson(packageManager, liveExits, selfIp) ?: return
        runCatching {
            node.setAppExitRules(rulesJson)
        }.onFailure { err ->
            VpnStateBus.appendLog("error", "setAppExitRules failed: ${err.message}")
        }
    }

    private fun refreshStatusLocked() {
        if (destroyed) return
        val node = activeNode ?: return
        val raw = runCatching { node.getStatusJSON() }.getOrNull() ?: return
        val snap = runCatching { NodeStatusSnapshot.fromJson(raw) }.getOrNull() ?: return
        knownExits = snap.exits.map { it.ip }.toSet()
        if (snap.vpnIp.isNotBlank()) {
            currentVpnIp = snap.vpnIp.trim()
        }
        val prev = VpnStateBus.state.value
        VpnStateBus.updateState {
            it.copy(
                running = snap.running,
                connecting = false,
                statusText = if (snap.running) {
                    getString(R.string.status_connected)
                } else {
                    getString(R.string.status_disconnected)
                },
                vpnIp = snap.vpnIp.ifBlank { it.vpnIp },
                activeExit = snap.activeExit,
                panelUrl = snap.panelUrl,
                mapUrl = snap.mapUrl,
                exits = snap.exits,
                lastError = null
            )
        }
        val exitLabel = formatExitLabel(snap)
        notificationManager.notify(
            NOTIFICATION_ID,
            buildNotification(connecting = !snap.running, vpnIp = snap.vpnIp, activeExit = exitLabel)
        )
        if (prev.activeExit != snap.activeExit || prev.running != snap.running) {
            requestTileRefresh()
        }
    }

    private fun formatExitLabel(snap: NodeStatusSnapshot): String {
        if (snap.activeExit.isBlank()) return ""
        val match = snap.exits.firstOrNull { it.ip == snap.activeExit }
        return match?.displayLabel() ?: snap.activeExit
    }

    private fun stopTunnel(stopService: Boolean) {
        unregisterNetworkCallback()
        cancelStatusPolling()
        val node = activeNode
        activeNode = null
        if (node != null) {
            runCatching { node.stop() }
                .onFailure { err ->
                    VpnStateBus.appendLog("warn", "Node stop error: ${err.message}")
                }
        }
        VpnStateBus.updateState {
            it.copy(
                running = false,
                connecting = false,
                statusText = getString(R.string.status_disconnected),
                activeExit = "",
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
        activeNode = null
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
                { runCatching { refreshStatusLocked() } },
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

    private fun registerNetworkCallback() {
        unregisterNetworkCallback()
        initialNetworkSeen.set(false)
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (initialNetworkSeen.compareAndSet(false, true)) return
                scheduleDebouncedRebind()
            }

            override fun onLost(network: Network) {
                scheduleDebouncedRebind()
            }
        }
        networkCallback = cb
        runCatching {
            connectivityManager.registerNetworkCallback(request, cb)
        }.onFailure { err ->
            VpnStateBus.appendLog("warn", "NetworkCallback registration failed: ${err.message}")
        }
    }

    private fun unregisterNetworkCallback() {
        mainHandler.removeCallbacks(rebindRunnable)
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching { connectivityManager.unregisterNetworkCallback(cb) }
    }

    private fun scheduleDebouncedRebind() {
        mainHandler.removeCallbacks(rebindRunnable)
        mainHandler.postDelayed(rebindRunnable, REBIND_DEBOUNCE_MS)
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
        const val ACTION_REAPPLY_SPLIT = "org.dabula.vpn.action.REAPPLY_SPLIT"
        const val ACTION_SELECT_EXIT = "org.dabula.vpn.action.SELECT_EXIT"
        const val EXTRA_EXIT_IP = "extra_exit_ip"

        private const val CHANNEL_ID = "dabula_vpn_status"
        private const val NOTIFICATION_ID = 4288
        private const val DEFAULT_MTU = 1280
        private const val STATUS_POLL_INTERVAL_SECONDS = 3L
        private const val REBIND_DEBOUNCE_MS = 600L

        fun start(context: Context) {
            sendAction(context, ACTION_START)
        }

        fun stop(context: Context) {
            sendAction(context, ACTION_STOP)
        }

        fun reloadAppExits(context: Context) {
            sendAction(context, ACTION_RELOAD_APP_EXITS)
        }

        fun selectExit(context: Context, exitIp: String) {
            sendAction(context, ACTION_SELECT_EXIT, exitIp)
        }

        fun reapplySplit(context: Context) {
            sendAction(context, ACTION_REAPPLY_SPLIT)
        }

        fun sendAction(context: Context, action: String, exitIp: String? = null) {
            val intent = Intent(context, DabulaVpnService::class.java).apply {
                this.action = action
                if (exitIp != null) putExtra(EXTRA_EXIT_IP, exitIp)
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
