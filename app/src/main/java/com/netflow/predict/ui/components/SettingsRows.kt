package com.netflow.predict.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.netflow.predict.ui.theme.*

// ═════════════════════════════════════════════════════════════════════════════
//  Settings rows: grouped cards of switch, navigation, value and action rows.
// ═════════════════════════════════════════════════════════════════════════════

/** Leading inset of dividers between settings rows that have icons. */
private val SettingsDividerInset = Spacing.card + IconSize.md + Spacing.lg

/** Group label followed by a card holding the group's rows. */
@Composable
fun SettingsGroup(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        OverlineLabel(
            text = title,
            modifier = Modifier.padding(start = Spacing.xs, bottom = Spacing.sm),
        )
        NetFlowCard(contentPadding = PaddingValues(vertical = Spacing.xs), content = content)
    }
}

/** Divider between two rows of a [SettingsGroup]. */
@Composable
fun SettingsDivider() {
    RowDivider(startIndent = SettingsDividerInset)
}

/** Row toggled as a whole; announced as a switch. */
@Composable
fun SettingsSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    SettingsRowLayout(
        title = title,
        summary = summary,
        icon = icon,
        enabled = enabled,
        modifier = modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
    ) {
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** Row that opens a screen or dialog; shows the current [value] and a chevron. */
@Composable
fun SettingsNavRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    value: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    SettingsRowLayout(
        title = title,
        summary = summary,
        icon = icon,
        enabled = enabled,
        modifier = if (enabled) modifier.clickableRow(onClick) else modifier,
    ) {
        if (value != null) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 160.dp),
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Read-only row showing a [value]. */
@Composable
fun SettingsValueRow(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    summary: String? = null,
    icon: ImageVector? = null,
    valueColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    SettingsRowLayout(title = title, summary = summary, icon = icon, modifier = modifier) {
        Text(
            text = value,
            style = NetFlowTheme.type.numberSmall,
            color = valueColor,
            maxLines = 1,
        )
    }
}

/** Row that performs an action; [destructive] colours it as dangerous. */
@Composable
fun SettingsActionRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    icon: ImageVector? = null,
    destructive: Boolean = false,
    enabled: Boolean = true,
) {
    val tint = if (destructive) NetFlowTheme.colors.danger.content else null
    SettingsRowLayout(
        title = title,
        summary = summary,
        icon = icon,
        enabled = enabled,
        titleColor = tint,
        iconTint = tint,
        modifier = if (enabled) modifier.clickableRow(onClick) else modifier,
        trailing = null,
    )
}

@Composable
private fun SettingsRowLayout(
    title: String,
    summary: String?,
    icon: ImageVector?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    titleColor: Color? = null,
    iconTint: Color? = null,
    trailing: (@Composable RowScope.() -> Unit)?,
) {
    val contentAlpha = if (enabled) 1f else 0.38f
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = Spacing.card, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.lg),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = (iconTint ?: MaterialTheme.colorScheme.onSurfaceVariant).copy(alpha = contentAlpha),
                modifier = Modifier.size(IconSize.md),
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = (titleColor ?: MaterialTheme.colorScheme.onSurface).copy(alpha = contentAlpha),
            )
            if (summary != null) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
                )
            }
        }
        if (trailing != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                content = trailing,
            )
        }
    }
}
