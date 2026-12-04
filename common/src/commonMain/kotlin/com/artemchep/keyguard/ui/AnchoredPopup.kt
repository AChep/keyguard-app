package com.artemchep.keyguard.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalAbsoluteTonalElevation
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.artemchep.keyguard.platform.LocalAnimationFactor
import com.artemchep.keyguard.ui.surface.LocalSurfaceColor
import com.artemchep.keyguard.ui.surface.LocalSurfaceElevation
import com.artemchep.keyguard.ui.surface.color
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// The popover grows from this scale while it fades in.
private const val ENTER_SCALE = 0.92f

private const val MAX_WIDTH_FRACTION = 0.9f

// Critically damped, so nothing overshoots: opening settles in about
// 150 ms, closing in about 80 ms.
private val OpenSpec = spring<Float>(dampingRatio = 1f, stiffness = 1400f)
private val CloseSpec = spring<Float>(dampingRatio = 1f, stiffness = 3800f)

private val PopoverShape = RoundedCornerShape(28.dp)
private val PopupMargin = 8.dp
private val PopupShadowElevation = 6.dp
private val PopupTonalElevation = 16.dp

/**
 * A popover next to the [anchor], the bounds of the control that opened it in
 * window coordinates. It fades in while it grows a little from the side of the
 * anchor. It keeps the window visible: a click outside, Escape or Back closes
 * it. Without an anchor it is centered.
 */
@Composable
fun AnchoredPopup(
    anchor: IntRect?,
    onDismissRequest: () -> Unit,
    maxWidth: Dp = 400.dp,
    content: @Composable () -> Unit,
) {
    val animate = LocalAnimationFactor > 0f
    val progress = remember {
        Animatable(if (animate) 0f else 1f)
    }

    val scope = rememberCoroutineScope()
    val updatedOnDismissRequest by rememberUpdatedState(onDismissRequest)
    var closing by remember { mutableStateOf(false) }
    val dismiss: () -> Unit = {
        if (!closing) {
            closing = true
            scope.launch {
                if (animate) {
                    progress.animateTo(0f, CloseSpec)
                }
                updatedOnDismissRequest()
            }
        }
    }

    DialogContentPopup(
        popupPositionProvider = WindowPopupPositionProvider,
        onDismissRequest = dismiss,
        properties = PopupProperties(
            focusable = !closing,
            dismissOnBackPress = !closing,
        ),
    ) {
        AccessibilityDataProtectionEffect()
        LaunchedEffect(Unit) {
            // The first frame composes and lays out the content, which takes
            // a while. Starting after it keeps the animation from skipping.
            withFrameNanos { }
            if (!closing) {
                progress.animateTo(1f, OpenSpec)
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize(),
        ) {
            // Catches the clicks outside of the popover. It is a sibling of the
            // popover, so the clicks on the popover never reach it.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(onPress = { dismiss() })
                    },
            )
            PopoverLayout(
                anchor = anchor,
                progress = { progress.value },
                maxWidth = maxWidth,
                content = content,
            )
        }
    }
}

/**
 * Places the popover next to the [anchor]. The [progress] goes to the
 * popover's layer only, so the animation never lays it out again.
 */
