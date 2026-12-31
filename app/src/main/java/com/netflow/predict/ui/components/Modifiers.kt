package com.netflow.predict.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role

// ═════════════════════════════════════════════════════════════════════════════
//  Shared modifiers.
// ═════════════════════════════════════════════════════════════════════════════

/** Makes a row tappable with a ripple and announces it as a button to accessibility services. */
fun Modifier.clickableRow(onClick: () -> Unit, onClickLabel: String? = null): Modifier =
    clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
