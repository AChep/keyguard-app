package com.artemchep.keyguard.feature.sync

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.artemchep.keyguard.common.model.DSyncStatus
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.platform.LocalAnimationFactor
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.SyncStatusMark
import com.artemchep.keyguard.ui.theme.combineAlpha
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// How long the pill says "Up to date" before it goes away.
private const val PILL_LINGER_MS = 1800L
private const val INVITATION_HINT_MS = 5000L

// The content shows over the second half of the growth, and goes away
// over the first half of the shrinking.
private const val CONTENT_START = 0.45f
private const val CONTENT_LENGTH = 0.45f

// The dot fades in, and out, over this part of the growth.
private const val DOT_FADE_LENGTH = 0.15f

private const val CONTENT_ENTER_SCALE = 0.8f

private const val TEXT_FADE_OUT_MS = 90
private const val TEXT_FADE_IN_MS = 150

// Turns the overshoot of the growth into a little swell.
private const val OVERSHOOT_SCALE = 0.5f

// Bouncy, like the Dynamic Island: it overshoots by about 7 %.
private val GrowSpec = spring<Float>(dampingRatio = 0.65f, stiffness = 380f)

// Quicker, and with almost no bounce.
private val ShrinkSpec = spring<Float>(dampingRatio = 0.9f, stiffness = 600f)

private val ResizeSpec = spring(
    dampingRatio = 0.7f,
    stiffness = Spring.StiffnessMediumLow,
    visibilityThreshold = IntSize.VisibilityThreshold,
)

// The island grows from, and shrinks to, its top center.
private val IslandOrigin = TransformOrigin(pivotFractionX = 0.5f, pivotFractionY = 0f)

private val IslandDotSize = 12.dp
private val IslandShadowElevation = 6.dp
private val ContentBlurRadius = 6.dp

/**
 * The pill at the top of the screen, over the content. It shows while a sync
 * runs or fails, and says "Up to date" for a moment after a sync. It comes and
 * goes like the Dynamic Island: it grows out of a dot with a bounce, then its
 * content comes into focus; it leaves the other way round. Opens the popup as
 * a bottom sheet.
 */
@Composable
fun SyncStatusPill(
    status: DSyncStatus,
    modifier: Modifier = Modifier,
    hasPendingInvitations: Boolean = false,
) {
    val active = status.state != DSyncStatus.State.UP_TO_DATE && status.state != DSyncStatus.State.CHECKING
    val lingering = rememberLingering(active)
    val invitation = rememberInvitationHint(hasPendingInvitations, active)
    AnimatedVisibility(
        modifier = modifier,
        visible = active || lingering || invitation,
        enter = EnterTransition.None,
        exit = ExitTransition.None,
    ) {
        val motionEnabled = LocalAnimationFactor > 0f
        // Part of the transition, so the pill stays until it has shrunk.
        val growth = transition.animateFloat(
            transitionSpec = {
                islandSpec(
                    motionEnabled = motionEnabled,
                    growing = targetState == EnterExitState.Visible,
                )
            },
            label = "SyncStatusIsland",
        ) { state ->
            if (state == EnterExitState.Visible) 1f else 0f
        }
        SyncStatusIsland(
            status = status,
            invitation = invitation,
            growth = { growth.value },
        )
    }
}

/** Announce a pending inbox once, waiting for any active sync or problem to clear. */
@Composable
private fun rememberInvitationHint(pending: Boolean, active: Boolean): Boolean {
    var shown by remember(pending) { mutableStateOf(false) }
    if (!pending || active || shown) return false
    val timeout = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        originalTimeoutMillis = INVITATION_HINT_MS,
        containsIcons = true,
        containsText = true,
        containsControls = true,
    ) ?: INVITATION_HINT_MS
    LaunchedEffect(timeout) {
        delay(timeout)
        shown = true
    }
    return true
}

private fun islandSpec(
    motionEnabled: Boolean,
    growing: Boolean,
): FiniteAnimationSpec<Float> = when {
    !motionEnabled -> snap()
    growing -> GrowSpec
    else -> ShrinkSpec
}

/** `true` for a moment after [active] turns off, so the pill can say the sync is done. */
@Composable
private fun rememberLingering(
    active: Boolean,
): Boolean {
    var lingering by remember { mutableStateOf(false) }
    val previousActive = remember { mutableStateOf(active) }
    LaunchedEffect(active) {
        val wasActive = previousActive.value
        previousActive.value = active
        if (wasActive && !active) {
            lingering = true
            try {
                delay(PILL_LINGER_MS)
            } finally {
                lingering = false
            }
        }
    }
    return lingering
}

/**
 * The container grows from a dot at its top center to its full size, and
 * the content fades in and comes into focus once there is room for it. The
 * [growth] goes to the layers only, so the animation never lays it out again.
 */
