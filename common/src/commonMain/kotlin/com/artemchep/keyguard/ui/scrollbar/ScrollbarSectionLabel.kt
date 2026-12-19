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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.textResource
import kotlin.math.roundToInt
import kotlin.math.sqrt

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
 * of the label. For a touch, the label is above the thumb,
 * so the finger on the thumb does not cover it.
 *
 * @param pointerTypeState the type of the pointer that drags
 * the thumb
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
    pointerTypeState: State<PointerType>,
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

    // A cursor does not cover the label, so
    // it can sit right next to the thumb.
    val mouse = pointerTypeState.value == PointerType.Mouse

    // The bubble grows out of its tip, which
    // points at the thumb.
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val pivotFractionX = if (rightSide != rtl) 1f else 0f
    val pivotFractionY = if (mouse) 0.5f else 1f
    val transformOrigin = TransformOrigin(pivotFractionX, pivotFractionY)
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
                .alignTipWithThumb(
                    tipFractionY = pivotFractionY,
                    thumbCenter = thumbCenter,
                ),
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
                    rightSide = rightSide,
                    mouse = mouse,
                )
            }
        }
    }
}

/**
 * Spans the track, and places the bubble so that
 * its tip meets the center of the thumb.
 */
private fun Modifier.alignTipWithThumb(
    tipFractionY: Float,
    thumbCenter: () -> Float,
) = layout { measurable, constraints ->
    val trackHeight = constraints.maxHeight
    val placeable = measurable.measure(constraints)
    layout(placeable.width, trackHeight) {
        val maxY = (trackHeight - placeable.height).coerceAtLeast(0)
        val tipY = placeable.height * tipFractionY
        val y = (trackHeight * thumbCenter() - tipY)
            .roundToInt()
            .coerceIn(0, maxY)
        placeable.placeRelative(0, y)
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

/**
 * A round bubble with one sharp corner, the one
 * that points at the thumb.
 */
private val bubbleEndShape = RoundedCornerShape(
    topStartPercent = 50,
    topEndPercent = 50,
    bottomEndPercent = 0,
    bottomStartPercent = 50,
)

private val bubbleStartShape = RoundedCornerShape(
    topStartPercent = 50,
    topEndPercent = 50,
    bottomEndPercent = 50,
    bottomStartPercent = 0,
)

/**
 * A pill with a sharp tip in the middle of its end side, or
 * of its start side. It is the shape of the [bubbleEndShape],
 * turned so that the tip points to the side.
 */
private class SideTipShape(
    private val tipAtEnd: Boolean,
) : Shape {
    companion object {
        /**
         * The width that the tip of a shape of
         * the given height adds to its round part.
         */
        fun tipWidth(height: Float) = height / 2f * (sqrt(2f) - 1f)
    }

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        // The centers of the round ends, with the tip on the right.
        val r = size.height / 2f
        val start = Offset(r, r)
        val end = Offset(
            x = (size.width - r - tipWidth(size.height)).coerceAtLeast(r),
            y = r,
        )
        val path = Path().apply {
            // Each arc joins the previous point with a line.
            moveTo(end.x + r * sqrt(2f), r)
            arcTo(Rect(end, r), 45f, 45f, false)
            arcTo(Rect(start, r), 90f, 180f, false)
            arcTo(Rect(end, r), 270f, 45f, false)
            close()
        }
        val tipRight = tipAtEnd == (layoutDirection == LayoutDirection.Ltr)
        if (!tipRight) {
            val mirror = Matrix().apply {
                values[Matrix.ScaleX] = -1f
                values[Matrix.TranslateX] = size.width
            }
            path.transform(mirror)
        }
        return Outline.Generic(path)
    }
}

private val bubbleEndSideTipShape = SideTipShape(tipAtEnd = true)

private val bubbleStartSideTipShape = SideTipShape(tipAtEnd = false)

@Composable
private fun ScrollbarSectionLabelBubble(
    text: String,
    rightSide: Boolean,
    mouse: Boolean,
) {
    val shape = when {
        mouse && rightSide -> bubbleEndSideTipShape
        mouse -> bubbleStartSideTipShape
        rightSide -> bubbleEndShape
        else -> bubbleStartShape
    }
    // A letter reads best large, a date
    // has to fit next to the thumb.
    val short = text.length <= 2
    val size = if (short) 88.dp else 56.dp
    // The tip of the side shape sticks out, the
    // text stays in the middle of the round part.
    val tipWidth = if (mouse) Dp(SideTipShape.tipWidth(size.value)) else 0.dp
    // Not a Surface: that would take the touches
    // from the list while the bubble hides.
    Box(
        modifier = Modifier
            .shadow(2.dp, shape)
            .background(MaterialTheme.colorScheme.primary, shape)
            .padding(
                start = if (rightSide) 0.dp else tipWidth,
                end = if (rightSide) tipWidth else 0.dp,
            )
            .defaultMinSize(
                minWidth = size,
                minHeight = size,
            )
            .widthIn(max = 260.dp)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        val style = if (short) {
            MaterialTheme.typography.displayMedium
        } else {
            MaterialTheme.typography.titleLarge
        }
        Text(
            text = text,
            color = MaterialTheme.colorScheme.onPrimary,
            style = style,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
