package com.netflow.predict.ui.screens.connection

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.netflow.predict.R
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.ui.components.*
import com.netflow.predict.ui.state.*
import com.netflow.predict.ui.theme.*
import com.netflow.predict.ui.viewmodel.ConnectionDetailViewModel
import kotlinx.coroutines.launch

// ═════════════════════════════════════════════════════════════════════════════
//  Connection detail: destination, app, protocol & encryption, traffic, timing,
//  cleartext HTTP requests with redacted personal data, flag explanations,
//  and domain rules.
// ═════════════════════════════════════════════════════════════════════════════

private const val Separator = " · "

/** The data layer may pass "1.3" or an already formatted "TLS 1.3". */
private const val TlsPrefix = "TLS"

private enum class Encryption { ENCRYPTED, CLEARTEXT, UNKNOWN }

// ── Route ────────────────────────────────────────────────────────────────────

/** Connection detail destination. */
@Composable
fun ConnectionDetailRoute(
    viewModel: ConnectionDetailViewModel,
    onBack: () -> Unit,
    onNavigateToApp: (packageName: String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    ConnectionDetailScreen(
        state = state,
        onBack = onBack,
        onNavigateToApp = onNavigateToApp,
        onBlockedChange = viewModel::setDomainBlocked,
        onTrustedChange = viewModel::setDomainTrusted,
    )
}

// ── Screen ───────────────────────────────────────────────────────────────────

/** Stateless connection detail screen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionDetailScreen(
    state: ConnectionDetailUiState,
    onBack: () -> Unit,
    onNavigateToApp: (packageName: String) -> Unit,
    onBlockedChange: (Boolean) -> Unit,
    onTrustedChange: (Boolean) -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val copiedMessage = stringResource(R.string.common_copied)
    val copy: (String) -> Unit = { text ->
        clipboard.setText(AnnotatedString(text))
        // Android 13+ confirms clipboard writes itself.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            scope.launch { snackbarHostState.showSnackbar(copiedMessage) }
        }
    }
    val connection = state.connection
    val title = connection?.let { it.host ?: it.dstIp } ?: stringResource(R.string.connection_title)
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            NetFlowTopBar(
                title = title,
                scrollBehavior = scrollBehavior,
                navigationIcon = { BackButton(onClick = onBack) },
                actions = { if (connection != null) CopyMenu(connection = connection, onCopy = copy) },
            )
        },
    ) { padding ->
        when {
            state.loading -> SkeletonScreen(modifier = Modifier.padding(padding), cards = 4)
            state.notFound || connection == null -> EmptyState(
                icon = Icons.Outlined.SearchOff,
                title = stringResource(R.string.connection_not_found_title),
                body = stringResource(R.string.connection_not_found_body),
                actionLabel = stringResource(R.string.common_go_back),
                onAction = onBack,
                modifier = Modifier.padding(padding),
            )
            else -> ConnectionDetailContent(
                state = state,
                connection = connection,
                padding = padding,
                onCopy = copy,
                onNavigateToApp = onNavigateToApp,
                onBlockedChange = onBlockedChange,
                onTrustedChange = onTrustedChange,
            )
        }
    }
}

@Composable
private fun CopyMenu(connection: ConnectionItem, onCopy: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(imageVector = Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.common_more_options))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            val host = connection.host
            if (host != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.connection_copy_host)) },
                    leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                    onClick = {
                        expanded = false
                        onCopy(host)
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.connection_copy_ip)) },
                leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                onClick = {
                    expanded = false
                    onCopy(connection.dstIp)
                },
            )
        }
    }
}

@Composable
private fun ConnectionDetailContent(
    state: ConnectionDetailUiState,
    connection: ConnectionItem,
    padding: PaddingValues,
    onCopy: (String) -> Unit,
    onNavigateToApp: (String) -> Unit,
    onBlockedChange: (Boolean) -> Unit,
    onTrustedChange: (Boolean) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = Spacing.screen,
            end = Spacing.screen,
            top = padding.calculateTopPadding() + Spacing.xs,
            bottom = padding.calculateBottomPadding() + Spacing.xxl,
        ),
        verticalArrangement = Arrangement.spacedBy(Spacing.section),
    ) {
        item(key = "header") { HeaderCard(state = state, connection = connection) }
        if (state.explanations.isNotEmpty()) {
            item(key = "explanations") { ExplanationsCard(explanations = state.explanations) }
        }
        item(key = "app") { AppCard(app = connection.app, onNavigateToApp = onNavigateToApp) }
        item(key = "destination") { DestinationCard(state = state, connection = connection, onCopy = onCopy) }
        item(key = "protocol") { ProtocolCard(state = state, connection = connection) }
        item(key = "traffic") { TrafficCard(state = state, connection = connection) }
        item(key = "timing") { TimingCard(state = state, connection = connection) }
        if (state.httpRequests.isNotEmpty()) {
            item(key = "http-header") {
                SectionHeader(
                    title = stringResource(R.string.connection_http_title),
                    subtitle = stringResource(R.string.connection_http_subtitle),
                    modifier = Modifier.padding(horizontal = Spacing.xs),
                )
            }
            itemsIndexed(state.httpRequests, key = { index, _ -> "http-$index" }) { _, request ->
                HttpRequestCard(request = request)
            }
        }
        val domain = connection.host
        if (domain != null) {
            item(key = "rules") {
                DomainRulesCard(
                    domain = domain,
                    blocked = state.domainBlocked,
                    trusted = state.domainTrusted,
                    onBlockedChange = onBlockedChange,
                    onTrustedChange = onTrustedChange,
                )
            }
        }
    }
}

// ── Header ───────────────────────────────────────────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeaderCard(state: ConnectionDetailUiState, connection: ConnectionItem) {
    val colors = NetFlowTheme.colors
    val blocked = ConnectionFlag.BLOCKED in connection.flags
    NetFlowCard {
        SelectionContainer {
            Text(
                text = connection.host ?: formatEndpoint(connection.dstIp, connection.dstPort),
                style = NetFlowTheme.type.monoTitle,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        val service = state.serviceDescription ?: connection.organization
        if (service != null) {
            Spacer(Modifier.height(Spacing.xxs))
            Text(
                text = service,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(Spacing.md))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            when {
                blocked -> ToneBadge(
                    text = stringResource(R.string.connection_state_blocked),
                    tone = colors.danger,
                    icon = Icons.Outlined.Block,
                )
                connection.isActive -> LiveIndicator(Modifier.padding(vertical = 3.dp))
                else -> ToneBadge(text = stringResource(R.string.connection_state_closed), tone = colors.neutral)
            }
            if (connection.category != DomainCategory.UNKNOWN) CategoryChip(connection.category)
            ProtocolChip(label = connection.protocolLabel)
            connection.flags.byImportance()
                .filter { it != ConnectionFlag.BLOCKED }
                .forEach { FlagChip(it) }
        }
    }
}

// ── Explanations ─────────────────────────────────────────────────────────────

@Composable
private fun ExplanationsCard(explanations: List<FlagExplanation>) {
    SectionCard(
        title = stringResource(R.string.connection_why_title),
        contentPadding = PaddingValues(bottom = Spacing.sm),
    ) {
        explanations.sortedByDescending { it.severity.ordinal }.forEachIndexed { index, explanation ->
            if (index > 0) RowDivider(startIndent = Spacing.card + IconSize.appRow + Spacing.md)
            Row(
                modifier = Modifier.padding(horizontal = Spacing.card, vertical = Spacing.md),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                ToneIcon(icon = explanation.flag.icon, tone = severityTone(explanation.severity))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = explanation.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        SeverityBadge(severity = explanation.severity)
                    }
                    Text(
                        text = explanation.body,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

// ── App ──────────────────────────────────────────────────────────────────────

@Composable
private fun AppCard(app: AppRef?, onNavigateToApp: (String) -> Unit) {
    SectionCard(
        title = stringResource(R.string.connection_app_title),
        contentPadding = PaddingValues(bottom = Spacing.sm),
    ) {
        if (app == null) {
            ListRow(
                headline = stringResource(R.string.common_unknown_app),
                supporting = stringResource(R.string.connection_app_unknown_body),
                leading = { AppIcon(app = null) },
            )
        } else {
            ListRow(
                headline = app.label,
                supporting = listOfNotNull(
                    app.packageName,
                    if (app.isSystem) stringResource(R.string.common_system_app) else null,
                ).joinToString(Separator),
                leading = { AppIcon(app = app) },
                trailing = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                onClick = { onNavigateToApp(app.packageName) },
            )
        }
    }
}

// ── Destination ──────────────────────────────────────────────────────────────

@Composable
private fun DestinationCard(state: ConnectionDetailUiState, connection: ConnectionItem, onCopy: (String) -> Unit) {
    val none = stringResource(R.string.common_none)
    SectionCard(title = stringResource(R.string.connection_destination_title)) {
        val host = connection.host
        if (host != null) {
            DetailRow(
                label = stringResource(R.string.connection_host),
                value = host,
                mono = true,
                onCopy = { onCopy(host) },
            )
        }
        DetailRow(
            label = stringResource(R.string.connection_ip),
            value = connection.dstIp,
            mono = true,
            onCopy = { onCopy(connection.dstIp) },
        )
        DetailRow(label = stringResource(R.string.connection_port), value = connection.dstPort.toString(), mono = true)
        DetailRow(
            label = stringResource(R.string.connection_ip_version),
            value = stringResource(R.string.connection_ip_version_value, state.ipVersion),
        )
        DetailRow(label = stringResource(R.string.connection_dns_name), value = state.dnsName ?: none, mono = state.dnsName != null)
        DetailRow(label = stringResource(R.string.connection_sni), value = state.sni ?: none, mono = state.sni != null)
        if (state.httpHost != null) {
            DetailRow(label = stringResource(R.string.connection_http_host), value = state.httpHost, mono = true)
        }
        if (connection.organization != null) {
            DetailRow(label = stringResource(R.string.connection_organization), value = connection.organization)
        }
        DetailRow(
            label = stringResource(R.string.connection_category),
            value = stringResource(connection.category.labelRes),
        )
    }
}

// ── Protocol & encryption ────────────────────────────────────────────────────

@Composable
private fun ProtocolCard(state: ConnectionDetailUiState, connection: ConnectionItem) {
    val colors = NetFlowTheme.colors
    val encryption = encryptionOf(state, connection)
    val yes = stringResource(R.string.common_yes)
    val no = stringResource(R.string.common_no)
    SectionCard(title = stringResource(R.string.connection_protocol_title)) {
        val (tone, icon, label, body) = when (encryption) {
            Encryption.ENCRYPTED -> EncryptionSummary(
                tone = colors.safe,
                icon = Icons.Outlined.Lock,
                label = stringResource(R.string.connection_encrypted),
                body = stringResource(R.string.connection_encrypted_body),
            )
            Encryption.CLEARTEXT -> EncryptionSummary(
                tone = colors.warning,
                icon = Icons.Outlined.LockOpen,
                label = stringResource(R.string.connection_cleartext),
                body = stringResource(R.string.connection_cleartext_body),
            )
            Encryption.UNKNOWN -> EncryptionSummary(
                tone = colors.neutral,
                icon = Icons.Outlined.Lock,
                label = stringResource(R.string.connection_encryption_unknown),
                body = stringResource(R.string.connection_encryption_unknown_body),
            )
        }
        Row(
            modifier = Modifier.padding(bottom = Spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            ToneIcon(icon = icon, tone = tone)
            Column(Modifier.weight(1f)) {
                Text(text = label, style = MaterialTheme.typography.titleSmall, color = tone.content)
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        DetailRow(label = stringResource(R.string.connection_transport), value = connection.transport)
        DetailRow(label = stringResource(R.string.connection_protocol), value = connection.protocolLabel)
        val tlsVersion = state.tlsVersion
        if (tlsVersion != null) {
            DetailRow(
                label = stringResource(R.string.connection_tls_version),
                value = if (tlsVersion.startsWith(TlsPrefix)) {
                    tlsVersion
                } else {
                    stringResource(R.string.connection_tls_version_value, tlsVersion)
                },
            )
        }
        if (state.alpn.isNotEmpty()) {
            DetailRow(label = stringResource(R.string.connection_alpn), value = state.alpn.joinToString(), mono = true)
        }
        if (encryption == Encryption.ENCRYPTED) {
            DetailRow(
                label = stringResource(R.string.connection_ech),
                value = if (ConnectionFlag.ECH in connection.flags) yes else no,
            )
        }
    }
}

private data class EncryptionSummary(
    val tone: ColorTone,
    val icon: ImageVector,
    val label: String,
    val body: String,
)

private fun encryptionOf(state: ConnectionDetailUiState, connection: ConnectionItem): Encryption {
    val label = connection.protocolLabel
    return when {
        ConnectionFlag.CLEARTEXT in connection.flags -> Encryption.CLEARTEXT
        state.tlsVersion != null || label.startsWith(TlsPrefix) || label == "QUIC" || label == "DoT" -> Encryption.ENCRYPTED
        label == "HTTP" || label == "DNS" -> Encryption.CLEARTEXT
        else -> Encryption.UNKNOWN
    }
}

// ── Traffic ──────────────────────────────────────────────────────────────────

@Composable
private fun TrafficCard(state: ConnectionDetailUiState, connection: ConnectionItem) {
    val colors = NetFlowTheme.colors
    val total = connection.bytesSent + connection.bytesReceived
    SectionCard(title = stringResource(R.string.connection_traffic_title)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.lg)) {
            StatTile(
                label = stringResource(R.string.connection_sent),
                value = formatBytes(connection.bytesSent),
                caption = pluralString(R.plurals.common_packets_count, state.packetsSent.toCountInt()),
                modifier = Modifier.weight(1f),
            )
            StatTile(
                label = stringResource(R.string.connection_received),
                value = formatBytes(connection.bytesReceived),
                caption = pluralString(R.plurals.common_packets_count, state.packetsReceived.toCountInt()),
                modifier = Modifier.weight(1f),
            )
        }
        if (total > 0) {
            Spacer(Modifier.height(Spacing.md))
            val sentShare = connection.bytesSent.toFloat() / total
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(6.dp),
            ) {
                if (sentShare > 0f) {
                    Box(
                        Modifier
                            .weight(sentShare.coerceAtLeast(0.01f))
                            .fillMaxHeight()
                            .padding(end = if (sentShare < 1f) 2.dp else 0.dp)
                            .background(colors.upload, PillShape),
                    )
                }
                if (sentShare < 1f) {
                    Box(
                        Modifier
                            .weight((1f - sentShare).coerceAtLeast(0.01f))
                            .fillMaxHeight()
                            .background(colors.download, PillShape),
                    )
                }
            }
            Spacer(Modifier.height(Spacing.sm))
            ChartLegend()
        }
    }
}

/** Packet counts are shown through plural resources, which take an Int. */
private fun Long.toCountInt(): Int = coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

// ── Timing & context ─────────────────────────────────────────────────────────

@Composable
private fun TimingCard(state: ConnectionDetailUiState, connection: ConnectionItem) {
    val now = LocalNow.current
    val end = connection.endTime
    SectionCard(title = stringResource(R.string.connection_timing_title)) {
        DetailRow(label = stringResource(R.string.connection_started), value = formatDateTimeSeconds(connection.startTime))
        DetailRow(
            label = stringResource(R.string.connection_ended),
            value = if (end != null) formatDateTimeSeconds(end) else stringResource(R.string.connection_still_open),
        )
        DetailRow(
            label = stringResource(R.string.connection_duration),
            value = formatDuration((end ?: now) - connection.startTime),
        )
        DetailRow(
            label = stringResource(R.string.connection_screen),
            value = stringResource(if (state.screenOnAtStart) R.string.connection_screen_on else R.string.connection_screen_off),
        )
        DetailRow(
            label = stringResource(R.string.connection_network),
            value = state.networkLabel ?: stringResource(R.string.common_unknown),
        )
        DetailRow(label = stringResource(R.string.connection_source_port), value = state.srcPort.toString(), mono = true)
        val reason = state.closeReason
        if (reason != null) {
            DetailRow(
                label = stringResource(R.string.connection_close_reason),
                value = closeReasonRes(reason)?.let { stringResource(it) } ?: reason,
            )
        }
    }
}

// ── HTTP requests ────────────────────────────────────────────────────────────

@Composable
private fun HttpRequestCard(request: HttpRequestItem) {
    val colors = NetFlowTheme.colors
    NetFlowCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ToneBadge(text = request.method, tone = colors.warning)
            Spacer(Modifier.width(Spacing.sm))
            Text(
                text = formatDateTimeSeconds(request.timestamp),
                style = NetFlowTheme.type.numberCaption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(Spacing.sm))
        SelectionContainer {
            Text(
                text = requestUrl(request),
                style = NetFlowTheme.type.mono,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 6,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(Spacing.sm))
        if (request.userAgent != null) {
            DetailRow(label = stringResource(R.string.connection_user_agent), value = request.userAgent, mono = true)
        }
        if (request.contentType != null) {
            DetailRow(label = stringResource(R.string.connection_content_type), value = request.contentType, mono = true)
        }
        if (request.contentLength != null) {
            DetailRow(label = stringResource(R.string.connection_content_length), value = formatBytes(request.contentLength))
        }
        if (request.findings.isNotEmpty()) {
            Spacer(Modifier.height(Spacing.sm))
            Surface(
                color = colors.danger.container,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Text(
                        text = pluralString(R.plurals.connection_pii_found, request.findings.size),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.danger.content,
                    )
                    request.findings.forEach { finding -> PiiRow(finding) }
                    Text(
                        text = stringResource(R.string.connection_pii_redacted_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Host and path as one address; absolute-form targets (proxy requests) already contain the host. */
private fun requestUrl(request: HttpRequestItem): String {
    val path = request.path
    val absolute = path.startsWith("http://", ignoreCase = true) || path.startsWith("https://", ignoreCase = true)
    return if (absolute) path else request.host.orEmpty() + path
}

@Composable
private fun PiiRow(finding: PiiItem) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = finding.type,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = finding.sample,
                style = NetFlowTheme.type.monoSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Text(
            text = finding.location,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ── Domain rules ─────────────────────────────────────────────────────────────

@Composable
private fun DomainRulesCard(
    domain: String,
    blocked: Boolean,
    trusted: Boolean,
    onBlockedChange: (Boolean) -> Unit,
    onTrustedChange: (Boolean) -> Unit,
) {
    SectionCard(
        title = stringResource(R.string.connection_rules_title),
        subtitle = domain,
        contentPadding = PaddingValues(bottom = Spacing.xs),
    ) {
        SettingsSwitchRow(
            title = stringResource(R.string.connection_block_domain),
            summary = stringResource(R.string.connection_block_domain_summary),
            checked = blocked,
            onCheckedChange = onBlockedChange,
            icon = Icons.Outlined.Block,
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = stringResource(R.string.connection_trust_domain),
            summary = stringResource(R.string.connection_trust_domain_summary),
            checked = trusted,
            onCheckedChange = onTrustedChange,
            icon = Icons.Outlined.VerifiedUser,
        )
    }
}
