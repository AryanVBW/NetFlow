package com.netflow.predict.ui.screens.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.EnhancedEncryption
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Policy
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.netflow.predict.BuildConfig
import com.netflow.predict.R
import com.netflow.predict.ui.components.*
import com.netflow.predict.ui.state.*
import com.netflow.predict.ui.theme.*
import com.netflow.predict.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ═════════════════════════════════════════════════════════════════════════════
//  Settings: capture, alerts, privacy & security, data, appearance, about.
// ═════════════════════════════════════════════════════════════════════════════

private val UploadThresholdOptionsMb = listOf(1, 2, 5, 10, 25, 50, 100)
private val RetentionOptionsDays = listOf(3, 7, 14, 30, 60, 90)
private const val CsvMimeType = "text/csv"
private const val JsonMimeType = "application/json"

/** What an authentication request in Settings is for. */
private enum class PendingAuth { CLEAR_DATA, DISABLE_APP_LOCK }

private enum class SettingsDialog { DNS, THRESHOLD, RETENTION, CLEAR_DATA }

// ── Route ────────────────────────────────────────────────────────────────────

/** Settings destination: owns dialogs, file pickers, authentication and snackbars. */
@Composable
fun SettingsRoute(
    viewModel: SettingsViewModel,
    onNavigateToPrivacyPolicy: () -> Unit,
    onNavigateToHowItWorks: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var dialog by rememberSaveable { mutableStateOf<SettingsDialog?>(null) }
    var pendingAuth by rememberSaveable { mutableStateOf<PendingAuth?>(null) }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            snackbarHostState.showSnackbar(NetFlowSnackbarVisuals(message.text, message.isError))
        }
    }
    val showMessage: (String, Boolean) -> Unit = { text, isError ->
        scope.launch { snackbarHostState.showSnackbar(NetFlowSnackbarVisuals(text, isError)) }
    }

    val noScreenLock = stringResource(R.string.settings_app_lock_no_screen_lock)
    val authFailed = stringResource(R.string.settings_auth_failed)
    val authenticate = rememberDeviceAuthenticator(
        title = stringResource(R.string.settings_auth_title),
        subtitle = stringResource(R.string.settings_auth_subtitle),
    ) { outcome ->
        val action = pendingAuth
        pendingAuth = null
        when (outcome) {
            AuthOutcome.Success, AuthOutcome.Unavailable -> when (action) {
                PendingAuth.CLEAR_DATA -> viewModel.clearAllData()
                PendingAuth.DISABLE_APP_LOCK -> viewModel.setAppLockEnabled(false)
                null -> Unit
            }
            AuthOutcome.Cancelled -> Unit
            is AuthOutcome.Error -> showMessage(outcome.message ?: authFailed, true)
        }
    }

    val notificationsBlocked = stringResource(R.string.settings_notifications_blocked)
    val requestNotifications = rememberNotificationPermissionRequest { granted ->
        viewModel.setNotificationsEnabled(granted)
        if (!granted) showMessage(notificationsBlocked, true)
    }

    val exportCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(CsvMimeType)) { uri ->
        if (uri != null) viewModel.export(uri, ExportFormat.CSV)
    }
    val exportJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(JsonMimeType)) { uri ->
        if (uri != null) viewModel.export(uri, ExportFormat.JSON)
    }

    SettingsScreen(
        state = state,
        snackbarHostState = snackbarHostState,
        actions = SettingsActions(
            onThemeChange = viewModel::setTheme,
            onNotificationsChange = { enabled ->
                if (enabled) requestNotifications() else viewModel.setNotificationsEnabled(false)
            },
            onIpv6Change = viewModel::setIpv6Enabled,
            onBlockQuicChange = viewModel::setBlockQuic,
            onBlockPrivateDnsProbeChange = viewModel::setBlockPrivateDnsProbe,
            onStartOnBootChange = viewModel::setStartOnBoot,
            onAppLockChange = { enabled ->
                when {
                    !enabled -> {
                        pendingAuth = PendingAuth.DISABLE_APP_LOCK
                        authenticate()
                    }
                    DeviceAuth.isDeviceSecure(context) -> viewModel.setAppLockEnabled(true)
                    else -> showMessage(noScreenLock, true)
                }
            },
            onOpenDialog = { dialog = it },
            onExportCsv = { exportCsv.launch(exportFileName("csv")) },
            onExportJson = { exportJson.launch(exportFileName("json")) },
            onNavigateToPrivacyPolicy = onNavigateToPrivacyPolicy,
            onNavigateToHowItWorks = onNavigateToHowItWorks,
        ),
    )

    when (dialog) {
        SettingsDialog.DNS -> ChoiceDialog(
            title = stringResource(R.string.settings_dns_upstream),
            options = DnsUpstream.entries,
            selected = state.dnsUpstream,
            label = { stringResource(it.labelRes) },
            description = { stringResource(it.descriptionRes) },
            onSelect = viewModel::setDnsUpstream,
            onDismiss = { dialog = null },
        )
        SettingsDialog.THRESHOLD -> ChoiceDialog(
            title = stringResource(R.string.settings_upload_threshold),
            options = (UploadThresholdOptionsMb + state.uploadAlertThresholdMb).distinct().sorted(),
            selected = state.uploadAlertThresholdMb,
            label = { stringResource(R.string.settings_upload_threshold_value, it) },
            onSelect = viewModel::setUploadAlertThresholdMb,
            onDismiss = { dialog = null },
        )
        SettingsDialog.RETENTION -> ChoiceDialog(
            title = stringResource(R.string.settings_retention),
            options = (RetentionOptionsDays + state.retentionDays).distinct().sorted(),
            selected = state.retentionDays,
            label = { pluralString(R.plurals.settings_retention_days, it) },
            onSelect = viewModel::setRetentionDays,
            onDismiss = { dialog = null },
        )
        SettingsDialog.CLEAR_DATA -> ConfirmDialog(
            title = stringResource(R.string.settings_clear_confirm_title),
            body = stringResource(R.string.settings_clear_confirm_body),
            confirmLabel = stringResource(R.string.settings_clear_confirm),
            icon = Icons.Outlined.DeleteForever,
            destructive = true,
            onConfirm = {
                dialog = null
                if (state.appLockEnabled) {
                    pendingAuth = PendingAuth.CLEAR_DATA
                    authenticate()
                } else {
                    viewModel.clearAllData()
                }
            },
            onDismiss = { dialog = null },
        )
        null -> Unit
    }
}

