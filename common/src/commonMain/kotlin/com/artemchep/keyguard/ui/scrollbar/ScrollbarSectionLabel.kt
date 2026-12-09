package com.artemchep.keyguard.ui.scrollbar

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.textResource
import kotlin.math.roundToInt

private const val LABEL_ANIMATION_MILLIS = 150

private const val LABEL_INITIAL_SCALE = 0.6f

/**
 * A layer for the section label of a [LazyColumnScrollbar], so a screen
 * can show it above what covers its list, such as a floating action
 * button. The layer takes no touches.
 */
@Stable
class ScrollbarLabelLayerState {
    internal var content by mutableStateOf<(@Composable () -> Unit)?>(null)
}

/**
 * Shows the label of a scrollbar that draws into the [state].
 * Its bounds must match the bounds of the scrollbar.
 */
@Composable
fun ScrollbarLabelLayer(
    state: ScrollbarLabelLayerState,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier,
    ) {
        state.content?.invoke()
    }
}

/**
 * Shows the label of the [labelState] next to the thumb of the
 * scrollbar, while the label is not `null`. Ticks on each change
 * of the label.
 *
 * @param contentPadding the padding of the scrollbar track
 * @param rightSide `true` if the thumb is at the end side
 * @param sidePadding the space between the bubble and the side
 * of the track
 * @param thumbCenter the center of the thumb, as a fraction of
 * the track height
 */
@Composable
internal fun ScrollbarSectionLabel(
    labelState: State<TextHolder?>,
    contentPadding: PaddingValues,
    rightSide: Boolean,
    sidePadding: Dp,
    thumbCenter: () -> Float,
) {
    val hapticFeedback = LocalHapticFeedback.current
    LaunchedEffect(labelState, hapticFeedback) {
        snapshotFlow { labelState.value }
            .collect { label ->
                if (label != null) {
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                }
            }
    }

    val visible by remember(labelState) {
        derivedStateOf { labelState.value != null }
    }
    // Keeps the last label on screen while the bubble hides.
    val lastLabel = remember { LastLabel() }

    // The bubble grows out of the thumb.
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val pivotFractionX = if (rightSide != rtl) 1f else 0f
    val transformOrigin = TransformOrigin(pivotFractionX, pivotFractionY = 0.5f)
    val enter = remember(transformOrigin) { labelEnterTransition(transformOrigin) }
    val exit = remember(transformOrigin) { labelExitTransition(transformOrigin) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        AnimatedVisibility(
            modifier = Modifier
                .align(if (rightSide) Alignment.TopEnd else Alignment.TopStart)
                .padding(
                    start = if (rightSide) 0.dp else sidePadding,
                    end = if (rightSide) sidePadding else 0.dp,
                )
                .layout { measurable, constraints ->
                    // Spans the track, the bubble sits next to the thumb.
                    val trackHeight = constraints.maxHeight
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, trackHeight) {
                        val maxY = (trackHeight - placeable.height).coerceAtLeast(0)
                        val y = (trackHeight * thumbCenter() - placeable.height / 2f)
                            .roundToInt()
                            .coerceIn(0, maxY)
                        placeable.placeRelative(0, y)
                    }
                },
            visible = visible,
            enter = enter,
            exit = exit,
        ) {
            // Only the text changes with the section.
            val label = labelState.value
            if (label != null) {
                lastLabel.value = label
            }
            val shownLabel = lastLabel.value
            if (shownLabel != null) {
                ScrollbarSectionLabelBubble(
                    text = textResource(shownLabel),
                )
            }
        }
    }
}

private fun labelEnterTransition(
    transformOrigin: TransformOrigin,
) = fadeIn(tween(LABEL_ANIMATION_MILLIS)) +
        scaleIn(
            animationSpec = tween(LABEL_ANIMATION_MILLIS),
            initialScale = LABEL_INITIAL_SCALE,
            transformOrigin = transformOrigin,
        )

private fun labelExitTransition(
    transformOrigin: TransformOrigin,
) = fadeOut(tween(LABEL_ANIMATION_MILLIS)) +
        scaleOut(
            animationSpec = tween(LABEL_ANIMATION_MILLIS),
            targetScale = LABEL_INITIAL_SCALE,
            transformOrigin = transformOrigin,
        )

private class LastLabel {
    var value: TextHolder? = null
}

@Composable
private fun ScrollbarSectionLabelBubble(
    text: String,
) {
    // Not a Surface: that would take the touches
    // from the list while the bubble hides.
    Box(
        modifier = Modifier
            .defaultMinSize(
                minWidth = 56.dp,
                minHeight = 56.dp,
            )
            .widthIn(max = 240.dp)
            .shadow(2.dp, CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer, CircleShape)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        // A letter reads best large, a date
        // has to fit next to the thumb.
        val style = if (text.length <= 2) {
            MaterialTheme.typography.headlineSmall
        } else {
            MaterialTheme.typography.titleMedium
        }
        Text(
            text = text,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            style = style,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
