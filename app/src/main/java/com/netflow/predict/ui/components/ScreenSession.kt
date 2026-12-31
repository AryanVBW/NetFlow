package com.netflow.predict.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel

// ═════════════════════════════════════════════════════════════════════════════
//  Screen session: work that must run once per lifetime of a screen's
//  ViewModels, e.g. pushing restored UI state into a freshly created ViewModel.
// ═════════════════════════════════════════════════════════════════════════════

/**
 * Runs [block] once for each new set of ViewModels of the current screen (navigation entry):
 * on first display and again after process death, but not after configuration changes,
 * because the marker lives in the same ViewModelStore as the screen's own ViewModels.
 */
@Composable
fun OncePerScreenSession(block: () -> Unit) {
    val marker: ScreenSessionMarker = viewModel()
    val currentBlock by rememberUpdatedState(block)
    LaunchedEffect(marker) {
        if (!marker.done) {
            marker.done = true
            currentBlock()
        }
    }
}

/** Survives configuration changes with the screen's ViewModels; created anew after process death. */
internal class ScreenSessionMarker : ViewModel() {
    var done = false
}