private fun exportFileName(extension: String): String {
    val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
    return "netflow-export-$stamp.$extension"
}

/** Callbacks of the Settings screen. */
@Immutable
private class SettingsActions(
    val onThemeChange: (ThemePreference) -> Unit,
    val onNotificationsChange: (Boolean) -> Unit,
    val onIpv6Change: (Boolean) -> Unit,
    val onBlockQuicChange: (Boolean) -> Unit,
    val onBlockPrivateDnsProbeChange: (Boolean) -> Unit,
    val onStartOnBootChange: (Boolean) -> Unit,
    val onAppLockChange: (Boolean) -> Unit,
    val onOpenDialog: (SettingsDialog) -> Unit,
    val onExportCsv: () -> Unit,
    val onExportJson: () -> Unit,
    val onNavigateToPrivacyPolicy: () -> Unit,
    val onNavigateToHowItWorks: () -> Unit,
)

// ── Screen ───────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(
    state: SettingsUiState,
    snackbarHostState: SnackbarHostState,
    actions: SettingsActions,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { NetFlowSnackbarHost(snackbarHostState) },
        topBar = {
            Column {
                NetFlowTopBar(title = stringResource(R.string.settings_title), scrollBehavior = scrollBehavior)
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
    ) { padding ->
        if (state.loading) {
            SkeletonScreen(modifier = Modifier.padding(padding), cards = 4)
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = Spacing.screen,
                    end = Spacing.screen,
                    top = padding.calculateTopPadding() + Spacing.sm,
                    bottom = padding.calculateBottomPadding() + Spacing.xxl,
                ),
                verticalArrangement = Arrangement.spacedBy(Spacing.xxl),
            ) {
                item(key = "capture") { CaptureGroup(state, actions) }
                item(key = "alerts") { AlertsGroup(state, actions) }
                item(key = "security") { SecurityGroup(state, actions) }
                item(key = "data") { DataGroup(state, actions) }
                item(key = "appearance") { AppearanceGroup(state, actions) }
                item(key = "about") { AboutGroup(state, actions) }
            }
        }
    }
}

