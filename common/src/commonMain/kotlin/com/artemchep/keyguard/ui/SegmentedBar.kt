@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.artemchep.keyguard.ui

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.platform.LocalAnimationFactor

/**
 * A pill-shaped bar of [segments], each as wide as its share of their sum, and a legend under it
 * that wraps. A screen reader reads each segment's label and value, once.
 */
@Composable
fun KeyguardSegmentedBar(
    segments: List<KeyguardSegment>,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clearAndSetSemantics {
                contentDescription = segmentsDescription(segments)
            },
    ) {
        SegmentedBarTrack(
            modifier = Modifier
                .fillMaxWidth()
                .height(12.dp),
            segments = segments,
            gap = 3.dp,
        )
        Spacer(Modifier.height(12.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            segments.forEach { segment ->
                SegmentedBarLegendItem(
                    segment = segment,
                )
            }
        }
    }
}

/**
 * One part of a [KeyguardSegmentedBar]: its [value] sets its share of the bar; its [label] and
 * [valueText], for example "12 MB", are what the legend says of it.
 */
@Immutable
data class KeyguardSegment(
    val value: Float,
    val color: Color,
    val label: String,
    val valueText: String? = null,
)

/** A [KeyguardSegmentedBar] without its legend, small enough for the end of a row. */
@Composable
fun KeyguardSegmentedBarCompact(
    segments: List<KeyguardSegment>,
    modifier: Modifier = Modifier,
) {
    SegmentedBarTrack(
        modifier = modifier
            .size(
                width = 48.dp,
                height = 6.dp,
            )
            .clearAndSetSemantics {
                contentDescription = segmentsDescription(segments)
            },
        segments = segments,
        gap = 2.dp,
    )
}

private fun segmentsDescription(segments: List<KeyguardSegment>): String = segments
    .joinToString(separator = ", ") { segment ->
        listOfNotNull(segment.label, segment.valueText).joinToString(separator = " ")
    }

/**
 * The bar: each segment with a share of more than nothing at least as wide as the bar is tall,
 * [gap] apart, the ends fully rounded. Widths animate as the shares change, without a bounce,
 * unless the app may not animate: a share that bounced past nothing would come back at the
 * smallest width. With nothing to show, an empty track.
 */
@Composable
private fun SegmentedBarTrack(
    segments: List<KeyguardSegment>,
    gap: Dp,
    modifier: Modifier = Modifier,
) {
    val total = segments.sumOf { it.value.coerceAtLeast(0f).toDouble() }.toFloat()
    val spec: AnimationSpec<Float> = if (LocalAnimationFactor > 0f) {
        MaterialTheme.motionScheme.defaultEffectsSpec()
    } else {
        snap()
    }
    val shares: List<State<Float>> = segments.map { segment ->
        key(segment.label) {
            val share = if (total > 0f) segment.value.coerceAtLeast(0f) / total else 0f
            animateFloatAsState(
                targetValue = share,
                animationSpec = spec,
                label = "segment",
            )
        }
    }
    val colors = segments.map { it.color }
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val path = remember { Path() }
    Canvas(
        modifier = modifier,
    ) {
        drawSegments(
            path = path,
            // Read here, so that a frame of the animation only draws again.
            shares = shares.map { it.value.coerceAtLeast(0f) },
            colors = colors,
            gap = gap.toPx(),
            trackColor = trackColor,
        )
    }
}

private fun DrawScope.drawSegments(
    path: Path,
    shares: List<Float>,
    colors: List<Color>,
    gap: Float,
    trackColor: Color,
) {
    val outer = size.height / 2f
    val shown = shares.indices.filter { shares[it] > 0f }
    if (shown.isEmpty()) {
        drawRoundRect(trackColor, cornerRadius = CornerRadius(outer))
        return
    }
    val available = (size.width - gap * shown.lastIndex).coerceAtLeast(0f)
    val widths = segmentWidths(
        values = shown.map { shares[it] },
        available = available,
        minWidth = size.height,
    )
    val inner = size.height / INNER_CORNER_FRACTION
    var x = 0f
    shown.forEachIndexed { i, index ->
        val width = widths[i]
        val start = if (i == 0) outer else inner
        val end = if (i == shown.lastIndex) outer else inner
        val rtl = layoutDirection == LayoutDirection.Rtl
        val left = if (rtl) size.width - x - width else x
        val leftRadius = CornerRadius((if (rtl) end else start).coerceAtMost(width / 2f))
        val rightRadius = CornerRadius((if (rtl) start else end).coerceAtMost(width / 2f))
        path.reset()
        path.addRoundRect(
            RoundRect(
                left = left,
                top = 0f,
                right = left + width,
                bottom = size.height,
                topLeftCornerRadius = leftRadius,
                topRightCornerRadius = rightRadius,
                bottomRightCornerRadius = rightRadius,
                bottomLeftCornerRadius = leftRadius,
            ),
        )
        drawPath(path, colors[index])
        x += width + gap
    }
}

/** The corners between two segments: a quarter of the bar's height. */
private const val INNER_CORNER_FRACTION = 4f

/**
 * The widths of segments of [values], which are more than nothing, that fill [available]: each
 * as its share of their sum, and none below [minWidth], or below an equal share where they do not
 * all fit at it. What raising one takes is taken from the others in proportion.
 */
internal fun segmentWidths(
    values: List<Float>,
    available: Float,
    minWidth: Float,
): List<Float> {
    if (values.isEmpty()) return emptyList()
    val min = minWidth.coerceAtMost(available / values.size)
    val raised = BooleanArray(values.size)
    while (true) {
        val rest = values.filterIndexed { i, _ -> !raised[i] }.sum()
        val restWidth = available - raised.count { it } * min
        val below = values.indices.filter { i ->
            !raised[i] && values[i] / rest * restWidth < min
        }
        if (below.isEmpty()) {
            return values.mapIndexed { i, value ->
                if (raised[i]) min else value / rest * restWidth
            }
        }
        below.forEach { raised[it] = true }
    }
}

/** The dot of a segment, then its label and value as one text: they wrap together. */
@Composable
private fun SegmentedBarLegendItem(
    segment: KeyguardSegment,
) {
    val valueColor = MaterialTheme.colorScheme.onSurfaceVariant
    val text = remember(segment.label, segment.valueText, valueColor) {
        buildAnnotatedString {
            append(segment.label)
            val valueText = segment.valueText
            if (valueText != null) {
                append(' ')
                withStyle(SpanStyle(color = valueColor)) {
                    append(valueText)
                }
            }
        }
    }
    // Keep the marker beside the first line when the size wraps below the label.
    val style = MaterialTheme.typography.labelLarge
    val marker = 8.dp
    val inset = with(LocalDensity.current) { (style.lineHeight.toDp() - marker) / 2 }
    Row {
        Box(
            modifier = Modifier
                .padding(top = inset.coerceAtLeast(0.dp))
                .size(marker)
                .background(segment.color, CircleShape),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            style = style.copy(textDirection = TextDirection.Content),
        )
    }
}
