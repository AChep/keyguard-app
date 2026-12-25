package com.artemchep.keyguard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.ui.theme.danger
import com.artemchep.keyguard.ui.theme.selectedContainer

@Composable
fun DropdownScope.DropdownMenuItemFlat(
    action: ContextItem,
    modifier: Modifier = Modifier,
) {
    when (action) {
        is ContextItem.Section -> {
            Section(
                modifier = modifier
                    .fillMaxWidth(),
                text = action.title,
                // The actions of a menu are not cards,
                // so a gap would not separate them.
                divider = true,
            )
        }

        is ContextItem.Custom -> {
            Column(
                modifier = modifier
                    .widthIn(max = DropdownMinWidth),
            ) {
                action.content()
            }
        }

        is FlatItemAction -> {
            DropdownMenuItemFlat(
                action = action,
                modifier = modifier,
            )
        }
    }
}

@Composable
fun DropdownScope.DropdownMenuItemFlat(
    action: FlatItemAction,
    modifier: Modifier = Modifier,
) {
    DropdownMenuItemFlatLayout(
        modifier = modifier
            .padding(
                horizontal = 8.dp,
                vertical = 1.dp,
            )
            .clip(MaterialTheme.shapes.medium)
            .then(
                if (action.selected) {
                    val background = MaterialTheme.colorScheme.selectedContainer
                    Modifier
                        .background(background)
                        .semantics { selected = true }
                } else {
                    Modifier
                }
            )
            .then(
                if (action.onClick != null) {
                    Modifier
                        .clickable {
                            action.onClick.invoke()
                            onDismissRequest()
                        }
                } else {
                    Modifier
                },
            )
            .minimumInteractiveComponentSize(),
    ) {
        val contentColor =
            if (action.selected) {
                val background = MaterialTheme.colorScheme.selectedContainer
                contentColorFor(background)
            } else if (action.danger) {
                MaterialTheme.colorScheme.danger
            } else {
                LocalContentColor.current
            }
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            FlatItemActionContent(
                action = action,
                compact = true,
            )
        }
    }
}

@Composable
fun DropdownScope.DropdownMenuItemFlatLayout(
    modifier: Modifier = Modifier,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .widthIn(max = DropdownMinWidth)
            .padding(
                horizontal = 8.dp,
                vertical = 4.dp,
            ),
        horizontalArrangement = horizontalArrangement,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
    }
}

@Composable
fun OptionsButton(
    actions: List<ContextItem> = emptyList(),
    modifier: Modifier = Modifier,
) {
    if (actions.isNotEmpty()) {
        OptionsButton(
            modifier = modifier,
            enabled = actions.isNotEmpty(),
        ) {
            actions.forEachIndexed { index, action ->
                DropdownMenuItemFlat(
                    action = action,
                )
            }
        }
    }
}

@Composable
fun OptionsButton(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector = Icons.Outlined.MoreVert,
    contentDescription: String? = null,
    content: @Composable DropdownScope.() -> Unit,
) {
    var isAutofillWindowShowing by remember {
        mutableStateOf(false)
    }

    if (!enabled) {
        // We can not autofill disabled text fields and we can not
        // tease user with it.
        isAutofillWindowShowing = false
    }

    // The anchor of the dropdown. It takes the size of the
    // button, so the caller's focus and layout modifiers act
    // on the button too.
    Box(
        modifier = modifier,
        propagateMinConstraints = true,
    ) {
        IconButton(
            enabled = enabled,
            onClick = {
                isAutofillWindowShowing = !isAutofillWindowShowing
            },
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
            )
        }
        // Inject the dropdown popup to the bottom of the
        // content.
        val onDismissRequest = {
            isAutofillWindowShowing = false
        }
        KeyguardDropdownMenu(
            expanded = isAutofillWindowShowing,
            onDismissRequest = onDismissRequest,
        ) {
            content(this)
        }
    }
}
