package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.rightClickable
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.LocalExpressive
import com.artemchep.keyguard.ui.theme.combineAlpha

/**
 * The row of a list, a settings page or a details page: a [title], an optional
 * [text] under it, and slots around them. Use [ItemGroup] for rows that belong
 * together. Use [FlatDropdownSimpleExpressive] for a row that opens a menu.
 *
 * The row brings its own padding, so do not add a horizontal one.
 */
@Composable
fun FlatItemSimpleExpressive(
    modifier: Modifier = Modifier,
    elevation: Dp = 0.dp,
    backgroundColor: Color = Color.Unspecified,
    contentColor: Color = backgroundColor
        .takeIf { it.isSpecified }
        ?.let { contentColorFor(it) }
        ?: LocalContentColor.current,
    shapeState: Int = LocalItemShapeState.current,
    expressive: Boolean = LocalExpressive.current,
    padding: PaddingValues? = null,
    title: @Composable () -> Unit,
    text: (@Composable () -> Unit)? = null,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = onClick != null,
    rowModifier: Modifier = Modifier,
    interactionSource: MutableInteractionSource? = null,
) = FlatItemLayoutExpressive(
    modifier = modifier,
    elevation = elevation,
    backgroundColor = backgroundColor,
    contentColor = contentColor,
    shapeState = shapeState,
    expressive = expressive,
    padding = padding,
    content = {
        FlatItemTextContent(
            title = title,
            text = text,
        )
    },
    footer = footer,
    leading = leading,
    trailing = trailing,
    onClick = onClick,
    onLongClick = onLongClick,
    enabled = enabled,
    rowModifier = rowModifier,
    interactionSource = interactionSource,
)

/** [FlatItemSimpleExpressive] for a row with its own [content] in the place of a title and a text. */
@Composable
fun FlatItemLayoutExpressive(
    modifier: Modifier = Modifier,
    elevation: Dp = 0.dp,
    backgroundColor: Color = Color.Unspecified,
    contentColor: Color = backgroundColor
        .takeIf { it.isSpecified }
        ?.let { contentColorFor(it) }
        ?: LocalContentColor.current,
    shapeState: Int = LocalItemShapeState.current,
    expressive: Boolean = LocalExpressive.current,
    padding: PaddingValues? = null,
    // Overrides the shape that the shape state picks.
    shape: Shape? = null,
    // Padding around the leading, content and trailing slots.
    contentPadding: PaddingValues? = null,
    leadingSpacing: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = onClick != null,
    rowModifier: Modifier = Modifier,
    interactionSource: MutableInteractionSource? = null,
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
    val surfaceShape: Shape = shape ?: surfaceShape(
        shapeState = shapeState,
        expressive = expressive,
    )
    val innerHorizontalPadding: Dp = Dimens.contentPadding
    val innerVerticalPadding: Dp
    if (expressive) {
        innerVerticalPadding = 10.dp
    } else {
        innerVerticalPadding = 8.dp
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(padding ?: defaultFlatItemPaddingValues())
            .clip(surfaceShape)
            .then(background),
    ) {
        Row(
            modifier = rowModifier
                .fillMaxWidth()
                .flatItemClickable(
                    onClick = onClick,
                    onLongClick = onLongClick,
                    enabled = enabled,
                    interactionSource = interactionSource,
                )
                .minimumInteractiveComponentSize()
                .padding(
                    contentPadding ?: PaddingValues(
                        horizontal = innerHorizontalPadding,
                        vertical = innerVerticalPadding,
                    ),
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompositionLocalProvider(
                LocalContentColor provides contentColor
                    .let { color ->
                        if (enabled) {
                            color
                        } else {
                            color.combineAlpha(alpha = DisabledEmphasisAlpha)
                        }
                    },
                LocalItemShapeState provides ShapeState.ALL,
            ) {
                if (leading != null) {
                    CompositionLocalProvider(
                        LocalMinimumInteractiveComponentSize provides Dp.Unspecified,
                    ) {
                        leading()
                    }
                    Spacer(Modifier.width(leadingSpacing))
                }
                Column(
                    modifier = Modifier
                        .weight(1f),
                ) {
                    content()
                }
                if (trailing != null) {
                    Spacer(Modifier.width(16.dp))
                    trailing()
                }
            }
        }
        if (footer != null) {
            CompositionLocalProvider(
                LocalItemShapeState provides ShapeState.ALL,
            ) {
                footer()
            }
        }
    }
}

/**
 * Clicks of a flat item. An item that is not [enabled] takes no clicks. An item
 * with nothing to click is not clickable, and is reported as disabled only if
 * not [enabled].
 */
@Composable
private fun Modifier.flatItemClickable(
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)?,
    enabled: Boolean,
    interactionSource: MutableInteractionSource?,
): Modifier {
    val onClickState = rememberUpdatedState(onClick)
    if (onClick == null && onLongClick == null) {
        return this
            .semantics(mergeDescendants = true) {
                if (!enabled) disabled()
            }
    }
    return this
        .combinedClickable(
            interactionSource = interactionSource,
            indication = LocalIndication.current,
            enabled = enabled && onClick != null,
            onLongClick = onLongClick,
        ) {
            onClickState.value?.invoke()
        }
        .rightClickable(onLongClick.takeIf { enabled })
}

/** The padding around the surface of a row. */
@Composable
fun defaultFlatItemPaddingValues() = PaddingValues(
    start = Dimens.contentPadding,
    end = Dimens.contentPadding,
    top = 1.dp,
    bottom = 2.dp, // in Android notifications the margin is 3 dp
)
