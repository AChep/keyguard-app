package com.artemchep.keyguard.ui.scrollbar

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyLayoutScrollScope
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.animation.animateFloatStateAsState
import com.artemchep.keyguard.ui.theme.combineAlpha
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Scrollbar for LazyColumn
 *
 * @param rightSide true -> right,  false -> left
 * @param thickness Thickness of the scrollbar thumb
 * @param padding Padding of the scrollbar
 * @param thumbMinHeight Thumb minimum height proportional to total scrollbar's height (eg: 0.1 -> 10% of total)
 * @param sections Sections of the list, to show the label of the current one while the thumb is dragged
 * @param labelLayer Where to show the label of the sections, by default right above the list
 */
@Composable
fun LazyColumnScrollbar(
    modifier: Modifier = Modifier,
    listState: LazyListState,
    rightSide: Boolean = true,
    thickness: Dp = 6.dp,
    padding: Dp = 4.dp,
    thumbMinHeight: Float = 0.1f,
    thumbColor: Color = LocalContentColor.current
        .combineAlpha(DisabledEmphasisAlpha),
    thumbSelectedColor: Color = MaterialTheme.colorScheme.primary,
    thumbShape: Shape = CircleShape,
    selectionMode: ScrollbarSelectionMode = ScrollbarSelectionMode.default,
    enabled: Boolean = true,
    sections: ScrollbarSections? = null,
    labelLayer: ScrollbarLabelLayerState? = null,
    contentPadding: PaddingValues,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier,
    ) {
        content()

        if (enabled) {
            val ownLabelLayer = remember { ScrollbarLabelLayerState() }
            InternalLazyColumnScrollbar(
                listState = listState,
                rightSide = rightSide,
                thickness = thickness,
                padding = padding,
                thumbMinHeight = thumbMinHeight,
                thumbColor = thumbColor,
                thumbSelectedColor = thumbSelectedColor,
                thumbShape = thumbShape,
                selectionMode = selectionMode,
                sections = sections,
                labelLayer = labelLayer ?: ownLabelLayer,
                contentPadding = contentPadding,
            )
            if (labelLayer == null) {
                ScrollbarLabelLayer(
                    state = ownLabelLayer,
                    modifier = Modifier.matchParentSize(),
                )
            }
        }
    }
}

/**
 * Scrollbar for LazyColumn
 * Use this variation if you want to place the scrollbar independently of the LazyColumn position
 *
 * @param rightSide true -> right,  false -> left
 * @param thickness Thickness of the scrollbar thumb
 * @param padding Padding of the scrollbar
 * @param thumbMinHeight Thumb minimum height proportional to total scrollbar's height (eg: 0.1 -> 10% of total)
 * @param sections Sections of the list, to show the label of the current one while the thumb is dragged
 * @param labelLayer Where to show the label of the sections
 */
