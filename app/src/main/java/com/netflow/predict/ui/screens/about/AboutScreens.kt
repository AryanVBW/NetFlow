package com.netflow.predict.ui.screens.about

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.netflow.predict.R
import com.netflow.predict.ui.components.*
import com.netflow.predict.ui.state.ConnectionFlag
import com.netflow.predict.ui.theme.*

// ═════════════════════════════════════════════════════════════════════════════
//  Static explainers: "How NetFlow works" (what it can and cannot see) and the
//  privacy policy.
// ═════════════════════════════════════════════════════════════════════════════

// ── How NetFlow works ────────────────────────────────────────────────────────

private val SeesItems = listOf(
    R.string.explainer_sees_connection,
    R.string.explainer_sees_domain,
    R.string.explainer_sees_tls,
    R.string.explainer_sees_volume,
    R.string.explainer_sees_context,
    R.string.explainer_sees_dns,
    R.string.explainer_sees_http,
)

private val CannotSeeItems = listOf(
    R.string.explainer_cannot_https,
    R.string.explainer_cannot_cellular,
    R.string.explainer_cannot_bypass,
)

/** Explains what NetFlow can and cannot see, how capture works and what each flag means. */
@Composable
fun HowItWorksScreen(onBack: () -> Unit) {
    ArticleScaffold(title = stringResource(R.string.explainer_title), onBack = onBack) {
        item(key = "intro") {
            Text(
                text = stringResource(R.string.explainer_intro),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.xs),
            )
        }
        item(key = "how") {
            ArticleCard(
                icon = Icons.Outlined.Route,
                title = stringResource(R.string.explainer_how_title),
                paragraphs = listOf(R.string.explainer_how_body),
            )
        }
        item(key = "sees") {
            ChecklistCard(
                icon = Icons.Outlined.Visibility,
                title = stringResource(R.string.explainer_sees_title),
                items = SeesItems,
                positive = true,
            )
        }
        item(key = "cannot") {
            ChecklistCard(
                icon = Icons.Outlined.VisibilityOff,
                title = stringResource(R.string.explainer_cannot_title),
                items = CannotSeeItems,
                positive = false,
            )
        }
        item(key = "private-dns") {
            ArticleCard(
                icon = Icons.Outlined.Dns,
                title = stringResource(R.string.explainer_private_dns_title),
                paragraphs = listOf(R.string.explainer_private_dns_body),
            )
        }
        item(key = "storage") {
            ArticleCard(
                icon = Icons.Outlined.Lock,
                title = stringResource(R.string.explainer_storage_title),
                paragraphs = listOf(R.string.explainer_storage_body),
            )
        }
        item(key = "flags") { FlagGlossaryCard() }
    }
}

