package com.netflow.predict.ui.screens.lock

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.netflow.predict.R
import com.netflow.predict.ui.components.*
import com.netflow.predict.ui.theme.*

// ═════════════════════════════════════════════════════════════════════════════
//  App lock: shown instead of all content until the device owner authenticates.
// ═════════════════════════════════════════════════════════════════════════════

/**
 * Full-screen lock. [onUnlock] shows the system authentication prompt; [message] explains a
 * failed attempt (e.g. too many tries).
 */
@Composable
fun LockScreen(
    onUnlock: () -> Unit,
    message: String?,
) {
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = Spacing.xxxl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            BrandMark(size = 64.dp)
            Spacer(Modifier.height(Spacing.xxl))
            Text(
                text = stringResource(R.string.lock_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(Spacing.sm))
            Text(
                text = stringResource(R.string.lock_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (message != null) {
                Spacer(Modifier.height(Spacing.lg))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = NetFlowTheme.colors.danger.content,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(Spacing.xxl))
            Button(
                onClick = onUnlock,
                modifier = Modifier
                    .widthIn(min = 200.dp)
                    .heightIn(min = 52.dp),
            ) {
                Icon(imageVector = Icons.Outlined.Lock, contentDescription = null, modifier = Modifier.size(IconSize.sm))
                Spacer(Modifier.width(Spacing.sm))
                Text(text = stringResource(R.string.lock_unlock), style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}
