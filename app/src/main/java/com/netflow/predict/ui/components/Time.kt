package com.netflow.predict.ui.components

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

// ═════════════════════════════════════════════════════════════════════════════
//  A shared, coarse wall clock so relative timestamps ("5 min ago") in every
//  list refresh together, and only while the UI is visible.
// ═════════════════════════════════════════════════════════════════════════════

private const val TickIntervalMs = 30_000L

/** Current time in epoch milliseconds, refreshed every 30 s while the UI is started. */
val LocalNow = compositionLocalOf { System.currentTimeMillis() }

/** Provides [LocalNow] to [content]. Place once near the root of the UI. */
@Composable
fun ProvideCurrentTime(content: @Composable () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(initialValue = System.currentTimeMillis(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = System.currentTimeMillis()
                delay(TickIntervalMs - value % TickIntervalMs)
            }
        }
    }
    CompositionLocalProvider(LocalNow provides now, content = content)
}
