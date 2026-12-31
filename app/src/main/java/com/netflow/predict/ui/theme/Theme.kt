package com.netflow.predict.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.ui.state.ThemePreference

// ═════════════════════════════════════════════════════════════════════════════
//  NetFlow theme: Material 3 colour scheme plus NetFlow-specific tokens.
// ═════════════════════════════════════════════════════════════════════════════

// ── Colour schemes ───────────────────────────────────────────────────────────

private val DarkColorScheme: ColorScheme = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = DarkOnPrimary,
    primaryContainer = DarkPrimaryContainer,
    onPrimaryContainer = DarkOnPrimaryContainer,
    inversePrimary = LightPrimary,
    secondary = DarkSecondary,
    onSecondary = DarkOnSecondary,
    secondaryContainer = DarkSecondaryContainer,
    onSecondaryContainer = DarkOnSecondaryContainer,
    tertiary = DarkTertiary,
    onTertiary = DarkOnTertiary,
    tertiaryContainer = DarkTertiaryContainer,
    onTertiaryContainer = DarkOnTertiaryContainer,
    background = DarkBackground,
    onBackground = DarkOnSurface,
    surface = DarkBackground,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceContainerHigh,
    onSurfaceVariant = DarkOnSurfaceVariant,
    surfaceTint = DarkPrimary,
    inverseSurface = DarkOnSurface,
    inverseOnSurface = DarkSurfaceContainer,
    error = DarkError,
    onError = DarkOnError,
    errorContainer = DarkErrorContainer,
    onErrorContainer = DarkOnErrorContainer,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    scrim = ScrimBlack,
    surfaceBright = DarkSurfaceBright,
    surfaceDim = DarkBackground,
    surfaceContainerLowest = DarkSurfaceContainerLowest,
    surfaceContainerLow = DarkSurfaceContainerLow,
    surfaceContainer = DarkSurfaceContainer,
    surfaceContainerHigh = DarkSurfaceContainerHigh,
    surfaceContainerHighest = DarkSurfaceContainerHighest,
)

private val LightColorScheme: ColorScheme = lightColorScheme(
    primary = LightPrimary,
    onPrimary = LightOnPrimary,
    primaryContainer = LightPrimaryContainer,
    onPrimaryContainer = LightOnPrimaryContainer,
    inversePrimary = DarkPrimary,
    secondary = LightSecondary,
    onSecondary = LightOnSecondary,
    secondaryContainer = LightSecondaryContainer,
    onSecondaryContainer = LightOnSecondaryContainer,
    tertiary = LightTertiary,
    onTertiary = LightOnTertiary,
    tertiaryContainer = LightTertiaryContainer,
    onTertiaryContainer = LightOnTertiaryContainer,
    background = LightBackground,
    onBackground = LightOnSurface,
    surface = LightBackground,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceContainerHigh,
    onSurfaceVariant = LightOnSurfaceVariant,
    surfaceTint = LightPrimary,
    inverseSurface = LightOnSurface,
    inverseOnSurface = LightSurfaceContainer,
    error = LightError,
    onError = LightOnError,
    errorContainer = LightErrorContainer,
    onErrorContainer = LightOnErrorContainer,
    outline = LightOutline,
    outlineVariant = LightOutlineVariant,
    scrim = ScrimBlack,
    surfaceBright = LightSurfaceContainerLowest,
    surfaceDim = LightSurfaceDim,
    surfaceContainerLowest = LightSurfaceContainerLowest,
    surfaceContainerLow = LightSurfaceContainerLow,
    surfaceContainer = LightSurfaceContainer,
    surfaceContainerHigh = LightSurfaceContainerHigh,
    surfaceContainerHighest = LightSurfaceContainerHighest,
)

// ── Composition locals ───────────────────────────────────────────────────────

private val LocalNetFlowColors = staticCompositionLocalOf { DarkNetFlowColors }
private val LocalNetFlowTypography = staticCompositionLocalOf { AppExtendedTypography }

/** Entry point to NetFlow's tokens, alongside [MaterialTheme]. */
object NetFlowTheme {
    /** Semantic, category and chart colours for the current theme. */
    val colors: NetFlowColors
        @Composable @ReadOnlyComposable
        get() = LocalNetFlowColors.current

    /** Number, monospace and overline text styles. */
    val type: NetFlowTypography
        @Composable @ReadOnlyComposable
        get() = LocalNetFlowTypography.current
}

// ── Theme ────────────────────────────────────────────────────────────────────

/** True when [this] preference resolves to the dark theme right now. */
@Composable
@ReadOnlyComposable
fun ThemePreference.isDark(): Boolean = when (this) {
    ThemePreference.SYSTEM -> isSystemInDarkTheme()
    ThemePreference.DARK -> true
    ThemePreference.LIGHT -> false
}

/**
 * Applies the NetFlow design system. System-bar icon colours are set by the activity
 * (it owns the window), so this composable stays side-effect free and preview-safe.
 */
@Composable
fun NetFlowTheme(
    theme: ThemePreference,
    content: @Composable () -> Unit,
) {
    val dark = theme.isDark()
    CompositionLocalProvider(
        LocalNetFlowColors provides if (dark) DarkNetFlowColors else LightNetFlowColors,
        LocalNetFlowTypography provides AppExtendedTypography,
    ) {
        MaterialTheme(
            colorScheme = if (dark) DarkColorScheme else LightColorScheme,
            typography = AppTypography,
            shapes = AppShapes,
            content = content,
        )
    }
}

// ── Token lookups ────────────────────────────────────────────────────────────

/** Tone used for chips, icons and chart segments of a [DomainCategory]. */
fun NetFlowColors.categoryTone(category: DomainCategory): ColorTone = when (category) {
    DomainCategory.ADVERTISING -> categoryAdvertising
    DomainCategory.ANALYTICS -> categoryAnalytics
    DomainCategory.AI -> categoryAi
    DomainCategory.PLATFORM -> categoryPlatform
    DomainCategory.SOCIAL -> categorySocial
    DomainCategory.CDN -> categoryCdn
    DomainCategory.CLOUD -> categoryCloud
    DomainCategory.DNS -> categoryDns
    DomainCategory.UNKNOWN -> categoryUnknown
}
