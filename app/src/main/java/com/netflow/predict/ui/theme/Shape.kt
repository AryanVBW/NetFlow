package com.netflow.predict.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

// ═════════════════════════════════════════════════════════════════════════════
//  Shape, spacing and motion tokens.
// ═════════════════════════════════════════════════════════════════════════════

// ── Shapes ───────────────────────────────────────────────────────────────────

/** Corner radii from small controls (6 dp) to sheets (28 dp); cards use [Shapes.large]. */
internal val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** Fully rounded ends for pills, chips and badges. */
val PillShape = RoundedCornerShape(percent = 50)

// ── Spacing ──────────────────────────────────────────────────────────────────

/** Spacing scale (4 dp grid) and fixed layout dimensions. */
object Spacing {
    val xxs = 2.dp
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 20.dp
    val xxl = 24.dp
    val xxxl = 32.dp
    val huge = 48.dp

    /** Horizontal margin of screen content. */
    val screen = 16.dp

    /** Inner padding of cards. */
    val card = 16.dp

    /** Vertical gap between cards and sections. */
    val section = 16.dp

    /** Minimum size of anything that can be tapped. */
    val minTouchTarget = 48.dp

    /** Maximum width of reading content on large screens. */
    val maxContentWidth = 720.dp
}

/** Icon and avatar sizes. */
object IconSize {
    val xs = 14.dp
    val sm = 18.dp
    val md = 24.dp
    val appRow = 40.dp
    val appHeader = 56.dp
    val illustration = 64.dp
}

// ── Motion ───────────────────────────────────────────────────────────────────

/** Restrained motion: short durations and a decelerating curve for things entering. */
object Motion {
    const val DurationShort = 150
    const val DurationMedium = 250
    const val DurationLong = 400

    /** Standard decelerate (Material emphasized-decelerate). */
    val EnterEasing: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    /** Standard accelerate (Material emphasized-accelerate). */
    val ExitEasing: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    /** Material standard easing for in-place changes. */
    val StandardEasing: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
}