// ── Groups ───────────────────────────────────────────────────────────────────

@Composable
private fun CaptureGroup(state: SettingsUiState, actions: SettingsActions) {
    Column {
        SettingsGroup(title = stringResource(R.string.settings_group_capture)) {
            SettingsSwitchRow(
                title = stringResource(R.string.settings_ipv6),
                summary = stringResource(R.string.settings_ipv6_summary),
                checked = state.ipv6Enabled,
                onCheckedChange = actions.onIpv6Change,
                icon = Icons.Outlined.Language,
            )
            SettingsDivider()
            SettingsSwitchRow(
                title = stringResource(R.string.settings_block_quic),
                summary = stringResource(R.string.settings_block_quic_summary),
                checked = state.blockQuic,
                onCheckedChange = actions.onBlockQuicChange,
                icon = Icons.Outlined.Bolt,
            )
            SettingsDivider()
            SettingsSwitchRow(
                title = stringResource(R.string.settings_block_dot),
                summary = stringResource(R.string.settings_block_dot_summary),
                checked = state.blockPrivateDnsProbe,
                onCheckedChange = actions.onBlockPrivateDnsProbeChange,
                icon = Icons.Outlined.VisibilityOff,
            )
            SettingsDivider()
            SettingsNavRow(
                title = stringResource(R.string.settings_dns_upstream),
                value = stringResource(state.dnsUpstream.labelRes),
                onClick = { actions.onOpenDialog(SettingsDialog.DNS) },
                icon = Icons.Outlined.Dns,
            )
            SettingsDivider()
            SettingsSwitchRow(
                title = stringResource(R.string.settings_start_on_boot),
                summary = stringResource(R.string.settings_start_on_boot_summary),
                checked = state.startOnBoot,
                onCheckedChange = actions.onStartOnBootChange,
                icon = Icons.Outlined.PowerSettingsNew,
            )
        }
        GroupFootnote(text = stringResource(R.string.settings_capture_footnote))
    }
}

@Composable
private fun AlertsGroup(state: SettingsUiState, actions: SettingsActions) {
    SettingsGroup(title = stringResource(R.string.settings_group_alerts)) {
        SettingsSwitchRow(
            title = stringResource(R.string.settings_notifications),
            summary = stringResource(R.string.settings_notifications_summary),
            checked = state.notificationsEnabled,
            onCheckedChange = actions.onNotificationsChange,
            icon = Icons.Outlined.Notifications,
        )
        SettingsDivider()
        SettingsNavRow(
            title = stringResource(R.string.settings_upload_threshold),
            summary = stringResource(R.string.settings_upload_threshold_summary),
            value = stringResource(R.string.settings_upload_threshold_value, state.uploadAlertThresholdMb),
            onClick = { actions.onOpenDialog(SettingsDialog.THRESHOLD) },
            icon = Icons.Outlined.CloudUpload,
        )
    }
}

@Composable
private fun SecurityGroup(state: SettingsUiState, actions: SettingsActions) {
    val colors = NetFlowTheme.colors
    SettingsGroup(title = stringResource(R.string.settings_group_security)) {
        SettingsSwitchRow(
            title = stringResource(R.string.settings_app_lock),
            summary = stringResource(R.string.settings_app_lock_summary),
            checked = state.appLockEnabled,
            onCheckedChange = actions.onAppLockChange,
            icon = Icons.Outlined.Fingerprint,
        )
        SettingsDivider()
        SettingsValueRow(
            title = stringResource(R.string.settings_database),
            summary = stringResource(
                if (state.databaseEncrypted) R.string.settings_database_encrypted_summary else R.string.settings_database_plain_summary,
            ),
            value = stringResource(if (state.databaseEncrypted) R.string.settings_database_encrypted else R.string.settings_database_plain),
            valueColor = if (state.databaseEncrypted) colors.safe.content else colors.danger.content,
            icon = Icons.Outlined.EnhancedEncryption,
        )
    }
}