@Composable
private fun ChecklistCard(
    icon: ImageVector,
    title: String,
    items: List<Int>,
    positive: Boolean,
) {
    val tone = if (positive) NetFlowTheme.colors.safe else NetFlowTheme.colors.neutral
    NetFlowCard {
        CardTitle(icon = icon, title = title)
        Spacer(Modifier.height(Spacing.sm))
        items.forEach { res ->
            Row(
                modifier = Modifier.padding(vertical = Spacing.xs + Spacing.xxs),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = if (positive) Icons.Outlined.Check else Icons.Outlined.Close,
                    contentDescription = null,
                    tint = tone.content,
                    modifier = Modifier
                        .padding(top = Spacing.xxs)
                        .size(IconSize.sm),
                )
                Spacer(Modifier.width(Spacing.md))
                Text(
                    text = stringResource(res),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun FlagGlossaryCard() {
    NetFlowCard {
        CardTitle(icon = Icons.Outlined.Flag, title = stringResource(R.string.explainer_flags_title))
        Spacer(Modifier.height(Spacing.sm))
        ConnectionFlag.entries.forEach { flag ->
            Column(Modifier.padding(vertical = Spacing.sm)) {
                FlagChip(flag = flag)
                Spacer(Modifier.height(Spacing.xs))
                Text(
                    text = stringResource(flag.glossaryRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@get:StringRes
private val ConnectionFlag.glossaryRes: Int
    get() = when (this) {
        ConnectionFlag.TRACKER -> R.string.explainer_flag_tracker
        ConnectionFlag.AI_SERVICE -> R.string.explainer_flag_ai_service
        ConnectionFlag.CLEARTEXT -> R.string.explainer_flag_cleartext
        ConnectionFlag.PII -> R.string.explainer_flag_pii
        ConnectionFlag.LARGE_UPLOAD -> R.string.explainer_flag_large_upload
        ConnectionFlag.BACKGROUND -> R.string.explainer_flag_background
        ConnectionFlag.DNS_BYPASS -> R.string.explainer_flag_dns_bypass
        ConnectionFlag.ECH -> R.string.explainer_flag_ech
        ConnectionFlag.DIRECT_IP -> R.string.explainer_flag_direct_ip
        ConnectionFlag.BLOCKED -> R.string.explainer_flag_blocked
    }

// ── Privacy policy ───────────────────────────────────────────────────────────

private data class PolicySection(@StringRes val title: Int, @StringRes val body: Int)

private val PolicySections = listOf(
    PolicySection(R.string.policy_processing_title, R.string.policy_processing_body),
    PolicySection(R.string.policy_use_title, R.string.policy_use_body),
    PolicySection(R.string.policy_storage_title, R.string.policy_storage_body),
    PolicySection(R.string.policy_retention_title, R.string.policy_retention_body),
    PolicySection(R.string.policy_sharing_title, R.string.policy_sharing_body),
    PolicySection(R.string.policy_permissions_title, R.string.policy_permissions_body),
    PolicySection(R.string.policy_changes_title, R.string.policy_changes_body),
    PolicySection(R.string.policy_contact_title, R.string.policy_contact_body),
)

/** The privacy policy, matching what this version of NetFlow does. */
@Composable
fun PrivacyPolicyScreen(onBack: () -> Unit) {
    ArticleScaffold(title = stringResource(R.string.policy_title), onBack = onBack) {
        item(key = "summary") {
            NetFlowCard(color = NetFlowTheme.colors.accent.container, borderColor = NetFlowTheme.colors.accent.container) {
                Text(
                    text = stringResource(R.string.policy_updated),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(Spacing.sm))
                Text(
                    text = stringResource(R.string.policy_summary),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        items(PolicySections, key = { it.title }) { section ->
            Column(Modifier.padding(horizontal = Spacing.xs)) {
                Text(
                    text = stringResource(section.title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(Spacing.sm))
                Text(
                    text = stringResource(section.body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ── Shared layout ────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArticleScaffold(
    title: String,
    onBack: () -> Unit,
    content: LazyListScope.() -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            NetFlowTopBar(
                title = title,
                scrollBehavior = scrollBehavior,
                navigationIcon = { BackButton(onClick = onBack) },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = Spacing.screen,
                end = Spacing.screen,
                top = padding.calculateTopPadding() + Spacing.sm,
                bottom = padding.calculateBottomPadding() + Spacing.xxl,
            ),
            verticalArrangement = Arrangement.spacedBy(Spacing.section + Spacing.xs),
            content = content,
        )
    }
}

@Composable
private fun ArticleCard(icon: ImageVector, title: String, paragraphs: List<Int>) {
    NetFlowCard {
        CardTitle(icon = icon, title = title)
        paragraphs.forEach { res ->
            Spacer(Modifier.height(Spacing.sm))
            Text(
                text = stringResource(res),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CardTitle(icon: ImageVector, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        ToneIcon(icon = icon, tone = NetFlowTheme.colors.accent)
        Spacer(Modifier.width(Spacing.md))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
    }
}
