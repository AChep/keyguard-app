package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.copy.PERCENT_SCALE
import com.artemchep.keyguard.copy.formatPercentage
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.platform.LocalAnimationFactor
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_transfer_percent_less
import com.artemchep.keyguard.res.native_transfer_percent_more
import com.artemchep.keyguard.res.native_transfer_time_left
import com.artemchep.keyguard.res.native_transfer_time_used
import com.artemchep.keyguard.ui.theme.Dimens
import org.jetbrains.compose.resources.stringResource
import kotlin.math.round

private const val NEAR_FULL = 99

/** Reserve 0% and 100% for genuinely empty and full counters, even at byte precision. */
@Composable
internal fun transferPercent(fraction: Double): String {
    val percent = fraction * PERCENT_SCALE
    return when {
        percent > 0.0 && percent < 1.0 ->
            stringResource(Res.string.native_transfer_percent_less, formatPercentage(1))

        percent > NEAR_FULL && percent < PERCENT_SCALE ->
            stringResource(Res.string.native_transfer_percent_more, formatPercentage(NEAR_FULL))

        else -> remember(percent) { formatPercentage(round(percent).toInt()) }
    }
}

@Composable
internal fun TransferTimeLegend(
    time: Double,
    showUsed: Boolean,
) {
    Row(
        modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val ink = MaterialTheme.colorScheme.onSurface
        Canvas(Modifier.size(width = 24.dp, height = 16.dp)) {
            val inset = 4.dp.toPx()
            drawRoundRect(
                color = ink.copy(alpha = 0.16f),
                topLeft = Offset(0f, inset),
                size = Size(size.width, size.height - 2 * inset),
                cornerRadius = CornerRadius(inset),
            )
            drawTimeMark(center.x, ink)
        }
        val label = if (showUsed) Res.string.native_transfer_time_used else Res.string.native_transfer_time_left
        Text(
            text = stringResource(label, transferPercent(time)),
            style = MaterialTheme.typography.labelMedium.withContentDirection(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun TransferMeter(
    fraction: Double,
    time: Double,
    color: Color,
) {
    val spec: AnimationSpec<Float> = if (LocalAnimationFactor > 0f) {
        MaterialTheme.motionScheme.defaultEffectsSpec()
    } else {
        snap()
    }
    val fill = animateFloatAsState(fraction.toFloat(), spec, label = "transfer")
    val mark = animateFloatAsState(time.toFloat(), spec, label = "time")
    val ink = MaterialTheme.colorScheme.onSurface
    val surface = MaterialTheme.colorScheme.surfaceContainerLow
    // The row announces the byte counts and percentage together. This is only the visual scale.
    Spacer(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .height(26.dp)
            .drawWithCache {
                val inset = 5.dp.toPx()
                val bottom = size.height - inset
                val height = bottom - inset
                val radius = CornerRadius(height / 2)
                val track = Path().apply { addRoundRect(RoundRect(0f, inset, size.width, bottom, radius)) }
                val stripes = Path().apply {
                    var x = -height
                    while (x < size.width) {
                        moveTo(x, bottom)
                        lineTo(x + height, inset)
                        x += 7.dp.toPx()
                    }
                }
                val stroke = Stroke(2.dp.toPx())
                onDrawBehind {
                    scale(if (layoutDirection == LayoutDirection.Rtl) -1f else 1f, 1f) {
                        drawPath(track, color, alpha = 0.12f)
                        clipPath(track) { drawPath(stripes, color, alpha = 0.15f, style = stroke) }
                        val width = size.width * fill.value.coerceIn(0f, 1f)
                        if (width > 0f) {
                            drawRoundRect(
                                color = color,
                                topLeft = Offset(0f, inset),
                                size = Size(width.coerceAtLeast(2.dp.toPx()).coerceAtMost(size.width), height),
                                cornerRadius = radius,
                            )
                        }
                        val x = size.width * mark.value.coerceIn(0f, 1f)
                        drawLine(surface, Offset(x, inset), Offset(x, bottom), 6.dp.toPx(), StrokeCap.Square)
                        drawTimeMark(x, ink)
                    }
                }
            },
    )
}

private fun DrawScope.drawTimeMark(
    x: Float,
    color: Color,
) {
    val margin = 2.dp.toPx()
    drawLine(color, Offset(x, margin), Offset(x, size.height - margin), 2.5.dp.toPx(), StrokeCap.Round)
}
