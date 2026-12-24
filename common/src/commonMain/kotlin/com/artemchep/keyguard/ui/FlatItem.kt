package com.artemchep.keyguard.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.isUnspecified
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.artemchep.keyguard.feature.home.vault.component.surfaceColorAtElevationSemi
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.ui.theme.combineAlpha

private inline val flatItemSmallCornerSizeDp get() = 4.dp

private val flatItemSmallCornerSize = CornerSize(flatItemSmallCornerSizeDp)

private val flatItemSmallShape = RoundedCornerShape(flatItemSmallCornerSizeDp)

/** The default outer padding of [FlatItemLayout]. */
internal val flatItemLayoutPaddingValues: PaddingValues = PaddingValues(
    horizontal = 8.dp,
    vertical = 2.dp,
)

/** The default inner padding of [FlatItemLayout]. */
internal val defaultContentPadding: PaddingValues = PaddingValues(
    horizontal = 8.dp,
    vertical = 8.dp,
)

/** A row without a card. New screens use `FlatItemSimpleExpressive`. */
@Composable
fun FlatItem(
    modifier: Modifier = Modifier,
    elevation: Dp = 0.dp,
    backgroundColor: Color = Color.Unspecified,
    title: @Composable () -> Unit,
    text: (@Composable () -> Unit)? = null,
    actions: List<FlatItemAction> = emptyList(),
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    paddingValues: PaddingValues = flatItemLayoutPaddingValues,
    contentPadding: PaddingValues = defaultContentPadding,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = onClick != null || onLongClick != null,
) {
    FlatItemLayout(
        modifier = modifier,
        elevation = elevation,
        backgroundColor = backgroundColor,
        content = {
            FlatItemTextContent(
                title = title,
                text = text,
            )
        },
        actions = actions,
        leading = leading,
        trailing = trailing,
        paddingValues = paddingValues,
        contentPadding = contentPadding,
        onClick = onClick,
        onLongClick = onLongClick,
        enabled = enabled,
    )
}

