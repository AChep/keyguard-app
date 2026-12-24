package com.artemchep.keyguard.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** A [FlatItemLayout] that opens a menu on click. New screens use `FlatDropdownSimpleExpressive`. */
@Composable
fun FlatDropdown(
    modifier: Modifier = Modifier,
    elevation: Dp = 0.dp,
    backgroundColor: Color = Color.Unspecified,
    content: @Composable ColumnScope.() -> Unit,
    dropdown: List<ContextItem> = emptyList(),
    actions: List<FlatItemAction> = emptyList(),
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    paddingValues: PaddingValues = flatItemLayoutPaddingValues,
    contentPadding: PaddingValues = defaultContentPadding,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = dropdown.isNotEmpty() || onClick != null || onLongClick != null,
) {
    FlatDropdownLayout(
        modifier = modifier,
        elevation = elevation,
        backgroundColor = backgroundColor,
        content = content,
        dropdown = if (dropdown.isNotEmpty()) {
            // composable
            {
                dropdown.forEach { action ->
                    DropdownMenuItemFlat(
                        action = action,
                    )
                }
            }
        } else {
            null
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
fun FlatDropdownLayout(
    modifier: Modifier = Modifier,
    elevation: Dp = 0.dp,
    backgroundColor: Color = Color.Unspecified,
    content: @Composable ColumnScope.() -> Unit,
    dropdown: (@Composable DropdownScope.() -> Unit)? = null,
    actions: List<FlatItemAction> = emptyList(),
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    paddingValues: PaddingValues = flatItemLayoutPaddingValues,
    contentPadding: PaddingValues = defaultContentPadding,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = dropdown != null || onClick != null || onLongClick != null,
) {
    var isContentDropdownExpanded by remember { mutableStateOf(false) }
    FlatItemLayout(
        modifier = modifier,
        elevation = elevation,
        backgroundColor = backgroundColor,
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
        actions = actions,
        leading = leading,
        trailing = trailing,
        paddingValues = paddingValues,
        contentPadding = contentPadding,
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
    )
}
