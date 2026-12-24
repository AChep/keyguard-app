package com.artemchep.keyguard.design

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import com.artemchep.keyguard.ui.screenMaxWidth
import java.util.Locale
import kotlin.math.roundToInt

private const val MIN_TOUCH_TARGET = 48f
private const val MAX_LABEL_LENGTH = 80

/** Absorbs the rounding of positions to pixels. */
private const val TOLERANCE = 1f

/** What is wrong with a frame, in dp. The [where] is a place in this frame only. */
internal data class DesignWarning(
    val what: String,
    val where: String,
)

/** The text of a frame, one line per node: its bounds in dp, then the text. */
internal fun describeTexts(roots: List<SemanticsNode>): List<String> = roots
    .flatMap { it.descendants() }
    .mapNotNull { node ->
        val text = node.text() ?: return@mapNotNull null
        val bounds = node.visibleBounds() ?: return@mapNotNull null
        String.format(
            Locale.ROOT,
            "%7.1f %7.1f %7.1f %7.1f  %s",
            bounds.left,
            bounds.right,
            bounds.top,
            bounds.bottom,
            text.quoted(),
        )
    }

/**
 * Checks that nearly always point at a mistake: a small touch target, a node cut by the side of
 * the window and a line of text that is too long to read.
 */
internal fun findWarnings(
    roots: List<SemanticsNode>,
    variant: DesignVariant,
): List<DesignWarning> = roots
    .flatMap { it.descendants() }
    .flatMap { node ->
        val bounds = node.visibleBounds()
            ?: return@flatMap emptyList()
        val where = "at x ${bounds.left.roundToInt()}, y ${bounds.top.roundToInt()}"
        listOfNotNull(
            node.touchTargetWarning(),
            node.windowEdgeWarning(bounds, windowWidth = variant.width.toFloat()),
            node.lineLengthWarning(),
        ).map { what -> DesignWarning(what, where) }
    }

private fun SemanticsNode.touchTargetWarning(): String? {
    val clickable = SemanticsActions.OnClick in config &&
        SemanticsProperties.Disabled !in config &&
        // The surface around a text field passes its clicks to the field.
        SemanticsProperties.EditableText !in config
    // The layout includes the space that minimumInteractiveComponentSize
    // reserves around the node. Clicks in that space go to the node.
    val width = maxOf(layoutInfo.width, size.width) / DESIGN_DENSITY
    val height = maxOf(layoutInfo.height, size.height) / DESIGN_DENSITY
    val small = width < MIN_TOUCH_TARGET || height < MIN_TOUCH_TARGET
    return "touch target of ${width.roundToInt()} x ${height.roundToInt()} dp: ${label()}"
        .takeIf { clickable && small }
}

private fun SemanticsNode.windowEdgeWarning(
    visible: Rect,
    windowWidth: Float,
): String? {
    val left = positionInRoot.x / DESIGN_DENSITY
    val right = left + size.width / DESIGN_DENSITY
    // A node that a scroll container or a shape cuts before the edge is fine.
    val cutLeft = left < -TOLERANCE && visible.left <= TOLERANCE
    val cutRight = right > windowWidth + TOLERANCE && visible.right >= windowWidth - TOLERANCE
    val scrolls = generateSequence(this) { it.parent }
        .any { SemanticsProperties.HorizontalScrollAxisRange in it.config }
    return "past the window edge, x ${left.roundToInt()} to ${right.roundToInt()}: ${label()}"
        .takeIf { (cutLeft || cutRight) && !scrolls }
}

private fun SemanticsNode.lineLengthWarning(): String? {
    val layouts = mutableListOf<TextLayoutResult>()
    if (SemanticsProperties.Text in config) {
        config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
    }
    val width = layouts
        .flatMap { layout ->
            (0 until layout.lineCount).map { layout.getLineRight(it) - layout.getLineLeft(it) }
        }
        .maxOfOrNull { it / DESIGN_DENSITY }
        ?: 0f
    val limit = screenMaxWidth.value
    return "line of ${width.roundToInt()} dp, wider than ${limit.roundToInt()}: ${label()}"
        .takeIf { width > limit }
}

/** The part on the screen, in dp, or `null` for a node that is scrolled away or hidden. */
private fun SemanticsNode.visibleBounds(): Rect? = boundsInRoot
    .takeIf { it.width > 0f && it.height > 0f }
    ?.let { Rect(it.topLeft / DESIGN_DENSITY, it.size / DESIGN_DENSITY) }

private fun SemanticsNode.text(): String? = config.getOrNull(SemanticsProperties.EditableText)?.text
    ?.ifEmpty { null }
    ?: config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }

/** The first text or description in the node, to find it on the image. */
private fun SemanticsNode.label(): String = descendants()
    .firstNotNullOfOrNull { node ->
        node.text() ?: node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
    }
    ?.quoted()
    ?: config.getOrNull(SemanticsProperties.Role)?.let { "a $it without a label" }
    ?: "a node without a label"

private fun String.quoted(): String {
    val line = replace('\n', ' ')
    return if (line.length > MAX_LABEL_LENGTH) "\"${line.take(MAX_LABEL_LENGTH)}…\"" else "\"$line\""
}

private fun SemanticsNode.descendants(): List<SemanticsNode> = listOf(this) + children.flatMap { it.descendants() }