@Composable
private fun DataGroup(state: SettingsUiState, actions: SettingsActions) {
    SettingsGroup(title = stringResource(R.string.settings_group_data)) {
        SettingsNavRow(
            title = stringResource(R.string.settings_retention),
            summary = stringResource(R.string.settings_retention_summary),
            value = pluralString(R.plurals.settings_retention_days, state.retentionDays),
            onClick = { actions.onOpenDialog(SettingsDialog.RETENTION) },
            icon = Icons.Outlined.History,
        )
        SettingsDivider()
        SettingsValueRow(
            title = stringResource(R.string.settings_storage),
            value = formatBytes(state.storageBytes),
            icon = Icons.Outlined.Storage,
        )
        SettingsDivider()
        SettingsActionRow(
            title = stringResource(R.string.settings_export_csv),
            summary = stringResource(R.string.settings_export_summary),
            onClick = actions.onExportCsv,
            icon = Icons.Outlined.TableChart,
            enabled = !state.busy,
        )
        SettingsDivider()
        SettingsActionRow(
            title = stringResource(R.string.settings_export_json),
            summary = stringResource(R.string.settings_export_summary),
            onClick = actions.onExportJson,
            icon = Icons.Outlined.DataObject,
            enabled = !state.busy,
        )
        SettingsDivider()
        SettingsActionRow(
            title = stringResource(R.string.settings_clear),
            summary = stringResource(R.string.settings_clear_summary),
            onClick = { actions.onOpenDialog(SettingsDialog.CLEAR_DATA) },
            icon = Icons.Outlined.DeleteForever,
            destructive = true,
            enabled = !state.busy,
        )
    }
}

@Composable
private fun AppearanceGroup(state: SettingsUiState, actions: SettingsActions) {
    SettingsGroup(title = stringResource(R.string.settings_group_appearance)) {
        Column(Modifier.padding(horizontal = Spacing.card, vertical = Spacing.md)) {
            Text(
                text = stringResource(R.string.settings_theme),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(Spacing.md))
            SegmentedChoice(
                options = ThemePreference.entries,
                selected = state.theme,
                onSelect = actions.onThemeChange,
                label = { stringResource(it.labelRes) },
            )
        }
    }
}

@Composable
private fun AboutGroup(state: SettingsUiState, actions: SettingsActions) {
    SettingsGroup(title = stringResource(R.string.settings_group_about)) {
        SettingsNavRow(
            title = stringResource(R.string.settings_how_it_works),
            summary = stringResource(R.string.settings_how_it_works_summary),
            onClick = actions.onNavigateToHowItWorks,
            icon = Icons.AutoMirrored.Outlined.HelpOutline,
        )
        SettingsDivider()
        SettingsNavRow(
            title = stringResource(R.string.settings_privacy_policy),
            onClick = actions.onNavigateToPrivacyPolicy,
            icon = Icons.Outlined.Policy,
        )
        SettingsDivider()
        SettingsValueRow(
            title = stringResource(R.string.settings_version),
            value = state.versionName.ifBlank { BuildConfig.VERSION_NAME },
            icon = Icons.Outlined.Info,
        )
    }
}

@Composable
private fun GroupFootnote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = Spacing.xs, end = Spacing.xs, top = Spacing.sm),
    )
}

// ── Snackbars ────────────────────────────────────────────────────────────────

private class NetFlowSnackbarVisuals(
    override val message: String,
    val isError: Boolean,
) : SnackbarVisuals {
    override val actionLabel: String? = null
    override val withDismissAction: Boolean = isError
    override val duration: SnackbarDuration = if (isError) SnackbarDuration.Long else SnackbarDuration.Short
}

@Composable
private fun NetFlowSnackbarHost(state: SnackbarHostState) {
    SnackbarHost(state) { data ->
        val isError = (data.visuals as? NetFlowSnackbarVisuals)?.isError == true
        Snackbar(
            snackbarData = data,
            containerColor = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.inverseSurface,
            contentColor = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.inverseOnSurface,
            dismissActionContentColor = if (isError) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.inverseOnSurface
            },
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.padding(horizontal = Spacing.sm),
        )
    }
}
