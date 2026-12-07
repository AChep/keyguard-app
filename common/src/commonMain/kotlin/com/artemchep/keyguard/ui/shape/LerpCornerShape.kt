package com.artemchep.keyguard.ui.shape

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.lerp

/**
 * A rounded shape between [start] and [stop], corner by corner. A
 * [fraction] of 0 is [start], 1 is [stop]. Radii are clamped to half the
 * smaller side, so a spring that overshoots stays a valid shape.
 *
 * The fraction is a plain value, not a lambda: `Modifier.clip` keeps the
 * outline until the shape changes, so a new shape per animation frame is
 * what makes it redraw.
 */
data class LerpCornerShape(
    val start: CornerBasedShape,
    val stop: CornerBasedShape,
    val fraction: Float,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val maxRadius = size.minDimension / 2f

        fun radius(corner: CornerBasedShape.() -> CornerSize): CornerRadius {
            val from = start.corner().toPx(size, density)
            val to = stop.corner().toPx(size, density)
            val r = lerp(from, to, fraction)
                .coerceIn(0f, maxRadius)
            return CornerRadius(r)
        }

        val topStart = radius { topStart }
        val topEnd = radius { topEnd }
        val bottomEnd = radius { bottomEnd }
        val bottomStart = radius { bottomStart }
        val ltr = layoutDirection == LayoutDirection.Ltr
        val roundRect = RoundRect(
            left = 0f,
            top = 0f,
            right = size.width,
            bottom = size.height,
            topLeftCornerRadius = if (ltr) topStart else topEnd,
            topRightCornerRadius = if (ltr) topEnd else topStart,
            bottomRightCornerRadius = if (ltr) bottomEnd else bottomStart,
            bottomLeftCornerRadius = if (ltr) bottomStart else bottomEnd,
        )
        return Outline.Rounded(roundRect)
    }
}
