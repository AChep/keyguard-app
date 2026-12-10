package com.artemchep.keyguard.ui.toolbar.material

import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.unit.dp

// The titles fade through each other with a little motion. As the bar
// collapses, the expanded title fades out where it rests, then the
// collapsed title fades in and drifts up into place. They never show at
// the same time, so titles that differ, for example in how their text
// wraps, never show as a double image. Neither moves faster than the bar:
// the expanded title only moves when the bar's bottom pushes it.

/** Fades out the expanded title. */
internal fun GraphicsLayerScope.fadeExpandedTitle(
    fraction: Float,
) {
    alpha = expandedTitleAlpha(fraction)
}

/** Fades in the collapsed title, it drifts up into place. */
internal fun GraphicsLayerScope.fadeCollapsedTitle(
    fraction: Float,
) {
    val alpha = collapsedTitleAlpha(fraction)
    this.alpha = alpha
    translationY = (1f - alpha) * TitleDrift.toPx()
}

/**
 * The expanded title stays clear until the hand-off, then quickly fades
 * out, so the bar is empty only for a moment.
 */
internal fun expandedTitleAlpha(fraction: Float): Float {
    val t = fadeProgress(fraction, EXPANDED_TITLE_FADE_OUT_START, TITLE_HAND_OFF)
    return 1f - t * t
}

/** The collapsed title quickly fades in after the hand-off, then settles. */
internal fun collapsedTitleAlpha(fraction: Float): Float {
    val t = 1f - fadeProgress(fraction, TITLE_HAND_OFF, COLLAPSED_TITLE_FADE_IN_END)
    return 1f - t * t
}

/** Goes from 0 to 1 as the fraction goes from the [start] to the [end]. */
private fun fadeProgress(fraction: Float, start: Float, end: Float): Float =
    ((fraction - start) / (end - start)).coerceIn(0f, 1f)

// The titles hand off half-way, when the collapsed title's semantics
// take over.
private const val EXPANDED_TITLE_FADE_OUT_START = 0.25f
private const val TITLE_HAND_OFF = 0.5f
private const val COLLAPSED_TITLE_FADE_IN_END = 0.75f

internal val TitleDrift = 8.dp
