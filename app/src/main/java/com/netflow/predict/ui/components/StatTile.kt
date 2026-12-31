package com.netflow.predict.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.netflow.predict.ui.theme.*

// ═════════════════════════════════════════════════════════════════════════════
//  Stat tiles: one labelled figure each, usually laid out two per row.
// ═════════════════════════════════════════════════════════════════════════════

/**
 * One labelled figure. [value] uses tabular figures; [tone] tints the icon (neutral when null).
 * With [contained] the tile sits on its own tonal surface, otherwise it blends into the card
 * around it. Read by accessibility services as "label, value, caption".
 */
@Composable
fun StatTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tone: ColorTone? = null,
    caption: String? = null,
    contained: Boolean = false,
) {
    if (contained) {
        Surface(
            modifier = modifier,
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = MaterialTheme.shapes.medium,
        ) {
            StatTileBody(
                label = label,
                value = value,
                icon = icon,
                tone = tone,
                caption = caption,
                modifier = Modifier.padding(Spacing.md),
            )
        }
    } else {
        StatTileBody(label = label, value = value, icon = icon, tone = tone, caption = caption, modifier = modifier)
    }
}

@Composable
private fun StatTileBody(
    label: String,
    value: String,
    icon: ImageVector?,
    tone: ColorTone?,
    caption: String?,
    modifier: Modifier,
) {
    Column(
        modifier = modifier.semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs + Spacing.xxs),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tone?.content ?: MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(IconSize.xs + Spacing.xxs),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = value,
            style = NetFlowTheme.type.numberLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        if (caption != null) {
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
