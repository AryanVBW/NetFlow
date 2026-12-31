package com.netflow.predict.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import com.netflow.predict.MainActivity
import com.netflow.predict.R
import com.netflow.predict.data.capture.TextFormat
import com.netflow.predict.data.capture.TimeBuckets
import com.netflow.predict.data.capture.TrafficRecorder
import com.netflow.predict.data.device.AndroidDeviceContext
import com.netflow.predict.data.device.DnsUpstreams
import com.netflow.predict.data.local.dao.TrafficHourlyDao
import com.netflow.predict.data.model.CaptureSettings
import com.netflow.predict.data.policy.PolicyUpdater
import com.netflow.predict.data.policy.RulesTrafficPolicy
import com.netflow.predict.data.repository.SettingsRepository
import com.netflow.predict.di.ApplicationScope
import com.netflow.predict.engine.AndroidConnectionOwnerResolver
import com.netflow.predict.engine.EngineConfig
import com.netflow.predict.engine.NetEngine
import com.netflow.predict.engine.ParcelFileDescriptorTun
import com.netflow.predict.engine.SocketProtector
import com.netflow.predict.engine.TunDevice
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.net.DatagramSocket
import java.net.Socket
import java.time.ZoneId
import javax.inject.Inject

/**
 * Local VPN capture service. Establishes the TUN interface, runs [NetEngine] with the recorder,
 * the rule-based policy and the device context, keeps an ongoing notification with today's
 * totals, follows network and capture-setting changes, and never crashes: failures are logged
 * and reported as MonitorStatus.ERROR.
 */
