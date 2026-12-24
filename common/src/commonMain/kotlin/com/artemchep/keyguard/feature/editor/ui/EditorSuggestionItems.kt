package com.artemchep.keyguard.feature.editor.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.DropdownMenuItemFlat
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.KeyguardDropdownMenu
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.util.DividerColor

@OptIn(ExperimentalLayoutApi::class)
@Composable
context(editorScope: EditorScreenScope)
internal fun SuggestionItem(
    modifier: Modifier = Modifier,
    item: EditorItem.Suggestion,
) {
    val state by item.state.collectAsState()
    FlowRow(
        modifier = modifier
            .padding(horizontal = Dimens.contentPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        state.items.forEach { item ->
            key(item.key) {
                SuggestionItemChip(
                    item = item,
                )
            }
        }
    }
}

@Composable
private fun SuggestionItemChip(
    modifier: Modifier = Modifier,
    item: EditorItem.Suggestion.Item,
) {
    val backgroundColor =
        if (item.selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
    Surface(
        modifier = modifier,
        border = if (item.selected) null else BorderStroke(0.dp, DividerColor),
        color = backgroundColor,
        shape = MaterialTheme.shapes.small,
    ) {
        val contentColor = LocalContentColor.current
            .let { color ->
                if (item.onClick != null) {
                    color // enabled
                } else {
                    color.combineAlpha(DisabledEmphasisAlpha)
                }
            }
        CompositionLocalProvider(
            LocalContentColor provides contentColor,
        ) {
            Column(
                modifier = Modifier
                    .then(
                        if (item.onClick != null) {
                            Modifier
                                .clickable(role = Role.Button) {
                                    item.onClick.invoke()
                                }
                        } else {
                            Modifier
                        },
                    )
                    .padding(
                        horizontal = 12.dp,
                        vertical = 8.dp,
                    ),
            ) {
                Text(
                    text = item.text,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = item.source,
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalContentColor.current
                        .combineAlpha(MediumEmphasisAlpha),
                )
            }
        }
    }
}

@Composable
context(editorScope: EditorScreenScope)
internal fun AddRowItem(
    modifier: Modifier = Modifier,
    item: EditorItem.AddRow,
) = Column(
    modifier = modifier,
) {
    AddButton(
        modifier = modifier,
        text = item.text,
        actions = item.actions.asContextItems(),
    )
}

/**
 * A tonal button that adds an item: runs the only action
 * right away, or shows a menu of the [actions].
 */
@Composable
internal fun AddButton(
    modifier: Modifier = Modifier,
    text: String,
    actions: List<ContextItem>,
    enabled: Boolean = true,
) {
    val dropdownShownState = remember { mutableStateOf(false) }
    if (actions.isEmpty()) {
        dropdownShownState.value = false
    }

    // Inject the dropdown popup to the bottom of the
    // content.
    val onDismissRequest = remember(dropdownShownState) {
        // lambda
        {
            dropdownShownState.value = false
        }
    }
    Button(
        modifier = modifier
            .padding(top = 8.dp)
            .padding(horizontal = Dimens.buttonHorizontalPadding),
        enabled = enabled,
        onClick = {
            if (actions.size == 1) {
                run {
                    val action = actions
                        .firstNotNullOfOrNull { it as? FlatItemAction }
                    action?.onClick?.invoke()
                    return@Button
                }
            }

            dropdownShownState.value = true
        },
        colors = ButtonDefaults.filledTonalButtonColors(),
        elevation = ButtonDefaults.filledTonalButtonElevation(),
    ) {
        Icon(
            modifier = Modifier
                .size(ButtonDefaults.IconSize),
            imageVector = Icons.Outlined.Add,
            contentDescription = null,
        )
        Spacer(
            modifier = Modifier
                .width(ButtonDefaults.IconSpacing),
        )
        Text(
            text = text,
        )

        KeyguardDropdownMenu(
            expanded = dropdownShownState.value,
            onDismissRequest = onDismissRequest,
        ) {
            actions.forEachIndexed { index, action ->
                DropdownMenuItemFlat(
                    action = action,
                )
            }
        }
    }
}

//
// Ownership
//
