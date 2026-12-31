package com.netflow.predict.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.netflow.predict.MainActivity
import com.netflow.predict.R
import com.netflow.predict.ui.state.MonitorStatus
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Quick Settings tile that toggles monitoring; opens the app when VPN consent is needed first. */
@AndroidEntryPoint
class MonitorTileService : TileService() {

    @Inject lateinit var controller: MonitoringController

    private var scope: CoroutineScope? = null

    override fun onStartListening() {
        super.onStartListening()
        scope?.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { listening ->
            listening.launch { controller.state.collect { render(it.status) } }
        }
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        when (controller.state.value.status) {
            MonitorStatus.ON, MonitorStatus.STARTING -> controller.stop()
            MonitorStatus.OFF, MonitorStatus.ERROR ->
                if (VpnService.prepare(this) == null) controller.start() else openApp()
        }
    }

    private fun render(status: MonitorStatus) {
        val tile = qsTile ?: return
        tile.state = when (status) {
            MonitorStatus.ON, MonitorStatus.STARTING -> Tile.STATE_ACTIVE
            MonitorStatus.OFF, MonitorStatus.ERROR -> Tile.STATE_INACTIVE
        }
        tile.label = getString(R.string.tile_monitoring_label)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = getString(
                if (status == MonitorStatus.ON) R.string.tile_monitoring_on else R.string.tile_monitoring_off
            )
        }
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    override fun onDestroy() {
        scope?.cancel()
        scope = null
        super.onDestroy()
    }
}