@Composable
fun ColumnScope.FlatItemTextContent(
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    tint: Color = LocalContentColor.current,
    compact: Boolean = false,
) {
    val titleStyle = MaterialTheme.typography.bodyLarge
    val textStyle =
        if (!compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall
    if (title != null) {
        val contentColor = tint
            .copy(alpha = 1f)
            .combineAlpha(LocalContentColor.current.alpha)
        CompositionLocalProvider(
            LocalTextStyle provides titleStyle
                .copy(color = contentColor),
        ) {
            title()
        }
    }
    if (text != null) {
        val contentColor = tint
            .copy(alpha = 1f)
            .combineAlpha(LocalContentColor.current.alpha)
            .combineAlpha(MediumEmphasisAlpha)
        CompositionLocalProvider(
            LocalTextStyle provides textStyle
                .copy(color = contentColor),
        ) {
            text()
        }
    }
}

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalFoundationApi::class,
)
@Composable
fun FlatItemLayout(
    modifier: Modifier = Modifier,
    paddingValues: PaddingValues = flatItemLayoutPaddingValues,
    contentPadding: PaddingValues = defaultContentPadding,
    elevation: Dp = 0.dp,
    backgroundColor: Color = Color.Unspecified,
    contentColor: Color = backgroundColor
        .takeIf { it.isSpecified }
        ?.let { contentColorFor(it) }
        ?: LocalContentColor.current,
    content: @Composable ColumnScope.() -> Unit,
    actions: List<FlatItemAction> = emptyList(),
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = onClick != null,
) {
    ContentColorColumn(
        modifier = modifier
            .fillMaxWidth()
            .padding(paddingValues),
        color = contentColor,
    ) {
        val shape = MaterialTheme.shapes.medium
        val shapeBottomCornerDp by kotlin.run {
            val target = if (actions.isEmpty()) {
                16.dp
            } else {
                flatItemSmallCornerSizeDp
            }
            animateDpAsState(targetValue = target)
        }

        val shapeWithBottomCorners = shape.copy(
            bottomStart = CornerSize(shapeBottomCornerDp),
            bottomEnd = CornerSize(shapeBottomCornerDp),
        )

        val backgroundModifier = kotlin.run {
            // Check if there's actually a background color
            // to render.
            if (
                backgroundColor.isUnspecified &&
                elevation == 0.dp
            ) {
                return@run Modifier
            }

            val bg = backgroundColor.takeIf { it.isSpecified }
                ?: Color.Transparent
            val fg = MaterialTheme.colorScheme.surfaceColorAtElevationSemi(elevation)
            Modifier
                .background(fg.compositeOver(bg))
        }

        val haptic by rememberUpdatedState(LocalHapticFeedback.current)
        val updatedOnClick by rememberUpdatedState(onClick)
        val updatedOnLongClick by rememberUpdatedState(onLongClick)

        Row(
            modifier = Modifier
                .clip(shapeWithBottomCorners)
                .then(backgroundModifier)
                .then(
                    if ((onClick != null || onLongClick != null) && enabled) {
                        Modifier
                            .combinedClickable(
                                onLongClick = if (onLongClick != null) {
                                    // lambda
                                    {
                                        updatedOnLongClick?.invoke()
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                } else {
                                    null
                                },
                            ) {
                                updatedOnClick?.invoke()
                            }
                            .rightClickable {
                                updatedOnLongClick?.invoke()
                            }
                    } else {
                        Modifier
                    },
                )
                .minimumInteractiveComponentSize()
                .padding(contentPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompositionLocalProvider(
                LocalContentColor provides LocalContentColor.current
                    .let { color ->
                        if (enabled) {
                            color
                        } else {
                            color.combineAlpha(alpha = DisabledEmphasisAlpha)
                        }
                    },
            ) {
                if (leading != null) {
                    CompositionLocalProvider(
                        LocalMinimumInteractiveComponentSize provides Dp.Unspecified,
                    ) {
                        leading()
                    }
                    Spacer(Modifier.width(16.dp))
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
        actions.forEachIndexed { actionIndex, action ->
            val actionShape = if (actions.size - 1 == actionIndex) {
                shape.copy(
                    topStart = flatItemSmallCornerSize,
                    topEnd = flatItemSmallCornerSize,
                )
            } else {
                flatItemSmallShape
            }

            Spacer(modifier = Modifier.height(2.dp))
            val updatedOnClick by rememberUpdatedState(action.onClick)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(actionShape)
                    .then(backgroundModifier)
                    .then(
                        if (action.onClick != null) {
                            Modifier
                                .clickable {
                                    updatedOnClick?.invoke()
                                }
                        } else {
                            Modifier
                        },
                    )
                    .minimumInteractiveComponentSize()
                    .padding(contentPadding),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FlatItemActionContent(
                    action = action,
                    compact = true,
                )
            }
        }
    }
}

@Composable
private fun ContentColorColumn(
    modifier: Modifier = Modifier,
    color: Color,
    content: @Composable ColumnScope.() -> Unit,
) = Column(modifier = modifier) {
    CompositionLocalProvider(
        LocalContentColor provides color,
    ) {
        content()
    }
}

@Composable
fun RowScope.FlatItemActionContent(
    action: FlatItemAction,
    compact: Boolean = false,
) {
    CompositionLocalProvider(
        LocalContentColor provides LocalContentColor.current
            .let { color ->
                if (action.onClick != null) {
                    color
                } else {
                    color.combineAlpha(DisabledEmphasisAlpha)
                }
            },
    ) {
        if (action.icon != null || action.leading != null) {
            Box(
                modifier = Modifier
                    .padding(4.dp)
                    .size(16.dp),
            ) {
                if (action.icon != null) {
                    Icon(
                        imageVector = action.icon,
                        contentDescription = null,
                    )
                }
                action.leading?.invoke()
            }
            Spacer(
                modifier = Modifier
                    .width(8.dp),
            )
        }
        Column(
            modifier = Modifier
                .weight(1f),
            verticalArrangement = Arrangement.Center,
        ) {
            FlatItemTextContent(
                title = {
                    Text(
                        text = textResource(action.title),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                text = if (action.text != null) {
                    // composable
                    {
                        Text(
                            text = textResource(action.text),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 13.sp,
                        )
                    }
                } else {
                    null
                },
                compact = compact,
            )
        }
        if (action.trailing != null) {
            Spacer(Modifier.width(8.dp))
            action.trailing.invoke()
        }
    }
}
