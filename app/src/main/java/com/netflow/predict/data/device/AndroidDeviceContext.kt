package com.netflow.predict.data.device

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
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
import java.net.Inet6Address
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
    /** The network has a global IPv6 address and an IPv6 default route. */
    val hasIpv6: Boolean = true,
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

    /**
     * The real network NetFlow relays traffic through. Some Android versions report the VPN as
     * the VPN app's own default network even though the app is excluded from it, so the
     * underlying network is tracked explicitly as the best network that is not a VPN.
     */
    private val underlyingRequest: NetworkRequest = NetworkRequest.Builder()
        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        .build()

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
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    connectivity?.registerBestMatchingNetworkCallback(
                        underlyingRequest,
                        networkCallback,
                        Handler(Looper.getMainLooper()),
                    )
                } else {
                    connectivity?.registerDefaultNetworkCallback(networkCallback)
                }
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
        val active = underlyingNetwork()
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

    /** The active network when it is not a VPN, otherwise the best validated non-VPN network. */
    private fun underlyingNetwork(): Network? {
        val cm = connectivity ?: return null
        val active = cm.activeNetwork
        if (active != null && !isVpn(cm.getNetworkCapabilities(active))) return active
        @Suppress("DEPRECATION") // allNetworks is the only synchronous way to enumerate networks.
        return cm.allNetworks
            .mapNotNull { network -> cm.getNetworkCapabilities(network)?.let { network to it } }
            .filter { (_, caps) ->
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !isVpn(caps)
            }
            .sortedWith(
                compareByDescending<Pair<Network, NetworkCapabilities>> {
                    it.second.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                }.thenByDescending { it.second.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) },
            )
            .firstOrNull()
            ?.first
    }

    private fun isVpn(caps: NetworkCapabilities?): Boolean =
        caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true

    private fun publish(network: Network, caps: NetworkCapabilities?, link: LinkProperties?) {
        // Never adopt a VPN (including NetFlow's own) as the network to relay through.
        if (isVpn(caps)) return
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
            hasIpv6 = link?.let(::hasGlobalIpv6) ?: previous?.hasIpv6 ?: true,
        )
    }

    /** True when IPv6 can reach the internet: a global (not link- or site-local, not ULA) address plus a default route. */
    private fun hasGlobalIpv6(link: LinkProperties): Boolean {
        val address = link.linkAddresses.any { la ->
            val a = la.address
            a is Inet6Address && !a.isLinkLocalAddress && !a.isSiteLocalAddress && !a.isLoopbackAddress &&
                (a.address[0].toInt() and 0xFE) != 0xFC
        }
        val route = link.routes.any { it.isDefaultRoute && it.destination.address is Inet6Address }
        return address && route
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
