package com.netflow.predict.ui.screens.onboarding

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.netflow.predict.R
import com.netflow.predict.ui.components.*
import com.netflow.predict.ui.theme.*
import com.netflow.predict.ui.viewmodel.HomeViewModel

// ═════════════════════════════════════════════════════════════════════════════
//  Onboarding (first run only): what NetFlow does, a prominent disclosure of
//  what the local VPN inspects, and a single action that asks for consent.
// ═════════════════════════════════════════════════════════════════════════════

private val ContentMaxWidth = 560.dp

// ── Route ────────────────────────────────────────────────────────────────────

/**
 * "Start monitoring" asks for VPN consent, starts monitoring through [homeViewModel], asks for
 * notification permission on Android 13+, then calls [onFinished]. "Not now" finishes at once.
 */
@Composable
fun OnboardingRoute(
    homeViewModel: HomeViewModel,
    onFinished: () -> Unit,
) {
    var consentDenied by remember { mutableStateOf(false) }
    val requestNotifications = rememberNotificationPermissionRequest { onFinished() }
    val requestVpn = rememberVpnConsentRequest(
        onGranted = {
            consentDenied = false
            homeViewModel.startMonitoring()
            requestNotifications()
        },
        onDenied = { consentDenied = true },
    )
    OnboardingScreen(
        consentDenied = consentDenied,
        onStartMonitoring = requestVpn,
        onNotNow = onFinished,
    )
}

// ── Screen ───────────────────────────────────────────────────────────────────

/** Stateless onboarding screen. */
@Composable
fun OnboardingScreen(
    consentDenied: Boolean,
    onStartMonitoring: () -> Unit,
    onNotNow: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.TopCenter,
        ) {
            // At least as tall as the viewport, so the actions sit at the bottom on tall
            // screens and the whole page scrolls on short ones or with large fonts.
            val viewportHeight = maxHeight
            Column(
                modifier = Modifier
                    .widthIn(max = ContentMaxWidth)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = viewportHeight)
                    .padding(horizontal = Spacing.xxl, vertical = Spacing.xl),
            ) {
                Spacer(Modifier.height(Spacing.xl))
                BrandMark(size = 56.dp)
                Spacer(Modifier.height(Spacing.xxl))
                Text(
                    text = stringResource(R.string.onboarding_headline),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(Spacing.md))
                Text(
                    text = stringResource(R.string.onboarding_body),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(Spacing.xxl))
                DisclosureCard()
                Spacer(Modifier.height(Spacing.xxl))
                Spacer(Modifier.weight(1f))
                if (consentDenied) {
                    Text(
                        text = stringResource(R.string.onboarding_consent_denied),
                        style = MaterialTheme.typography.bodyMedium,
                        color = NetFlowTheme.colors.danger.content,
                        modifier = Modifier.padding(bottom = Spacing.md),
                    )
                }
                Button(
                    onClick = onStartMonitoring,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp),
                ) {
                    Text(text = stringResource(R.string.onboarding_start), style = MaterialTheme.typography.titleSmall)
                }
                Spacer(Modifier.height(Spacing.sm))
                TextButton(
                    onClick = onNotNow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = Spacing.minTouchTarget),
                ) {
                    Text(text = stringResource(R.string.onboarding_not_now))
                }
                Spacer(Modifier.height(Spacing.sm))
                Text(
                    text = stringResource(R.string.onboarding_footnote),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun DisclosureCard() {
    NetFlowCard {
        OverlineLabel(text = stringResource(R.string.onboarding_disclosure_title))
        Spacer(Modifier.height(Spacing.md))
        DisclosureItem(
            icon = Icons.Outlined.VpnKey,
            title = stringResource(R.string.onboarding_disclosure_vpn_title),
            body = stringResource(R.string.onboarding_disclosure_vpn_body),
        )
        DisclosureItem(
            icon = Icons.Outlined.Visibility,
            title = stringResource(R.string.onboarding_disclosure_inspect_title),
            body = stringResource(R.string.onboarding_disclosure_inspect_body),
        )
        DisclosureItem(
            icon = Icons.Outlined.CloudOff,
            title = stringResource(R.string.onboarding_disclosure_local_title),
            body = stringResource(R.string.onboarding_disclosure_local_body),
        )
        DisclosureItem(
            icon = Icons.Outlined.Lock,
            title = stringResource(R.string.onboarding_disclosure_storage_title),
            body = stringResource(R.string.onboarding_disclosure_storage_body),
        )
    }
}

@Composable
private fun DisclosureItem(icon: ImageVector, title: String, body: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Spacing.sm)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        ToneIcon(icon = icon, tone = NetFlowTheme.colors.accent)
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(Spacing.xxs))
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
