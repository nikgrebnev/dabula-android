package org.dabula.vpn.vpn

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import org.dabula.vpn.R
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.ui.MainActivity

class DabulaTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        val state = VpnStateBus.state.value
        if (state.running || state.connecting) {
            DabulaVpnService.stop(this)
            return
        }

        val store = ProfileStore.getInstance(this)
        val prepareIntent = VpnService.prepare(this)
        if (!store.hasProfile() || prepareIntent != null) {
            val launchIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    this,
                    0,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                startActivityAndCollapse(pi)
            } else {
                startActivityAndCollapseLegacy(launchIntent)
            }
            return
        }

        DabulaVpnService.start(this)
        syncTile()
    }

    @Suppress("DEPRECATION")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun startActivityAndCollapseLegacy(launchIntent: Intent) {
        startActivityAndCollapse(launchIntent)
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val state = VpnStateBus.state.value
        tile.state = when {
            state.running || state.connecting -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        val activeExit = state.activeExitName
            .ifBlank { state.activeExit }
            .ifBlank { getString(R.string.active_exit_auto) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                state.connecting -> getString(R.string.status_connecting)
                state.running -> getString(R.string.tile_subtitle_on, activeExit)
                else -> getString(R.string.tile_subtitle_off)
            }
        }
        tile.updateTile()
    }
}