@Composable
fun InternalLazyColumnScrollbar(
    listState: LazyListState,
    rightSide: Boolean = true,
    thickness: Dp = 6.dp,
    padding: Dp = 8.dp,
    thumbMinHeight: Float = 0.1f,
    thumbColor: Color,
    thumbSelectedColor: Color,
    thumbShape: Shape = CircleShape,
    selectionMode: ScrollbarSelectionMode = ScrollbarSelectionMode.Thumb,
    sections: ScrollbarSections?,
    labelLayer: ScrollbarLabelLayerState,
    contentPadding: PaddingValues,
) {
    val coroutineScope = rememberCoroutineScope()

    var isSelected by remember { mutableStateOf(false) }

    // The type of the pointer that grabbed the thumb last.
    val pointerTypeState = remember { mutableStateOf(PointerType.Touch) }

    var dragOffset by remember { mutableStateOf(0f) }

    val reverseLayout by remember { derivedStateOf { listState.layoutInfo.reverseLayout } }

    val realFirstVisibleItem by remember {
        derivedStateOf {
            listState.layoutInfo.visibleItemsInfo.firstOrNull {
                it.index == listState.firstVisibleItemIndex
            }
        }
    }

    val isStickyHeaderInAction by remember {
        derivedStateOf {
            val realIndex = realFirstVisibleItem?.index ?: return@derivedStateOf false
            val firstVisibleIndex = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.index
                ?: return@derivedStateOf false
            realIndex != firstVisibleIndex
        }
    }

    fun LazyListItemInfo.fractionHiddenTop() =
        if (size == 0) 0f else -offset.toFloat() / size.toFloat()

    fun LazyListItemInfo.fractionVisibleBottom(viewportEndOffset: Int) =
        if (size == 0) 0f else (viewportEndOffset - offset).toFloat() / size.toFloat()

    val normalizedThumbSizeReal by remember {
        derivedStateOf {
            listState.layoutInfo.let {
                if (it.totalItemsCount == 0) {
                    return@let 0f
                }

                val firstItem = realFirstVisibleItem ?: return@let 0f
                val firstPartial = firstItem.fractionHiddenTop()
                val lastPartial =
                    1f - it.visibleItemsInfo.last().fractionVisibleBottom(it.viewportEndOffset)

                val realSize = it.visibleItemsInfo.size - if (isStickyHeaderInAction) 1 else 0
                val realVisibleSize = realSize.toFloat() - firstPartial - lastPartial
                realVisibleSize / it.totalItemsCount.toFloat()
            }
        }
    }

    val normalizedThumbSizeState = remember {
        derivedStateOf {
            normalizedThumbSizeReal.coerceAtLeast(thumbMinHeight)
        }
    }
    val normalizedThumbSize by normalizedThumbSizeState

    fun offsetCorrection(top: Float): Float {
        val topRealMax = (1f - normalizedThumbSizeReal).coerceIn(0f, 1f)
        if (normalizedThumbSizeReal >= thumbMinHeight) {
            return when {
                reverseLayout -> topRealMax - top
                else -> top
            }
        }

        val topMax = 1f - thumbMinHeight
        return when {
            reverseLayout -> (topRealMax - top) * topMax / topRealMax
            else -> top * topMax / topRealMax
        }
    }

    fun offsetCorrectionInverse(top: Float): Float {
        if (normalizedThumbSizeReal >= thumbMinHeight) {
            return top
        }
        val topRealMax = 1f - normalizedThumbSizeReal
        val topMax = 1f - thumbMinHeight
        return top * topRealMax / topMax
    }

    val normalizedOffsetPosition by remember {
        derivedStateOf {
            listState.layoutInfo.let {
                if (it.totalItemsCount == 0 || it.visibleItemsInfo.isEmpty()) {
                    return@let 0f
                }

                val firstItem = realFirstVisibleItem ?: return@let 0f
                val top = firstItem
                    .run { index.toFloat() + fractionHiddenTop() } / it.totalItemsCount.toFloat()
                offsetCorrection(top)
            }
        }
    }

    fun setDragOffset(value: Float) {
        val maxValue = (1f - normalizedThumbSize).coerceAtLeast(0f)
        dragOffset = value.coerceIn(0f, maxValue)
    }

    fun setScrollOffset(newOffset: Float) {
        setDragOffset(newOffset)
        val totalItemsCount = listState.layoutInfo.totalItemsCount.toFloat()
        val exactIndex = offsetCorrectionInverse(totalItemsCount * dragOffset)
        val index: Int = floor(exactIndex).toInt()
        val remainder: Float = exactIndex - floor(exactIndex)

        coroutineScope.launch {
            // A drag is user input, as is a mouse wheel
            // animation: the drag must not lose to it.
            listState.scroll(MutatePriority.UserInput) {
                val scope = LazyLayoutScrollScope(listState, this)
                scope.snapToItem(index = index, offset = 0)
                val offset = realFirstVisibleItem
                    ?.size
                    ?.let { it.toFloat() * remainder }
                    ?.toInt() ?: 0
                scope.snapToItem(index = index, offset = offset)
            }
        }
    }

    val sectionsState = rememberUpdatedState(sections)
    val sectionLabelState = remember {
        derivedStateOf {
            if (!isSelected) {
                return@derivedStateOf null
            }
            sectionsState.value?.labelAt(listState.firstVisibleItemIndex)
        }
    }

    val isInAction = listState.isScrollInProgress || isSelected
    // Quick scroll needs time to grab the
    // thumb after a fling.
    val hideDelayMillis = if (sections != null) 1500 else 500

    val alphaState = animateFloatAsState(
        targetValue = if (isInAction) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (isInAction) 75 else 500,
            delayMillis = if (isInAction) 0 else hideDelayMillis,
        ),
    )
    val isVisible by remember {
        derivedStateOf { alphaState.value > 0f }
    }

    val startDragImmediately = when (CurrentPlatform) {
        is Platform.Desktop -> true
        is Platform.Mobile -> false
    }
    // A touch grabs a wider area than the thumb.
    val handleWidth = if (sections != null && selectionMode == ScrollbarSelectionMode.Thumb) {
        48.dp
    } else {
        thickness + padding * 2
    }

    BoxWithConstraints(
        Modifier
            .graphicsLayer {
                this.alpha = alphaState.value
                // Same as Modifier.alpha(...): hides the
                // thumb when it slides out of the bounds.
                clip = true
            }
            .fillMaxWidth()
            .padding(contentPadding),
    ) {
        val trackHeight = constraints.maxHeight.toFloat()
        val animatedThumbSizeState = animateFloatStateAsState(normalizedThumbSizeState)

        fun currentDragOffset() = when {
            reverseLayout -> 1f - normalizedOffsetPosition - normalizedThumbSize
            else -> normalizedOffsetPosition
        }

        val draggableState = rememberDraggableState { delta ->
            val displace = if (reverseLayout) -delta else delta // side effect ?
            if (isSelected) {
                setScrollOffset(dragOffset + displace / trackHeight)
            }
        }

        // A draggable takes the touches even while disabled,
        // so a node gets one only when it handles them.
        fun Modifier.thumbDraggable(
            onDragStarted: suspend CoroutineScope.(Offset) -> Unit,
        ) = pointerInput(Unit) {
            // Only looks at the press, the drag
            // handles it.
            awaitEachGesture {
                val down = awaitFirstDown(
                    requireUnconsumed = false,
                    pass = PointerEventPass.Initial,
                )
                pointerTypeState.value = down.type
            }
        }.draggable(
            state = draggableState,
            orientation = Orientation.Vertical,
            startDragImmediately = startDragImmediately,
            onDragStarted = onDragStarted,
            onDragStopped = {
                isSelected = false
            },
        )

        val thumbAlignment = if (rightSide) Alignment.TopEnd else Alignment.TopStart
        Box(
            Modifier
                .align(thumbAlignment)
                .fillMaxHeight()
                .then(
                    if (selectionMode == ScrollbarSelectionMode.Full) {
                        Modifier.thumbDraggable { offset ->
                            if (trackHeight <= 0f) return@thumbDraggable
                            val newOffset = when {
                                reverseLayout -> (trackHeight - offset.y) / trackHeight
                                else -> offset.y / trackHeight
                            }
                            val currentOffset = currentDragOffset()
                            if (newOffset in currentOffset..(currentOffset + normalizedThumbSize)) {
                                setDragOffset(currentOffset)
                            } else {
                                setScrollOffset(newOffset)
                            }
                            isSelected = true
                        }
                    } else {
                        Modifier
                    },
                )
                .graphicsLayer {
                    // Slides out with the fade.
                    val displacement = 14.dp.toPx() * (1f - alphaState.value)
                    translationX = if (rightSide) displacement else -displacement
                },
        ) {
            Box(
                modifier = Modifier
                    .align(thumbAlignment)
                    .graphicsLayer {
                        translationY = trackHeight * normalizedOffsetPosition
                    }
                    .width(handleWidth)
                    .fillMaxHeight { animatedThumbSizeState.value }
                    .then(
                        // Only a visible thumb takes the touches, the
                        // rest of the track leaves them to the list.
                        if (selectionMode == ScrollbarSelectionMode.Thumb && isVisible) {
                            Modifier.thumbDraggable {
                                setDragOffset(currentDragOffset())
                                isSelected = true
                            }
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = thumbAlignment,
            ) {
                Box(
                    modifier = Modifier
                        .padding(horizontal = padding)
                        .width(thickness)
                        .fillMaxHeight()
                        .clip(thumbShape)
                        .background(if (isSelected) thumbSelectedColor else thumbColor),
                )
            }
        }

        // The label is in a layer of its own, so a screen
        // can show it above what covers the list.
        if (sections != null) {
            val labelSidePadding = thickness + padding + 8.dp
            val label = remember(contentPadding, rightSide, labelSidePadding) {
                val content: @Composable () -> Unit = {
                    ScrollbarSectionLabel(
                        labelState = sectionLabelState,
                        pointerTypeState = pointerTypeState,
                        contentPadding = contentPadding,
                        rightSide = rightSide,
                        sidePadding = labelSidePadding,
                        thumbCenter = {
                            normalizedOffsetPosition + animatedThumbSizeState.value / 2f
                        },
                    )
                }
                content
            }
            DisposableEffect(labelLayer, label) {
                labelLayer.content = label
                onDispose {
                    labelLayer.content = null
                }
            }
        }
    }
}

/**
 * Same as [fillMaxHeight], but reads the fraction
 * in the layout phase.
 */
private fun Modifier.fillMaxHeight(
    fraction: () -> Float,
) = layout { measurable, constraints ->
    val placeable = if (constraints.hasBoundedHeight) {
        val height = (constraints.maxHeight * fraction())
            .roundToInt()
            .coerceIn(constraints.minHeight, constraints.maxHeight)
        measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
    } else {
        measurable.measure(constraints)
    }
    layout(placeable.width, placeable.height) {
        placeable.placeRelative(0, 0)
    }
}
