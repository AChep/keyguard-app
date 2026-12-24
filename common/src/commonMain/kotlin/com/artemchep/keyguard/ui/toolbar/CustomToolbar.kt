package com.artemchep.keyguard.ui.toolbar

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onGloballyPositioned
import com.artemchep.keyguard.ui.toolbar.util.ToolbarColors
import com.artemchep.keyguard.ui.toolbar.util.settleAppBar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomToolbar(
    modifier: Modifier = Modifier,
    scrollBehavior: TopAppBarScrollBehavior?,
    content: @Composable () -> Unit,
) {
    val containerColor = ToolbarColors.containerColor()
    val scrolledContainerColor = ToolbarColors.scrolledContainerColor(containerColor)
    val windowInsets = TopAppBarDefaults.windowInsets

    // Obtain the container color from the TopAppBarColors using the `overlapFraction`. This
    // ensures that the colors will adjust whether the app bar behavior is pinned or scrolled.
    // This may potentially animate or interpolate a transition between the container-color and the
    // container's scrolled-color according to the app bar's scroll state.
    val fraction by remember(scrollBehavior) {
        derivedStateOf {
            val colorTransitionFraction = scrollBehavior?.state?.overlappedFraction ?: 0f
            if (colorTransitionFraction > 0.01f) 1f else 0f
        }
    }
    val appBarContainerColor by animateColorAsState(
        targetValue = lerp(
            containerColor,
            scrolledContainerColor,
            FastOutLinearInEasing.transform(fraction),
        ),
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
    )

    // Set up support for resizing the top app bar when vertically dragging the bar itself.
    val appBarDragModifier = if (scrollBehavior != null && !scrollBehavior.isPinned) {
        Modifier.draggable(
            orientation = Orientation.Vertical,
            state = rememberDraggableState { delta ->
                scrollBehavior.state.heightOffset += delta
            },
            onDragStopped = { velocity ->
                settleAppBar(
                    scrollBehavior.state,
                    velocity,
                    scrollBehavior.flingAnimationSpec,
                    scrollBehavior.snapAnimationSpec,
                )
            },
        )
    } else {
        Modifier
    }

    // Compose a Surface with a TopAppBarLayout content.
    // The surface's background color is animated as specified above.
    Surface(modifier = modifier.then(appBarDragModifier), color = appBarContainerColor) {
        Box(
            modifier = Modifier
                .windowInsetsPadding(windowInsets)
                // clip after padding so we don't know the title over the inset area
                .clipToBounds()
                .onGloballyPositioned { coordinates ->
                    // Sets the app bar's height offset to collapse the entire bar's height when content is
                    // scrolled.
                    val heightOffsetLimit = -coordinates.size.height.toFloat()
                    if (scrollBehavior?.state?.heightOffsetLimit != heightOffsetLimit) {
                        scrollBehavior?.state?.heightOffsetLimit = heightOffsetLimit
                    }
                },
        ) {
            content()
        }
    }
}
