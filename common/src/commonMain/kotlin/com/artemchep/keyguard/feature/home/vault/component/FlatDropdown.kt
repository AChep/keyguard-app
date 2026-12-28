package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.DropdownMenuItemFlat
import com.artemchep.keyguard.ui.DropdownScope
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.KeyguardDropdownMenu
import com.artemchep.keyguard.ui.focus.focusOnDialogOpen
import com.artemchep.keyguard.ui.theme.LocalExpressive

/**
 * [FlatItemSimpleExpressive] that opens a menu with the [dropdown] actions on
 * click, for example to pick one of a few values. If [onClick] is set, then the
 * click does that instead.
 */
@Composable
fun FlatDropdownSimpleExpressive(
    modifier: Modifier = Modifier,
    elevation: Dp = 0.dp,
    backgroundColor: Color = Color.Unspecified,
    contentColor: Color = backgroundColor
        .takeIf { it.isSpecified }
        ?.let { contentColorFor(it) }
        ?: LocalContentColor.current,
    shapeState: Int = LocalItemShapeState.current,
    title: @Composable () -> Unit,
    text: (@Composable () -> Unit)? = null,
    dropdown: List<ContextItem> = emptyList(),
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = dropdown.isNotEmpty() || onClick != null || onLongClick != null,
    rowModifier: Modifier = Modifier,
) {
    FlatDropdownSimpleExpressive(
        modifier = modifier,
        rowModifier = rowModifier,
        elevation = elevation,
        backgroundColor = backgroundColor,
        contentColor = contentColor,
        shapeState = shapeState,
        content = {
            FlatItemTextContent(
                title = title,
                text = text,
            )
        },
        dropdown = dropdown,
        footer = footer,
        leading = leading,
        trailing = trailing,
        onClick = onClick,
        onLongClick = onLongClick,
        enabled = enabled,
    )
}

/** [FlatDropdownSimpleExpressive] for a row with its own [content] in the place of a title and a text. */
@Composable
fun FlatDropdownSimpleExpressive(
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
    shape: Shape? = null,
    contentPadding: PaddingValues? = null,
    leadingSpacing: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
    dropdown: List<ContextItem> = emptyList(),
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = dropdown.isNotEmpty() || onClick != null || onLongClick != null,
    rowModifier: Modifier = Modifier,
) {
    FlatDropdownLayoutExpressive(
        modifier = modifier,
        elevation = elevation,
        backgroundColor = backgroundColor,
        contentColor = contentColor,
        shapeState = shapeState,
        expressive = expressive,
        padding = padding,
        shape = shape,
        contentPadding = contentPadding,
        leadingSpacing = leadingSpacing,
        content = content,
        dropdown = if (dropdown.isNotEmpty()) {
            // composable
            {
                // A menu opened from the keyboard focuses the selected
                // option. A pointer opens it in touch mode.
                val inputModeManager = LocalInputModeManager.current
                val openedInKeyboard = remember {
                    inputModeManager.inputMode == InputMode.Keyboard
                }
                val focused = if (openedInKeyboard) {
                    dropdown.firstOrNull { action ->
                        action is FlatItemAction && action.selected && action.onClick != null
                    }
                } else {
                    null
                }
                dropdown.forEach { action ->
                    DropdownMenuItemFlat(
                        action = action,
                        modifier = if (action === focused) {
                            Modifier.focusOnDialogOpen()
                        } else {
                            Modifier
                        },
                    )
                }
            }
        } else {
            null
        },
        footer = footer,
        leading = leading,
        trailing = trailing,
        onClick = onClick,
        onLongClick = onLongClick,
        enabled = enabled,
        rowModifier = rowModifier,
    )
}

/** [FlatDropdownSimpleExpressive] for a menu with its own content. */
@Composable
fun FlatDropdownLayoutExpressive(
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
    shape: Shape? = null,
    contentPadding: PaddingValues? = null,
    leadingSpacing: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
    dropdown: (@Composable DropdownScope.() -> Unit)? = null,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = dropdown != null || onClick != null || onLongClick != null,
    rowModifier: Modifier = Modifier,
) {
    var isContentDropdownExpanded by remember { mutableStateOf(false) }
    FlatItemLayoutExpressive(
        modifier = modifier,
        elevation = elevation,
        backgroundColor = backgroundColor,
        contentColor = contentColor,
        shapeState = shapeState,
        expressive = expressive,
        padding = padding,
        shape = shape,
        contentPadding = contentPadding,
        leadingSpacing = leadingSpacing,
        content = {
            content()

            // Inject the dropdown popup to the bottom of the
            // content.
            val onDismissRequest = {
                isContentDropdownExpanded = false
            }
            KeyguardDropdownMenu(
                expanded = isContentDropdownExpanded,
                onDismissRequest = onDismissRequest,
            ) {
                dropdown?.invoke(this)
            }
        },
        footer = footer,
        leading = leading,
        trailing = trailing,
        onClick = when {
            onClick != null -> onClick

            dropdown != null -> {
                // lambda
                {
                    isContentDropdownExpanded = !isContentDropdownExpanded
                }
            }

            else -> null
        },
        onLongClick = onLongClick,
        enabled = enabled,
        rowModifier = rowModifier,
    )
}
