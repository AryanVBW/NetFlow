package com.netflow.predict.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.netflow.predict.MainActivity
import com.netflow.predict.engine.*
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Local VPN capture service.
 *
 * SKELETON used while the engine is developed: establishes the TUN interface with the
 * production routing table and runs [NetEngine] with an allow-all policy and a logcat sink.
 * The data layer replaces this with the full recorder / policy / notification wiring.
 */
class NetFlowVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.netflow.predict.START_VPN"
        const val ACTION_STOP = "com.netflow.predict.STOP_VPN"

        private const val TAG = "NetFlowVpnService"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "netflow_vpn"

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private var tun: TunDevice? = null
    private var engine: NetEngine? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVpn()
            return START_NOT_STICKY
        }
        startInForeground()
        if (engine == null) startVpn()
        return START_STICKY
    }

    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpn()
        super.onDestroy()
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Monitoring status", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("NetFlow is monitoring")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startVpn() {
        val config = EngineConfig(upstreamDns = systemDnsServers())
        val builder = Builder()
            .setSession("NetFlow")
            .setMtu(config.mtu)
            .addAddress(config.tunAddressV4, 32)
            .addAddress(config.tunAddressV6, 128)
            .addDnsServer(config.virtualDnsV4)
            .addDnsServer(config.virtualDnsV6)
            // IPv4 unicast space without multicast/broadcast (224.0.0.0/3 stays on the real network).
            .addRoute("0.0.0.0", 1)
            .addRoute("128.0.0.0", 2)
            .addRoute("192.0.0.0", 3)
            // IPv6 global unicast, ULA and NAT64 — always routed so IPv6 never bypasses monitoring.
            .addRoute("2000::", 3)
            .addRoute("fc00::", 7)
            .addRoute("64:ff9b::", 96)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        try {
            builder.addDisallowedApplication(packageName)
        } catch (e: Exception) {
            Log.w(TAG, "Could not exclude self", e)
        }

        val pfd = builder.establish() ?: run {
            Log.e(TAG, "establish() returned null (VPN permission missing?)")
            stopVpn()
            return
        }
        val device = ParcelFileDescriptorTun(pfd)
        tun = device

        val power = getSystemService(PowerManager::class.java)
        val engine = NetEngine(
            tun = device,
            config = config,
            protector = object : SocketProtector {
                override fun protect(socket: Socket) = this@NetFlowVpnService.protect(socket)
                override fun protect(socket: DatagramSocket) = this@NetFlowVpnService.protect(socket)
            },
            ownerResolver = AndroidConnectionOwnerResolver(this),
            policy = object : TrafficPolicy {
                override fun checkConnection(request: ConnectionCheck) = Verdict.ALLOW
                override fun checkDns(uid: Int, domain: String) = Verdict.ALLOW
                override val blockQuic = false
                override val blockPrivateDnsProbe = true
            },
            device = object : DeviceContext {
                override val isInteractive: Boolean get() = power.isInteractive
                override val networkType = NetworkType.OTHER
            },
            sink = LogcatSink,
        )
        this.engine = engine
        engine.start()
        isRunning = true
        Log.i(TAG, "VPN established")
    }

    private fun stopVpn() {
        isRunning = false
        engine?.stop()
        engine = null
        tun?.close()
        tun = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun systemDnsServers(): List<InetSocketAddress> {
        val cm = getSystemService(ConnectivityManager::class.java)
        val servers = cm.getLinkProperties(cm.activeNetwork)?.dnsServers.orEmpty()
            .map { InetSocketAddress(it, 53) }
        return servers.ifEmpty { listOf(InetSocketAddress("1.1.1.1", 53), InetSocketAddress("8.8.8.8", 53)) }
    }

    /** Development sink: logs what the engine reports. */
    private object LogcatSink : TrafficSink {
        override fun onConnections(updates: List<ConnectionSnapshot>) {
            updates.forEach { Log.d("NetFlowSink", "conn $it") }
        }
        override fun onDnsQuery(event: DnsQueryEvent) = Log.d("NetFlowSink", "dns $event").let { }
        override fun onHttpRequest(event: HttpRequestEvent) = Log.d("NetFlowSink", "http $event").let { }
        override fun onStats(stats: EngineStats) = Log.d("NetFlowSink", "stats $stats").let { }
    }
}