@Composable
private fun SyncStatusIsland(
    status: DSyncStatus,
    invitation: Boolean,
    growth: () -> Float,
    modifier: Modifier = Modifier,
) {
    val updatedController by rememberUpdatedState(LocalNavigationController.current)
    val anchorState = remember { mutableStateOf<IntRect?>(null) }
    val containerColor = MaterialTheme.colorScheme.surfaceContainerHighest
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .padding(top = 8.dp)
            .captureAnchor(anchorState)
            .graphicsLayer {
                island(
                    growth = growth(),
                    dotSize = IslandDotSize.toPx(),
                    shadowElevation = IslandShadowElevation.toPx(),
                )
            }
            .background(containerColor)
            .clickable {
                openSyncStatus(
                    controller = updatedController,
                    presentation = SyncStatusRoute.Presentation.SHEET,
                    anchor = anchorState.value,
                )
            },
    ) {
        CompositionLocalProvider(
            LocalContentColor provides MaterialTheme.colorScheme.onSurface,
        ) {
            SyncStatusIslandContent(
                modifier = Modifier
                    .graphicsLayer {
                        islandContent(
                            growth = growth(),
                            blurRadius = ContentBlurRadius.toPx(),
                        )
                    },
                status = status,
                invitation = invitation,
            )
        }
    }
}

private fun GraphicsLayerScope.island(
    growth: Float,
    dotSize: Float,
    shadowElevation: Float,
) {
    val fraction = growth.coerceIn(0f, 1f)
    shape = IslandShape(
        fraction = fraction,
        dotSize = dotSize,
    )
    clip = true
    this.shadowElevation = shadowElevation * fraction
    alpha = (growth / DOT_FADE_LENGTH).coerceIn(0f, 1f)
    // The shape can not grow past the bounds, so the
    // overshoot swells the whole island instead.
    val swell = 1f + (growth - 1f).coerceAtLeast(0f) * OVERSHOOT_SCALE
    scaleX = swell
    scaleY = swell
    transformOrigin = IslandOrigin
}

private fun GraphicsLayerScope.islandContent(
    growth: Float,
    blurRadius: Float,
) {
    val fraction = ((growth - CONTENT_START) / CONTENT_LENGTH).coerceIn(0f, 1f)
    alpha = fraction
    val scale = lerp(CONTENT_ENTER_SCALE, 1f, fraction)
    scaleX = scale
    scaleY = scale
    val radius = blurRadius * (1f - fraction)
    renderEffect = if (radius >= 1f) {
        BlurEffect(radius, radius, TileMode.Decal)
    } else {
        null
    }
}

/**
 * A capsule that grows from a dot at the top center of the bounds, when the
 * [fraction] is `0`, to the whole bounds, when it is `1`.
 */
private class IslandShape(
    private val fraction: Float,
    private val dotSize: Float,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val dot = minOf(dotSize, size.width, size.height)
        val width = lerp(dot, size.width, fraction)
        val height = lerp(dot, size.height, fraction)
        val left = (size.width - width) / 2f
        return Outline.Rounded(
            RoundRect(
                left = left,
                top = 0f,
                right = left + width,
                bottom = height,
                cornerRadius = CornerRadius(height / 2f),
            ),
        )
    }
}

@Composable
private fun SyncStatusIslandContent(
    status: DSyncStatus,
    invitation: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .padding(
                start = 10.dp,
                end = 12.dp,
                top = 8.dp,
                bottom = 8.dp,
            ),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (invitation) {
            Icon(Icons.Outlined.MarkEmailUnread, contentDescription = null, modifier = Modifier.size(20.dp))
        } else {
            SyncStatusMark(
                status = status.state,
                size = 20.dp,
            )
        }
        val title = when {
            invitation -> stringResource(Res.string.linked_vault_title)
            status.state == DSyncStatus.State.FAILED -> pluralStringResource(
                Res.plurals.syncstatus_problems_plural,
                status.problemCount,
                status.problemCount,
            )
            else -> syncStatusShortTitle(status.state)
        }
        // The island bounces to the size of the new text, like it does
        // when the Dynamic Island switches between activities.
        AnimatedContent(
            modifier = Modifier.weight(1f, fill = false),
            targetState = title,
            transitionSpec = {
                // The old text goes before the new one comes, so
                // they never overlap.
                val enter = fadeIn(tween(TEXT_FADE_IN_MS, delayMillis = TEXT_FADE_OUT_MS))
                val exit = fadeOut(tween(TEXT_FADE_OUT_MS))
                enter togetherWith exit using SizeTransform(clip = false) { _, _ ->
                    ResizeSpec
                }
            },
            label = "SyncStatusIslandTitle",
        ) { text ->
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                maxLines = if (invitation) 2 else 1,
            )
        }
        Icon(
            modifier = Modifier
                .size(18.dp),
            imageVector = Icons.Outlined.ExpandMore,
            contentDescription = null,
            tint = LocalContentColor.current
                .combineAlpha(DisabledEmphasisAlpha),
        )
    }
}
