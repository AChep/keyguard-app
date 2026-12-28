package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.ui.surface.LocalSurfaceElevation
import com.artemchep.keyguard.ui.surface.surfaceNextGroupColorToElevationColor
import com.artemchep.keyguard.ui.theme.LocalExpressive
import com.artemchep.keyguard.ui.theme.combineAlpha
import kotlin.math.ln

/** The corner between two rows of a group. */
val expressiveInnerCornerSize = CornerSize(4.dp)

/** The color of a row. It depends on the surface below, see [LocalSurfaceElevation]. */
@Composable
fun rememberFlatSurfaceExpressiveColor(
    elevation: Dp = 0.dp,
    backgroundColor: Color = Color.Unspecified,
    expressive: Boolean = LocalExpressive.current,
): Color {
    val color = if (backgroundColor.isSpecified || !expressive) {
        val bg = backgroundColor.takeIf { it.isSpecified }
            ?: Color.Transparent
        val fg = MaterialTheme.colorScheme.surfaceColorAtElevationSemi(elevation)
        fg.compositeOver(bg)
    } else {
        if (elevation.value > 0f) {
            surfaceNextGroupColorToElevationColor(0f)
        } else {
            val surfaceElevation = LocalSurfaceElevation.current
            surfaceNextGroupColorToElevationColor(surfaceElevation.to)
        }
    }
    return color
}

/**
 * The surface of a row without its layout: use it for a card with free content
 * that stands next to rows, or that is a row of an [ItemGroup]. For an icon, a
 * title and a text use [FlatItemSimpleExpressive].
 */
@Composable
fun FlatSurfaceExpressive(
    modifier: Modifier = Modifier,
    elevation: Dp = 0.dp,
    backgroundColor: Color = Color.Unspecified,
    shapeState: Int = LocalItemShapeState.current,
    expressive: Boolean = LocalExpressive.current,
    padding: PaddingValues? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val background = run {
        val color = rememberFlatSurfaceExpressiveColor(
            elevation = elevation,
            backgroundColor = backgroundColor,
            expressive = expressive,
        )
        Modifier
            .drawBehind {
                drawRect(color)
            }
    }

    val shape: Shape = surfaceShape(
        shapeState = shapeState,
        expressive = expressive,
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(padding ?: defaultFlatItemPaddingValues())
            .clip(shape)
            .then(background),
    ) {
        CompositionLocalProvider(
            LocalItemShapeState provides ShapeState.ALL,
        ) {
            content()
        }
    }
}

/** The corners of a row for its [shapeState], see [ShapeState]. */
@Composable
fun surfaceShape(
    shapeState: Int,
    expressive: Boolean,
): CornerBasedShape {
    val shape: CornerBasedShape
    if (expressive) {
        val shapeSrc = MaterialTheme.shapes.large
        shape = when (shapeState) {
            ShapeState.START ->
                shapeSrc
                    .copy(
                        bottomStart = expressiveInnerCornerSize,
                        bottomEnd = expressiveInnerCornerSize,
                    )

            ShapeState.CENTER ->
                shapeSrc
                    .copy(
                        topStart = expressiveInnerCornerSize,
                        topEnd = expressiveInnerCornerSize,
                        bottomStart = expressiveInnerCornerSize,
                        bottomEnd = expressiveInnerCornerSize,
                    )

            ShapeState.END ->
                shapeSrc
                    .copy(
                        topStart = expressiveInnerCornerSize,
                        topEnd = expressiveInnerCornerSize,
                    )

            ShapeState.ALL -> shapeSrc

            else -> shapeSrc
        }
    } else {
        shape = MaterialTheme.shapes.large
    }
    return shape
}

@Composable
fun surfaceColorAtElevation(
    color: Color,
    elevation: Dp,
): Color = if (color == MaterialTheme.colorScheme.surface) {
    MaterialTheme.colorScheme.surfaceColorAtElevation(elevation)
} else {
    color
}

@Composable
fun ColorScheme.localSurfaceColorAtElevation(
    surface: Color,
    elevation: Dp,
): Color {
    val tint = surfaceColorAtElevationSemi(elevation = elevation)
    return if (tint.isSpecified) {
        tint.compositeOver(surface)
    } else {
        surface
    }
}

/**
 * Returns the [ColorScheme.surface] color with an alpha of the [ColorScheme.surfaceTint] color
 * overlaid on top of it.
 * Computes the surface tonal color at different elevation levels e.g. surface1 through surface5.
 *
 * @param elevation Elevation value used to compute alpha of the color overlay layer.
 */
fun ColorScheme.surfaceColorAtElevation(elevation: Dp): Color {
    val tint = surfaceColorAtElevationSemi(elevation = elevation)
    return if (tint.isSpecified) {
        tint.compositeOver(surface)
    } else {
        surface
    }
}

/**
 * Returns the [ColorScheme.surface] color with an alpha of the [ColorScheme.surfaceTint] color
 * overlaid on top of it.
 * Computes the surface tonal color at different elevation levels e.g. surface1 through surface5.
 *
 * @param elevation Elevation value used to compute alpha of the color overlay layer.
 */
fun ColorScheme.surfaceColorAtElevationSemi(elevation: Dp): Color {
    if (elevation == 0.dp) return Color.Unspecified
    val alpha = ((4.5f * ln(elevation.value + 1)) + 2f) / 100f
    return surfaceTint.combineAlpha(alpha = alpha)
}
