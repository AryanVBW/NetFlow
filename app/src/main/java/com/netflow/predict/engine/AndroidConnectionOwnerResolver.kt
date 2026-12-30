package com.netflow.predict.engine

import android.content.Context
import java.net.InetSocketAddress

/**
 * Android implementation of [ConnectionOwnerResolver]:
 * ConnectivityManager.getConnectionOwnerUid on API 29+, /proc/net parsing on API 26–28.
 * STUB: replaced by the engine implementation.
 */
class AndroidConnectionOwnerResolver(private val context: Context) : ConnectionOwnerResolver {
    override fun resolve(transport: Transport, local: InetSocketAddress, remote: InetSocketAddress): Int =
        ConnectionOwnerResolver.UID_UNKNOWN
}
