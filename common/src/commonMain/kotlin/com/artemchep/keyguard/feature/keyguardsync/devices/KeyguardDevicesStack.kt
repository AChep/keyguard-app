package com.artemchep.keyguard.feature.keyguardsync.devices

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.keyguard.pairing.keyguardPlatformIcon
import kotlin.math.min

private val StackAvatarSize = 28.dp

private val StackIconSize = 16.dp

/** How far each avatar sits from the one before it: they overlap. */
private val StackStep = 18.dp

/** The gap each avatar, and the status dot, cuts out of what is under it. */
private val StackRingWidth = 2.dp

private const val STACK_MAX_AVATARS = 3

/**
 * The devices of a group as a stack of small avatars, each the icon of a device's
 * platform, see [keyguardPlatformIcon], for the leading slot of a row; see
 * [KeyguardAvatarStack].
 */
@Composable
internal fun KeyguardDevicesStack(
    platforms: List<String>,
    connected: Boolean,
    modifier: Modifier = Modifier,
) {
    val containerColor = MaterialTheme.colorScheme.secondaryContainer
    val contentColor = MaterialTheme.colorScheme.onSecondaryContainer
    KeyguardAvatarStack(
        modifier = modifier,
        count = platforms.size,
        connected = connected,
        avatarColor = { containerColor },
    ) { index ->
        Icon(
            modifier = Modifier
                .size(StackIconSize),
            imageVector = keyguardPlatformIcon(platforms[index]),
            contentDescription = null,
            tint = contentColor,
        )
    }
}

/**
 * [count] things, such as devices or people, as a stack of small avatars for the leading slot
 * of a row: each the [avatar] at its index, on its [avatarColor]. It shows up to
 * [STACK_MAX_AVATARS] avatars; where there are more, the last one counts the rest. A status dot
 * shows while one of them is [connected]. Each avatar, and the dot, cuts a ring out of what is
 * under it, so the stack reads on any background. Screen readers skip the stack: the row says
 * the same.
 */
@Composable
internal fun KeyguardAvatarStack(
    count: Int,
    connected: Boolean,
    avatarColor: (Int) -> Color,
    modifier: Modifier = Modifier,
    avatar: @Composable BoxScope.(Int) -> Unit,
) {
    val shown = if (count > STACK_MAX_AVATARS) STACK_MAX_AVATARS - 1 else count
    val overflow = count - shown
    Box(
        modifier = modifier
            // A ring clears what is under it in this layer only,
            // not the row behind the stack.
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
            }
            .clearAndSetSemantics { },
    ) {
        repeat(shown) { index ->
            KeyguardDevicesStackAvatar(
                index = index,
                color = avatarColor(index),
            ) {
                avatar(index)
            }
        }
        if (overflow > 0) {
            KeyguardDevicesStackAvatar(
                index = shown,
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Text(
                    // A count, as on a badge.
                    text = "+$overflow",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                )
            }
        }
        if (connected) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .stackRing(),
            ) {
                KeyguardStatusDot(
                    color = KeyguardDevicesState.Health.OK.color(),
                )
            }
        }
    }
}

/** The width of a [KeyguardAvatarStack] of [count] things: its avatars, each a step past the one before. */
internal fun keyguardAvatarStackWidth(count: Int): Dp {
    val shown = min(count, STACK_MAX_AVATARS)
    return if (shown > 0) StackAvatarSize + StackStep * (shown - 1) else 0.dp
}

/** The avatar at [index] of the stack: on top of the ones before it. */
@Composable
private fun KeyguardDevicesStackAvatar(
    index: Int,
    color: Color,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = Modifier
            .padding(start = StackStep * index)
            .size(StackAvatarSize)
            .stackRing()
            .background(color, CircleShape),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

/** Clears a ring around this circle out of what was drawn under it. */
private fun Modifier.stackRing(): Modifier = drawBehind {
    drawCircle(
        color = Color.Black,
        radius = size.minDimension / 2f + StackRingWidth.toPx(),
        blendMode = BlendMode.Clear,
    )
}
