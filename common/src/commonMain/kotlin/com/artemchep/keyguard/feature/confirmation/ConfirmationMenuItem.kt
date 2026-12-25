package com.artemchep.keyguard.feature.confirmation

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.home.vault.component.FlatDropdownSimpleExpressive
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.ui.DropdownPill
import com.artemchep.keyguard.ui.EndOrBelowLayout
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.FlatItemTextContent

/** The [item] as one row: its title, the chosen option, and a menu of the options. */
@Composable
internal fun ConfirmationMenuItem(
    item: ConfirmationState.Item.EnumItem,
    menu: ConfirmationState.Item.EnumItem.Menu,
    modifier: Modifier = Modifier,
) {
    val chosen = item.items.firstOrNull { it.selected }?.title.orEmpty()
    FlatDropdownSimpleExpressive(
        modifier = modifier,
        // The row's content padding already aligns it with the dialog body.
        padding = PaddingValues(0.dp),
        backgroundColor = Color.Transparent,
        rowModifier = Modifier
            .semantics { role = Role.DropdownList },
        leading = item.leading?.let { leading ->
            // composable
            { leading() }
        },
        content = {
            EndOrBelowLayout(
                end = { DropdownPill(text = chosen, filled = !menu.empty) },
                keepWords = true,
                horizontalSpacing = 8.dp,
                verticalSpacing = 4.dp,
            ) {
                FlatItemTextContent(
                    title = {
                        Text(
                            text = item.title.orEmpty(),
                            fontWeight = FontWeight.SemiBold,
                        )
                    },
                    text = (item.description ?: item.doc?.text)?.let { text ->
                        // composable
                        { Text(text) }
                    },
                )
            }
        },
        dropdown = if (item.enabled) {
            item.items.map { option ->
                FlatItemAction(
                    id = option.key,
                    icon = option.icon,
                    title = TextHolder.Value(option.title),
                    text = option.text?.let(TextHolder::Value),
                    selected = option.selected,
                    onClick = option.onClick,
                )
            }
        } else {
            emptyList()
        },
        // The form already dims an item that is not enabled.
        enabled = true,
    )
}
