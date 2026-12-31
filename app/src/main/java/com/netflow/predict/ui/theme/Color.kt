package com.netflow.predict.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

// ═════════════════════════════════════════════════════════════════════════════
//  Colour tokens. This is the only file that may contain literal colour values.
//  Dark-first: deep neutral surfaces, one indigo accent, semantic tones for
//  safe / info / warning / danger and one tone per DomainCategory.
//  The raw palette is internal; screens read colours through MaterialTheme.colorScheme
//  and NetFlowTheme.colors so both themes stay consistent.
// ═════════════════════════════════════════════════════════════════════════════

// ── Dark palette ─────────────────────────────────────────────────────────────

internal val DarkBackground = Color(0xFF0B0D12)
internal val DarkSurfaceContainerLowest = Color(0xFF07080C)
internal val DarkSurfaceContainerLow = Color(0xFF12151C)
internal val DarkSurfaceContainer = Color(0xFF161A22)
internal val DarkSurfaceContainerHigh = Color(0xFF1C2029)
internal val DarkSurfaceContainerHighest = Color(0xFF232834)
internal val DarkSurfaceBright = Color(0xFF2A2E39)
internal val DarkOnSurface = Color(0xFFE7E9EF)
internal val DarkOnSurfaceVariant = Color(0xFF9CA3B4)
internal val DarkOutline = Color(0xFF5C6477)
internal val DarkOutlineVariant = Color(0xFF262B36)
internal val DarkCardBorder = Color(0xFF20242E)

internal val DarkPrimary = Color(0xFF8F98FF)
internal val DarkOnPrimary = Color(0xFF0F1550)
internal val DarkPrimaryContainer = Color(0xFF2A3080)
internal val DarkOnPrimaryContainer = Color(0xFFDFE1FF)

internal val DarkSecondary = Color(0xFFB7BED0)
internal val DarkOnSecondary = Color(0xFF222736)
internal val DarkSecondaryContainer = Color(0xFF2A303E)
internal val DarkOnSecondaryContainer = Color(0xFFDCE1EE)

internal val DarkTertiary = Color(0xFF4FD1C5)
internal val DarkOnTertiary = Color(0xFF00302C)
internal val DarkTertiaryContainer = Color(0xFF0E4A45)
internal val DarkOnTertiaryContainer = Color(0xFFB8F2EB)

internal val DarkError = Color(0xFFFF7A72)
internal val DarkOnError = Color(0xFF4A0A07)
internal val DarkErrorContainer = Color(0xFF5C1714)
internal val DarkOnErrorContainer = Color(0xFFFFDAD6)

internal val DarkSafe = Color(0xFF4CD38E)
internal val DarkInfo = Color(0xFF68B6FF)
internal val DarkWarning = Color(0xFFF5B84D)
internal val DarkDanger = Color(0xFFFF7A72)
internal val DarkNeutral = Color(0xFF9CA3B4)

internal val DarkCategoryAdvertising = Color(0xFFF47FAA)
internal val DarkCategoryAnalytics = Color(0xFFF5A262)
internal val DarkCategoryAi = Color(0xFFC495FF)
internal val DarkCategoryPlatform = Color(0xFF86AEE6)
internal val DarkCategorySocial = Color(0xFF58C8EA)
internal val DarkCategoryCdn = Color(0xFF55CFAE)
internal val DarkCategoryCloud = Color(0xFFA7B0C8)
internal val DarkCategoryDns = Color(0xFFC3D666)
internal val DarkCategoryUnknown = Color(0xFF8E95A6)

// ── Light palette ────────────────────────────────────────────────────────────

internal val LightBackground = Color(0xFFF5F6F9)
internal val LightSurfaceContainerLowest = Color(0xFFFFFFFF)
internal val LightSurfaceContainerLow = Color(0xFFFAFBFC)
internal val LightSurfaceContainer = Color(0xFFEEF0F4)
internal val LightSurfaceContainerHigh = Color(0xFFE8EBF0)
internal val LightSurfaceContainerHighest = Color(0xFFE2E5EB)
internal val LightSurfaceDim = Color(0xFFD9DCE3)
internal val LightOnSurface = Color(0xFF161A22)
internal val LightOnSurfaceVariant = Color(0xFF596173)
internal val LightOutline = Color(0xFF7A8193)
internal val LightOutlineVariant = Color(0xFFDADDE4)
internal val LightCardBorder = Color(0xFFE3E6EC)

internal val LightPrimary = Color(0xFF4A52D4)
internal val LightOnPrimary = Color(0xFFFFFFFF)
internal val LightPrimaryContainer = Color(0xFFE1E3FF)
internal val LightOnPrimaryContainer = Color(0xFF161C70)

internal val LightSecondary = Color(0xFF5A6275)
internal val LightOnSecondary = Color(0xFFFFFFFF)
internal val LightSecondaryContainer = Color(0xFFE3E6EE)
internal val LightOnSecondaryContainer = Color(0xFF1B2030)

internal val LightTertiary = Color(0xFF0E7C74)
internal val LightOnTertiary = Color(0xFFFFFFFF)
internal val LightTertiaryContainer = Color(0xFFCFF1EC)
internal val LightOnTertiaryContainer = Color(0xFF00302C)

internal val LightError = Color(0xFFB3261E)
internal val LightOnError = Color(0xFFFFFFFF)
internal val LightErrorContainer = Color(0xFFF9DEDC)
internal val LightOnErrorContainer = Color(0xFF410E0B)

