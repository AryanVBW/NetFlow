package com.netflow.predict.service

import android.content.Context
import android.content.Intent
import android.util.Log
import com.netflow.predict.ui.state.MonitorStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/** Monitoring state as reported by [NetFlowVpnService]. */
data class MonitorState(
    val status: MonitorStatus = MonitorStatus.OFF,
    /** Epoch ms when the current session started (status ON), else 0. */
    val startedAt: Long = 0,
    /** Short diagnostic for status ERROR (never contains traffic data). */
    val error: String? = null,
)

/**
 * Single source of truth for whether monitoring runs, shared by the service, the UI and the
 * boot receiver (replaces mutable statics on the service).
 */
@Singleton
class MonitoringController @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val _state = MutableStateFlow(MonitorState())
    val state: StateFlow<MonitorState> = _state.asStateFlow()

    val isRunning: Boolean get() = _state.value.status == MonitorStatus.ON

    /** Starts the VPN service. The caller must already hold VPN consent (VpnService.prepare() == null). */
    fun start() {
        _state.update { if (it.status == MonitorStatus.ON) it else MonitorState(status = MonitorStatus.STARTING) }
        try {
            context.startForegroundService(
                Intent(context, NetFlowVpnService::class.java).setAction(NetFlowVpnService.ACTION_START)
            )
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException / SecurityException: report instead of crashing.
            Log.w(TAG, "Could not start monitoring", e)
            reportError("Monitoring could not start")
        }
    }

    fun stop() {
        if (_state.value.status == MonitorStatus.OFF) return
        try {
            context.startService(
                Intent(context, NetFlowVpnService::class.java).setAction(NetFlowVpnService.ACTION_STOP)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Could not deliver stop request", e)
            reportStopped()
        }
    }

    // ── Reported by the service ──────────────────────────────────────────────

    internal fun reportStarting() = _state.update { MonitorState(status = MonitorStatus.STARTING) }

    internal fun reportRunning(startedAt: Long) =
        _state.update { MonitorState(status = MonitorStatus.ON, startedAt = startedAt) }

    internal fun reportStopped() = _state.update { MonitorState(status = MonitorStatus.OFF) }

    internal fun reportError(message: String) =
        _state.update { MonitorState(status = MonitorStatus.ERROR, error = message) }

    private companion object {
        const val TAG = "MonitoringController"
    }
}