@Composable
private fun PopoverLayout(
    anchor: IntRect?,
    progress: () -> Float,
    maxWidth: Dp,
    content: @Composable () -> Unit,
) {
    Layout(
        modifier = Modifier
            .fillMaxSize(),
        content = {
            PopoverContainer(
                content = content,
            )
        },
    ) { measurables, constraints ->
        val margin = PopupMargin.roundToPx()
        val windowSize = IntSize(constraints.maxWidth, constraints.maxHeight)
        val placeable = measurables
            .single()
            .measure(
                Constraints(
                    maxWidth = min(
                        maxWidth.roundToPx(),
                        (windowSize.width * MAX_WIDTH_FRACTION).roundToInt(),
                    ),
                    maxHeight = max(0, windowSize.height - margin * 2),
                ),
            )
        val bounds = calculatePopoverBounds(
            anchor = anchor,
            popupSize = IntSize(placeable.width, placeable.height),
            windowSize = windowSize,
            layoutDirection = layoutDirection,
            margin = margin,
        )
        val origin = calculateTransformOrigin(
            anchor = anchor,
            bounds = bounds,
        )
        val shadowElevationPx = PopupShadowElevation.toPx()
        layout(windowSize.width, windowSize.height) {
            placeable.placeWithLayer(
                x = bounds.left,
                y = bounds.top,
            ) {
                val p = progress()
                val scale = lerp(ENTER_SCALE, 1f, p)
                alpha = p.coerceIn(0f, 1f)
                scaleX = scale
                scaleY = scale
                transformOrigin = origin
                shape = PopoverShape
                clip = true
                shadowElevation = shadowElevationPx
            }
        }
    }
}

@Composable
private fun PopoverContainer(
    content: @Composable () -> Unit,
) {
    val containerColor = PopupSurfaceElevation.color
    Box(
        modifier = Modifier
            .background(containerColor)
            // Claims the clicks, so they do not dismiss the popover.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent()
                }
            },
    ) {
        CompositionLocalProvider(
            LocalContentColor provides MaterialTheme.colorScheme.onSurface,
            LocalAbsoluteTonalElevation provides PopupTonalElevation,
            LocalSurfaceElevation provides PopupSurfaceElevation,
            LocalSurfaceColor provides containerColor,
        ) {
            content()
        }
    }
}

/** The point of the popover that is closest to the center of the [anchor]. */
private fun calculateTransformOrigin(
    anchor: IntRect?,
    bounds: IntRect,
): TransformOrigin {
    if (anchor == null || bounds.width == 0 || bounds.height == 0) {
        return TransformOrigin.Center
    }
    val center = anchor.center
    return TransformOrigin(
        pivotFractionX = ((center.x - bounds.left).toFloat() / bounds.width).coerceIn(0f, 1f),
        pivotFractionY = ((center.y - bounds.top).toFloat() / bounds.height).coerceIn(0f, 1f),
    )
}

/**
 * Places the popover after the [anchor] in the reading direction, with their
 * bottom edges aligned, like a popover out of a navigation rail. If it does not
 * fit there, the popover goes below the anchor, or above it.
 */
private fun calculatePopoverBounds(
    anchor: IntRect?,
    popupSize: IntSize,
    windowSize: IntSize,
    layoutDirection: LayoutDirection,
    margin: Int,
): IntRect {
    val w = popupSize.width
    val h = popupSize.height
    val position = if (anchor == null) {
        IntOffset(
            x = (windowSize.width - w) / 2,
            y = (windowSize.height - h) / 2,
        )
    } else {
        val maxX = (windowSize.width - w - margin).coerceAtLeast(margin)
        val maxY = (windowSize.height - h - margin).coerceAtLeast(margin)
        val ltr = layoutDirection == LayoutDirection.Ltr
        val sideX = if (ltr) anchor.right + margin else anchor.left - margin - w
        val fitsSide = if (ltr) sideX + w <= windowSize.width - margin else sideX >= margin
        if (fitsSide) {
            IntOffset(
                x = sideX,
                y = (anchor.bottom - h).coerceIn(margin, maxY),
            )
        } else {
            val x = (if (ltr) anchor.right - w else anchor.left).coerceIn(margin, maxX)
            val below = anchor.bottom + margin
            val y = if (below + h <= windowSize.height - margin) {
                below
            } else {
                (anchor.top - margin - h).coerceIn(margin, maxY)
            }
            IntOffset(x, y)
        }
    }
    return IntRect(position, popupSize)
}

/** Places the popup over the whole window; the popover positions itself. */
private object WindowPopupPositionProvider : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = IntOffset.Zero
}