@AndroidEntryPoint
class NetFlowVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.netflow.predict.START_VPN"
        const val ACTION_STOP = "com.netflow.predict.STOP_VPN"

        private const val TAG = "NetFlowVpnService"
        private const val NOTIFICATION_ID = 1001
        private const val REQUEST_OPEN = 1
        private const val REQUEST_STOP = 2
        private const val NOTIFICATION_INTERVAL_MS = 5_000L
    }

    @Inject lateinit var controller: MonitoringController
    @Inject lateinit var recorder: TrafficRecorder
    @Inject lateinit var policy: RulesTrafficPolicy
    @Inject lateinit var policyUpdater: PolicyUpdater
    @Inject lateinit var device: AndroidDeviceContext
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var notifier: AlertNotifier
    @Inject lateinit var trafficHourlyDao: TrafficHourlyDao
    @Inject @ApplicationScope lateinit var appScope: CoroutineScope

    /** One running engine with its interface and recording session. */
    private class Running(
        val engine: NetEngine,
        val tun: TunDevice,
        val session: TrafficRecorder.Session,
        val config: EngineConfig,
        val capture: CaptureSettings,
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    /** Any failure in a monitoring task (e.g. a database error) stops monitoring with ERROR instead of crashing. */
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e ->
            Log.e(TAG, "Monitoring task failed", e)
            mainHandler.post { stopMonitoring(error = "Monitoring stopped after an internal error") }
        }
    )
    private var running: Running? = null
    private var startJob: Job? = null
    private var watchers: Job? = null
    private var lastNotification: Notification? = null

    // ── Lifecycle ────────────────────────────────────────────────────────────

    override fun onCreate() {
        super.onCreate()
        notifier.ensureChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopMonitoring(error = null)
            return START_NOT_STICKY
        }
        // Explicit starts, always-on VPN starts (action android.net.VpnService) and sticky restarts.
        // Every start request must be answered with startForeground, also while already running.
        val notification = lastNotification?.takeIf { running != null }
            ?: buildNotification(text = getString(R.string.notification_monitoring_starting))
        if (!startInForeground(notification)) return START_NOT_STICKY
        if (running == null && startJob?.isActive != true) {
            startJob = scope.launch { startMonitoring() }
        }
        return START_STICKY
    }

    override fun onRevoke() {
        // Another VPN app took over or the user revoked consent.
        stopMonitoring(error = null)
        super.onRevoke()
    }

    override fun onDestroy() {
        // Keep an ERROR reported by stopMonitoring; report OFF only if something was still running.
        val wasActive = running != null || startJob?.isActive == true
        tearDown()
        if (wasActive) controller.reportStopped()
        scope.cancel()
        super.onDestroy()
    }

    // ── Start / stop ─────────────────────────────────────────────────────────

    private suspend fun startMonitoring() {
        controller.reportStarting()
        try {
            device.start()
            withContext(Dispatchers.IO) { policyUpdater.applyNow() }
            val capture = settings.current().capture
            val started = launchEngineOffMain(capture) ?: run {
                Log.w(TAG, "VPN interface could not be established (consent missing or revoked)")
                stopMonitoring(error = "VPN permission is missing")
                return
            }
            running = started
            startWatchers()
            controller.reportRunning(System.currentTimeMillis())
            settings.markMonitoringStarted()
            Log.i(TAG, "Monitoring started")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Monitoring failed to start", e)
            stopMonitoring(error = "Monitoring could not start")
        }
    }

    /**
     * Runs [launchEngine] on an I/O thread. The launch itself is not cancellable (it holds a file
     * descriptor and threads), so an engine that started after cancellation is shut down again.
     */
    private suspend fun launchEngineOffMain(capture: CaptureSettings): Running? {
        val launched = withContext(Dispatchers.IO + NonCancellable) { launchEngine(capture) }
        if (launched != null && !currentCoroutineContext().isActive) {
            shutDown(launched)
            throw CancellationException("Monitoring was stopped while starting")
        }
        return launched
    }

    /** Builds and establishes the TUN interface and starts an engine on it; null without VPN consent. */
    private fun launchEngine(capture: CaptureSettings): Running? {
        val network = device.network.value
        val config = EngineConfig(
            upstreamDns = DnsUpstreams.servers(capture.dnsUpstream, network.dnsServers),
            ipv6Enabled = capture.ipv6Enabled,
        )
        val builder = Builder()
            .setSession(getString(R.string.vpn_session_name))
            .setMtu(config.mtu)
            .addAddress(config.tunAddressV4, 32)
            .addAddress(config.tunAddressV6, 128)
            .addDnsServer(config.virtualDnsV4)
            // IPv4 unicast space without multicast/broadcast (224.0.0.0/3 stays on the real network).
            .addRoute("0.0.0.0", 1)
            .addRoute("128.0.0.0", 2)
            .addRoute("192.0.0.0", 3)
            // IPv6 global unicast, ULA and NAT64 — always routed so IPv6 never bypasses monitoring;
            // with IPv6 disabled the engine rejects these flows and apps fall back to IPv4.
            .addRoute("2000::", 3)
            .addRoute("fc00::", 7)
            .addRoute("64:ff9b::", 96)
            .setConfigureIntent(openAppIntent())
        if (capture.ipv6Enabled) builder.addDnsServer(config.virtualDnsV6)
        // Inherit meteredness from the underlying network instead of always reporting "metered".
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        try {
            builder.addDisallowedApplication(packageName)
        } catch (e: Exception) {
            Log.w(TAG, "Could not exclude NetFlow from its own VPN", e)
        }
        val pfd = builder.establish() ?: return null
        setUnderlyingNetworks(network.network?.let { arrayOf(it) })
        val tun = ParcelFileDescriptorTun(pfd)
        val session = recorder.startSession(config)
        val engine = NetEngine(
            tun = tun,
            config = config,
            protector = object : SocketProtector {
                override fun protect(socket: Socket) = this@NetFlowVpnService.protect(socket)
                override fun protect(socket: DatagramSocket) = this@NetFlowVpnService.protect(socket)
            },
            ownerResolver = AndroidConnectionOwnerResolver(this),
            policy = policy,
            device = device,
            sink = session,
        )
        engine.setIpv6Reachable(network.hasIpv6)
        try {
            engine.start()
        } catch (e: Exception) {
            tun.close()
            endSession(session)
            throw e
        }
        return Running(engine = engine, tun = tun, session = session, config = config, capture = capture)
    }

    private fun stopMonitoring(error: String?) {
        tearDown()
        if (error == null) controller.reportStopped() else controller.reportError(error)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Stops the engine and every watcher; idempotent. */
    private fun tearDown() {
        startJob?.cancel()
        startJob = null
        watchers?.cancel()
        watchers = null
        running?.let(::shutDown)
        running = null
        lastNotification = null
        device.stop()
    }

    private fun shutDown(target: Running) {
        stopEngine(target)
        endSession(target.session)
    }

    private fun stopEngine(target: Running) {
        try {
            target.engine.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Engine stop failed", e)
        }
        target.tun.close()
    }

    /** Flushes the session in the application scope, so it completes even after the service is gone. */
    private fun endSession(session: TrafficRecorder.Session) {
        appScope.launch { recorder.endSession(session) }
    }

    // ── Following changes ────────────────────────────────────────────────────

    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    private fun startWatchers() {
        watchers?.cancel()
        watchers = scope.launch {
            launch(Dispatchers.IO) { policyUpdater.run() }

            // Capture settings: options the engine reads at start restart it; DNS upstream is live.
            launch {
                // The first value normally equals the running options; it also catches changes made while starting.
                settings.capture.collect { capture ->
                    val current = running ?: return@collect
                    if (needsRestart(current.capture, capture)) {
                        restartEngine(capture)
                    } else if (capture != current.capture) {
                        running = Running(current.engine, current.tun, current.session, current.config, capture)
                        current.engine.updateUpstreamDns(DnsUpstreams.servers(capture.dnsUpstream, device.network.value.dnsServers))
                    }
                }
            }

            // Underlying network: keep the VPN's capabilities and the NETWORK resolvers in sync.
            launch {
                device.network.collect { network ->
                    setUnderlyingNetworks(network.network?.let { arrayOf(it) })
                    val current = running ?: return@collect
                    current.engine.updateUpstreamDns(DnsUpstreams.servers(current.capture.dnsUpstream, network.dnsServers))
                    current.engine.setIpv6Reachable(network.hasIpv6)
                }
            }

            // Ongoing notification with today's totals: at most every 5 s and only when the text changes.
            launch {
                dayStarts()
                    .flatMapLatest { trafficHourlyDao.observeTotals(it) }
                    .combine(recorder.activeConnections) { totals, active ->
                        getString(
                            R.string.notification_monitoring_totals,
                            TextFormat.bytes(totals.bytesOut),
                            TextFormat.bytes(totals.bytesIn),
                        ) to resources.getQuantityString(R.plurals.notification_active_connections, active, active)
                    }
                    .sample(NOTIFICATION_INTERVAL_MS)
                    .distinctUntilChanged()
                    .collect { (totals, active) -> updateNotification(totals, active) }
            }
        }
    }

    private fun needsRestart(old: CaptureSettings, new: CaptureSettings): Boolean =
        old.ipv6Enabled != new.ipv6Enabled || old.blockQuic != new.blockQuic ||
            old.blockPrivateDnsProbe != new.blockPrivateDnsProbe

    /** Replaces the engine (and interface) so new capture options apply to every flow. */
    private suspend fun restartEngine(capture: CaptureSettings) {
        val old = running ?: return
        Log.i(TAG, "Restarting the engine for new capture settings")
        running = null
        withContext(Dispatchers.IO) { stopEngine(old) }
        endSession(old.session)
        val next = try {
            launchEngineOffMain(capture)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Engine restart failed", e)
            stopMonitoring(error = "Monitoring could not restart")
            return
        }
        if (next == null) {
            stopMonitoring(error = "VPN permission is missing")
        } else {
            running = next
        }
    }

    /** Emits the start of the local day now and again after every midnight. */
    private fun dayStarts(): Flow<Long> = flow {
        while (true) {
            val now = System.currentTimeMillis()
            val zone = ZoneId.systemDefault()
            emit(TimeBuckets.dayStart(nowMs = now, zone = zone))
            delay((TimeBuckets.nextDayStart(nowMs = now, zone = zone) - now).coerceAtLeast(1_000L))
        }
    }

    // ── Notification ─────────────────────────────────────────────────────────

    private fun startInForeground(notification: Notification): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        true
    } catch (e: Exception) {
        // E.g. ForegroundServiceStartNotAllowedException: report instead of crashing.
        Log.e(TAG, "Could not enter the foreground", e)
        controller.reportError("Monitoring could not start")
        stopSelf()
        false
    }

    private fun updateNotification(totals: String, active: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val notification = buildNotification(text = totals, subText = active)
        lastNotification = notification
        try {
            manager.notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            Log.d(TAG, "Notification update not permitted", e)
        }
    }

    private fun buildNotification(text: String, subText: String? = null): Notification {
        val stop = PendingIntent.getService(
            this,
            REQUEST_STOP,
            Intent(this, NetFlowVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, AlertNotifier.CHANNEL_MONITORING)
            .setSmallIcon(R.drawable.ic_stat_netflow)
            .setContentTitle(getString(R.string.notification_monitoring_title))
            .setContentText(text)
            .setSubText(subText)
            .setContentIntent(openAppIntent())
            .addAction(0, getString(R.string.notification_action_stop), stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        REQUEST_OPEN,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )
}
