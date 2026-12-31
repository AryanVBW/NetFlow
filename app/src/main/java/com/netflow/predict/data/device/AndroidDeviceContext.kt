package com.netflow.predict.data.device

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.netflow.predict.data.model.PrivateDnsMode
import com.netflow.predict.engine.DeviceContext
import com.netflow.predict.engine.NetworkType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.InetAddress
import javax.inject.Inject
import javax.inject.Singleton

/** The device's real (underlying) default network as seen by NetFlow, which is excluded from its own VPN. */
data class UnderlyingNetwork(
    val network: Network? = null,
    val type: NetworkType = NetworkType.NONE,
    val dnsServers: List<InetAddress> = emptyList(),
    val privateDns: PrivateDnsMode = PrivateDnsMode.OFF,
    /** Hostname of the Private DNS provider in [PrivateDnsMode.STRICT] mode. */
    val privateDnsServer: String? = null,
)

/**
 * [DeviceContext] for the engine plus network state for the service and the policy.
 * Screen state comes from SCREEN_ON/OFF broadcasts and the default network from a
 * NetworkCallback; both are read lock-free from volatile fields.
 */
@Singleton
class AndroidDeviceContext @Inject constructor(
    @ApplicationContext private val context: Context,
) : DeviceContext {

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)

    @Volatile
    private var interactive: Boolean = power?.isInteractive ?: true

    @Volatile
    private var currentType: NetworkType = NetworkType.NONE

    private val _network = MutableStateFlow(UnderlyingNetwork())

    /** Current default network; updated on every capability or link change. */
    val network: StateFlow<UnderlyingNetwork> = _network.asStateFlow()

    private val _screenOn = MutableStateFlow(interactive)
    val screenOn: StateFlow<Boolean> = _screenOn.asStateFlow()

    private val lock = Any()
    private var started = false

    override val isInteractive: Boolean get() = interactive
    override val networkType: NetworkType get() = currentType

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> setInteractive(true)
                Intent.ACTION_SCREEN_OFF -> setInteractive(false)
            }
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val caps = connectivity?.getNetworkCapabilities(network)
            val link = connectivity?.getLinkProperties(network)
            publish(network, caps, link)
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            publish(network, networkCapabilities, connectivity?.getLinkProperties(network))
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            publish(network, connectivity?.getNetworkCapabilities(network), linkProperties)
        }

        override fun onLost(network: Network) {
            if (_network.value.network == network) {
                currentType = NetworkType.NONE
                _network.value = UnderlyingNetwork()
            }
        }
    }

    /** Starts tracking screen and network state. Idempotent. */
    fun start() {
        synchronized(lock) {
            if (started) return
            started = true
            setInteractive(power?.isInteractive ?: true)
            ContextCompat.registerReceiver(
                context,
                screenReceiver,
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                },
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            refreshNow()
            try {
                connectivity?.registerDefaultNetworkCallback(networkCallback)
            } catch (e: RuntimeException) {
                // TooManyRequestsException or a missing ACCESS_NETWORK_STATE; screen state still works.
                Log.w(TAG, "Network callback unavailable", e)
            }
        }
    }

    /** Stops tracking. Idempotent. */
    fun stop() {
        synchronized(lock) {
            if (!started) return
            started = false
            try {
                context.unregisterReceiver(screenReceiver)
            } catch (_: IllegalArgumentException) {
                // Not registered.
            }
            try {
                connectivity?.unregisterNetworkCallback(networkCallback)
            } catch (_: IllegalArgumentException) {
                // Not registered.
            }
        }
    }

    /** Re-reads the active network synchronously (cheap binder calls); used before the callback delivers. */
    fun refreshNow(): UnderlyingNetwork {
        val active = connectivity?.activeNetwork
        if (active == null) {
            currentType = NetworkType.NONE
            _network.value = UnderlyingNetwork()
        } else {
            publish(active, connectivity?.getNetworkCapabilities(active), connectivity?.getLinkProperties(active))
        }
        return _network.value
    }

    private fun setInteractive(value: Boolean) {
        interactive = value
        _screenOn.value = value
    }

    private fun publish(network: Network, caps: NetworkCapabilities?, link: LinkProperties?) {
        val previous = _network.value.takeIf { it.network == network }
        val type = when {
            caps == null -> previous?.type ?: NetworkType.OTHER
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkType.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkType.CELLULAR
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkType.ETHERNET
            else -> NetworkType.OTHER
        }
        val (mode, server) = if (link != null) {
            privateDnsOf(link)
        } else {
            (previous?.privateDns ?: PrivateDnsMode.OFF) to previous?.privateDnsServer
        }
        currentType = type
        // Equal values do not re-emit, so frequent capability callbacks (signal strength) cause no churn.
        _network.value = UnderlyingNetwork(
            network = network,
            type = type,
            dnsServers = link?.dnsServers ?: previous?.dnsServers.orEmpty(),
            privateDns = mode,
            privateDnsServer = server,
        )
    }

    private fun privateDnsOf(link: LinkProperties): Pair<PrivateDnsMode, String?> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return PrivateDnsMode.OFF to null
        val server = link.privateDnsServerName
        return when {
            server != null -> PrivateDnsMode.STRICT to server
            link.isPrivateDnsActive -> PrivateDnsMode.OPPORTUNISTIC to null
            else -> PrivateDnsMode.OFF to null
        }
    }

    private companion object {
        const val TAG = "DeviceContext"
    }
}