internal val LightSafe = Color(0xFF17794A)
internal val LightInfo = Color(0xFF1D63B0)
internal val LightWarning = Color(0xFF8F5600)
internal val LightDanger = Color(0xFFB3261E)
internal val LightNeutral = Color(0xFF596173)

internal val LightCategoryAdvertising = Color(0xFFB0306A)
internal val LightCategoryAnalytics = Color(0xFFA14C00)
internal val LightCategoryAi = Color(0xFF7440C8)
internal val LightCategoryPlatform = Color(0xFF30609E)
internal val LightCategorySocial = Color(0xFF0A6F8C)
internal val LightCategoryCdn = Color(0xFF0F7A5E)
internal val LightCategoryCloud = Color(0xFF4F5A78)
internal val LightCategoryDns = Color(0xFF5E7012)
internal val LightCategoryUnknown = Color(0xFF5F6676)

// ── Shared ───────────────────────────────────────────────────────────────────

internal val ScrimBlack = Color(0xFF000000)
internal val TransparentColor = Color(0x00000000)

/** Navigation-bar scrim behind three-button navigation on light backgrounds. */
internal val SystemBarLightScrim = Color(0xE6FFFFFF)

/** Navigation-bar scrim behind three-button navigation on dark backgrounds. */
internal val SystemBarDarkScrim = Color(0x801B1B1B)

// ── Semantic tones ───────────────────────────────────────────────────────────

/** Alpha of a tone's container relative to its content colour. */
private const val DarkContainerAlpha = 0.16f
private const val LightContainerAlpha = 0.11f

/**
 * A foreground colour and the tinted container it sits on (chips, badges, banners).
 * [content] meets WCAG AA contrast on [container] and on the card surface.
 */
@Immutable
data class ColorTone(val content: Color, val container: Color)

private fun Color.darkTone() = ColorTone(content = this, container = copy(alpha = DarkContainerAlpha))
private fun Color.lightTone() = ColorTone(content = this, container = copy(alpha = LightContainerAlpha))

/** Colours that Material's [androidx.compose.material3.ColorScheme] has no role for. */
@Immutable
data class NetFlowColors(
    val isDark: Boolean,
    /** Card and list-group surface. */
    val card: Color,
    /** Hairline border around cards. */
    val cardBorder: Color,
    val accent: ColorTone,
    val safe: ColorTone,
    val info: ColorTone,
    val warning: ColorTone,
    val danger: ColorTone,
    val neutral: ColorTone,
    /** Data leaving the device. */
    val upload: Color,
    /** Data arriving on the device. */
    val download: Color,
    val chartGrid: Color,
    val skeleton: Color,
    val skeletonHighlight: Color,
    val categoryAdvertising: ColorTone,
    val categoryAnalytics: ColorTone,
    val categoryAi: ColorTone,
    val categoryPlatform: ColorTone,
    val categorySocial: ColorTone,
    val categoryCdn: ColorTone,
    val categoryCloud: ColorTone,
    val categoryDns: ColorTone,
    val categoryUnknown: ColorTone,
)

internal val DarkNetFlowColors = NetFlowColors(
    isDark = true,
    card = DarkSurfaceContainerLow,
    cardBorder = DarkCardBorder,
    accent = DarkPrimary.darkTone(),
    safe = DarkSafe.darkTone(),
    info = DarkInfo.darkTone(),
    warning = DarkWarning.darkTone(),
    danger = DarkDanger.darkTone(),
    neutral = DarkNeutral.darkTone(),
    upload = DarkPrimary,
    download = DarkTertiary,
    chartGrid = DarkOutlineVariant,
    skeleton = DarkSurfaceContainerHigh,
    skeletonHighlight = DarkSurfaceContainerHighest,
    categoryAdvertising = DarkCategoryAdvertising.darkTone(),
    categoryAnalytics = DarkCategoryAnalytics.darkTone(),
    categoryAi = DarkCategoryAi.darkTone(),
    categoryPlatform = DarkCategoryPlatform.darkTone(),
    categorySocial = DarkCategorySocial.darkTone(),
    categoryCdn = DarkCategoryCdn.darkTone(),
    categoryCloud = DarkCategoryCloud.darkTone(),
    categoryDns = DarkCategoryDns.darkTone(),
    categoryUnknown = DarkCategoryUnknown.darkTone(),
)

internal val LightNetFlowColors = NetFlowColors(
    isDark = false,
    card = LightSurfaceContainerLowest,
    cardBorder = LightCardBorder,
    accent = LightPrimary.lightTone(),
    safe = LightSafe.lightTone(),
    info = LightInfo.lightTone(),
    warning = LightWarning.lightTone(),
    danger = LightDanger.lightTone(),
    neutral = LightNeutral.lightTone(),
    upload = LightPrimary,
    download = LightTertiary,
    chartGrid = LightOutlineVariant,
    skeleton = LightSurfaceContainerHigh,
    skeletonHighlight = LightSurfaceContainerLow,
    categoryAdvertising = LightCategoryAdvertising.lightTone(),
    categoryAnalytics = LightCategoryAnalytics.lightTone(),
    categoryAi = LightCategoryAi.lightTone(),
    categoryPlatform = LightCategoryPlatform.lightTone(),
    categorySocial = LightCategorySocial.lightTone(),
    categoryCdn = LightCategoryCdn.lightTone(),
    categoryCloud = LightCategoryCloud.lightTone(),
    categoryDns = LightCategoryDns.lightTone(),
    categoryUnknown = LightCategoryUnknown.lightTone(),
)
