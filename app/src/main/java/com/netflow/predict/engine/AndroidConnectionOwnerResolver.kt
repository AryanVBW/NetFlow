package com.netflow.predict.engine

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.system.OsConstants
import androidx.annotation.RequiresApi
import com.netflow.predict.engine.owner.ProcNetEntry
import com.netflow.predict.engine.owner.ProcNetTable
import java.io.File
import java.net.InetSocketAddress

/**
 * Android implementation of [ConnectionOwnerResolver]:
 * ConnectivityManager.getConnectionOwnerUid on API 29+, /proc/net parsing on API 26–28.
 *
 * On API 29+ the lookup needs the app socket's real local address (TUN address + source port):
 * the kernel matches the exact 4-tuple, so a wildcard local address finds nothing. Only the app
 * that owns the active VPN may call it. Called from the engine's owner-lookup thread only.
 */
class AndroidConnectionOwnerResolver(private val context: Context) : ConnectionOwnerResolver {

    private val connectivity: ConnectivityManager? = context.getSystemService(ConnectivityManager::class.java)

    private class CachedTable(val entries: List<ProcNetEntry>, val readAt: Long)

    private val procCache = HashMap<String, CachedTable>()

    override fun resolve(transport: Transport, local: InetSocketAddress, remote: InetSocketAddress): Int {
        if (transport == Transport.ICMP) return ConnectionOwnerResolver.UID_UNKNOWN
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            resolveWithConnectivityManager(transport = transport, local = local, remote = remote)
        } else {
            resolveWithProcNet(transport = transport, local = local, remote = remote)
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun resolveWithConnectivityManager(transport: Transport, local: InetSocketAddress, remote: InetSocketAddress): Int {
        val cm = connectivity ?: return ConnectionOwnerResolver.UID_UNKNOWN
        val protocol = if (transport == Transport.TCP) OsConstants.IPPROTO_TCP else OsConstants.IPPROTO_UDP
        return try {
            val uid = cm.getConnectionOwnerUid(protocol, local, remote)
            if (uid < 0) ConnectionOwnerResolver.UID_UNKNOWN else uid
        } catch (_: SecurityException) {
            ConnectionOwnerResolver.UID_UNKNOWN
        } catch (_: IllegalArgumentException) {
            ConnectionOwnerResolver.UID_UNKNOWN
        }
    }

    private fun resolveWithProcNet(transport: Transport, local: InetSocketAddress, remote: InetSocketAddress): Int {
        val localBytes = local.address?.address ?: return ConnectionOwnerResolver.UID_UNKNOWN
        val remoteBytes = remote.address?.address ?: return ConnectionOwnerResolver.UID_UNKNOWN
        val base = if (transport == Transport.TCP) "tcp" else "udp"
        // IPv4 sockets of dual-stack apps are listed in the *6 table as IPv4-mapped addresses.
        val tables = if (remoteBytes.size == 4) listOf(base, base + "6") else listOf(base + "6")
        for (refresh in listOf(false, true)) {
            for (table in tables) {
                val entries = procTable(table, forceRefresh = refresh) ?: continue
                val uid = ProcNetTable.findUid(
                    entries = entries,
                    localAddress = localBytes,
                    localPort = local.port,
                    remoteAddress = remoteBytes,
                    remotePort = remote.port,
                )
                if (uid != ConnectionOwnerResolver.UID_UNKNOWN) return uid
            }
        }
        return ConnectionOwnerResolver.UID_UNKNOWN
    }

    /** Reads a procfs table, reusing a copy younger than [CACHE_MS] (or [MIN_REFRESH_MS] when forced). */
    private fun procTable(name: String, forceRefresh: Boolean): List<ProcNetEntry>? {
        val now = SystemClock.elapsedRealtime()
        val cached = procCache[name]
        val maxAge = if (forceRefresh) MIN_REFRESH_MS else CACHE_MS
        if (cached != null && now - cached.readAt < maxAge) return cached.entries
        return try {
            val entries = ProcNetTable.parse(File("/proc/net/$name").readText())
            procCache[name] = CachedTable(entries, now)
            entries
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        const val CACHE_MS = 500L
        const val MIN_REFRESH_MS = 20L
    }
}
