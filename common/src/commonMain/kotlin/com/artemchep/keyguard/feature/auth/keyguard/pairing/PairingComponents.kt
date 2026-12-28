package com.artemchep.keyguard.feature.auth.keyguard.pairing

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.LaptopMac
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PhoneIphone
import androidx.compose.material.icons.outlined.Watch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.platform.LocalAnimationFactor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlin.math.min
import kotlin.math.roundToInt

// Shared geometry, motion and icons for pairing and linked devices.

private val MaxHalfDistance = 112.dp
private const val HALF_DISTANCE_RATIO = 0.27f

/** Keep the devices in place as the pairing stage gives way to the first linked peer. */
internal fun Density.pairHalfDistancePx(width: Int): Float = min(width * HALF_DISTANCE_RATIO, MaxHalfDistance.toPx())

/** `true` if the app may animate; it may not while the system turned animations off. */
@Composable
internal fun rememberMotionEnabled(): Boolean = LocalAnimationFactor > 0f

/**
 * Returns a clock that goes from 0 to 1 every [durationMillis], over and over; it stays
 * at 0 while the app may not animate.
 */
@Composable
internal fun rememberLoop(
    durationMillis: Int,
    enabled: Boolean = rememberMotionEnabled(),
): State<Float> {
    if (!enabled) {
        return remember { mutableFloatStateOf(0f) }
    }
    val transition = rememberInfiniteTransition(label = "loop")
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "loop",
    )
}

/**
 * Returns a clock like [rememberLoop] that goes on only while [running], and stops where it is:
 * what it turns does not jump back, and turns on from there the next time, see [turn].
 */
@Composable
internal fun rememberTurn(
    durationMillis: Int,
    running: Boolean,
): State<Float> {
    val turn = remember { Animatable(0f) }
    LaunchedEffect(running) {
        if (running) turn.turn(durationMillis)
    }
    return turn.asState()
}

/**
 * Turns this clock from where it is to 1, then on from 0, once every [durationMillis], until it is
 * cancelled. While the system runs animations in no time, it waits where it is until they take time
 * again, as [rememberLoop] does: a turn would end every frame.
 */
internal suspend fun Animatable<Float, AnimationVector1D>.turn(
    durationMillis: Int,
): Nothing {
    val motion = currentCoroutineContext()[MotionDurationScale]
    while (true) {
        if (motion != null && motion.scaleFactor == 0f) {
            snapshotFlow { motion.scaleFactor }.first { it > 0f }
        }
        val left = 1f - value
        animateTo(
            targetValue = 1f,
            animationSpec = tween((left * durationMillis).roundToInt(), easing = LinearEasing),
        )
        snapTo(0f)
    }
}

/** Returns the icon of the [platform] a device record names, see `keyguardPlatformName`. */
internal fun keyguardPlatformIcon(platform: String): ImageVector = when (platform) {
    "android" -> Icons.Outlined.PhoneAndroid
    "wear" -> Icons.Outlined.Watch
    "ios" -> Icons.Outlined.PhoneIphone
    "macos" -> Icons.Outlined.LaptopMac
    "windows" -> Icons.Outlined.DesktopWindows
    // Material has no icon of its own for Linux.
    "linux",
    "desktop",
    -> Icons.Outlined.Computer

    else -> Icons.Outlined.Devices
}

/** Draws the icon of [size] pixels around the [center]. */
internal fun DrawScope.drawIcon(
    painter: Painter,
    center: Offset,
    size: Float,
    tint: Color,
    alpha: Float = 1f,
    scale: Float = 1f,
) {
    if (scale <= 0f) return
    withTransform({
        // The painter keeps the size, and with it the image it has drawn once.
        scale(scale, scale, pivot = center)
        translate(left = center.x - size / 2f, top = center.y - size / 2f)
    }) {
        with(painter) {
            draw(Size(size, size), alpha = alpha, colorFilter = ColorFilter.tint(tint))
        }
    }
}
