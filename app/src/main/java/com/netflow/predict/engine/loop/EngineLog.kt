package com.netflow.predict.engine.loop

import android.util.Log
import com.netflow.predict.BuildConfig

/**
 * Engine diagnostics. Messages go to logcat under [TAG] on Android and are dropped on a plain
 * JVM (unit tests). Callers must never pass payloads, URLs or personal data; hostnames and
 * addresses may only appear in [debug] messages, which are compiled in for debug builds only.
 */
internal object EngineLog {
    const val TAG = "NetEngine"

    private val onAndroid: Boolean =
        System.getProperty("java.vm.vendor").orEmpty().contains("Android", ignoreCase = true) ||
            System.getProperty("java.vendor").orEmpty().contains("Android", ignoreCase = true)

    /** True when per-connection diagnostics are enabled (debug builds on Android). */
    val verbose: Boolean = onAndroid && BuildConfig.DEBUG

    inline fun debug(message: () -> String) {
        if (verbose) Log.d(TAG, message())
    }

    fun info(message: String) {
        if (onAndroid) Log.i(TAG, message)
    }

    fun warn(message: String, error: Throwable? = null) {
        if (onAndroid) Log.w(TAG, message, error)
    }
}
