package com.artemchep.keyguard.design.catalog

import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import com.artemchep.keyguard.feature.home.settings.KgAction
import com.artemchep.keyguard.feature.home.settings.KgPicker
import com.artemchep.keyguard.feature.home.settings.KgSwitch
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.feature.home.vault.component.CheckboxItem
import com.artemchep.keyguard.feature.home.vault.component.FlatDropdownSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.ItemGroup
import com.artemchep.keyguard.feature.home.vault.component.LargeSection
import com.artemchep.keyguard.feature.home.vault.component.RadioItem
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.home.vault.component.SectionDivider
import com.artemchep.keyguard.feature.home.vault.component.SwitchItem
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.ui.Avatar
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.grid.GridCard
import com.artemchep.keyguard.ui.grid.GridCardContent
import com.artemchep.keyguard.ui.grid.ItemGrid
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.selectedContainer

private const val GROUP = "lists"

internal val listEntries = listOf(
    CatalogEntry("section", GROUP, "Name a group of rows, or separate two parts of a screen.") { SectionSample() },
    CatalogEntry("list-item", GROUP, "A row with a title, a text and an icon.") { ListItemSample() },
    CatalogEntry("list-group", GROUP, "Rows that belong together share one rounded block.") { ListGroupSample() },
    CatalogEntry("list-dropdown", GROUP, "A row that opens a menu to pick a value.") { ListDropdownSample() },
    CatalogEntry("list-toggle", GROUP, "A row to turn on, to check or to pick.") { ListToggleSample() },
    CatalogEntry("settings-rows", GROUP, "Rows of a settings pane.") { SettingsRowsSample() },
    CatalogEntry("grid-cards", GROUP, "A few equal choices that deserve more than a row.") { GridCardsSample() },
    CatalogEntry("list-with-grid", GROUP, "Rows and cards on one screen.") { ListWithGridSample() },
)

/** The options of a [FlatDropdownSimpleExpressive] or a `KgPicker`, the first one selected. */
internal fun sampleOptions(vararg titles: String): List<FlatItemAction> = titles
    .mapIndexed { index, title ->
        FlatItemAction(
            title = TextHolder.Value(title),
            selected = index == 0,
            onClick = {},
        )
    }

@Composable
private fun SectionSample() = CatalogPage {
    Section(text = "Security")
    FlatItemSimpleExpressive(title = { Text("A row below a named section") }, onClick = {})
    Section()
    FlatItemSimpleExpressive(title = { Text("A row after an unnamed section") }, onClick = {})
    SectionDivider()
    FlatItemSimpleExpressive(title = { Text("A row after a divider") }, onClick = {})
    LargeSection(
        text = "Large section",
        trailing = { Text("Optional") },
    )
    FlatItemSimpleExpressive(title = { Text("A row below a large section") }, onClick = {})
}

@Composable
private fun ListItemSample() = CatalogPage {
    FlatItemSimpleExpressive(
        title = { Text("Title only") },
        onClick = {},
    )
    FlatItemSimpleExpressive(
        leading = { IconBox(main = Icons.Outlined.Key) },
        title = { Text("Opens a screen") },
        text = { Text("The chevron tells that the row goes deeper") },
        trailing = { ChevronIcon() },
        onClick = {},
    )
    FlatItemSimpleExpressive(
        leading = { IconBox(main = Icons.Outlined.Block) },
        title = { Text("Disabled") },
        text = { Text("Dimmed, pass enabled = false") },
        enabled = false,
    )
    FlatItemSimpleExpressive(
        backgroundColor = MaterialTheme.colorScheme.selectedContainer,
        leading = { IconBox(main = Icons.Outlined.Lock) },
        title = { Text("Open in the other pane") },
        text = { Text("selectedContainer as the background") },
        trailing = { ChevronIcon() },
        onClick = {},
    )
    // The layout variant takes any content. Set the lines a name can take.
    FlatItemLayoutExpressive(
        leading = {
            Avatar {
                Icon(Icons.Outlined.Language, contentDescription = null)
            }
        },
        content = {
            FlatItemTextContent(
                title = {
                    Text(
                        text = "accounts.a-rather-long-subdomain.example.com",
                        overflow = TextOverflow.Ellipsis,
                        maxLines = 1,
                    )
                },
                text = { Text("alice@example.com") },
            )
        },
        trailing = { ChevronIcon() },
        onClick = {},
    )
}

@Composable
private fun ListGroupSample() = CatalogPage {
    val group = listOf("First", "Second", "Third", "Fourth")
    Section(text = "Rows of one group")
    ItemGroup {
        group.forEachIndexed { index, title ->
            item(key = title) {
                FlatItemSimpleExpressive(
                    leading = { IconBox(main = Icons.Outlined.Key) },
                    title = { Text(title) },
                    text = { Text("Row ${index + 1} of ${group.size}") },
                    trailing = { ChevronIcon() },
                    onClick = {},
                )
            }
        }
    }
    Section(text = "A single row")
    FlatItemSimpleExpressive(
        title = { Text("Alone") },
        onClick = {},
    )
}

@Composable
private fun ListDropdownSample() = CatalogPage {
    ItemGroup {
        item {
            FlatDropdownSimpleExpressive(
                leading = { IconBox(main = Icons.Outlined.Schedule) },
                title = { Text("Lock after") },
                text = { Text("5 minutes") },
                dropdown = sampleOptions("5 minutes", "15 minutes", "1 hour"),
            )
        }
        item {
            FlatDropdownSimpleExpressive(
                leading = { IconBox(main = Icons.Outlined.Palette) },
                title = { Text("Theme") },
                text = { Text("Follow system settings") },
                dropdown = sampleOptions("Follow system settings", "Always dark", "Always light"),
            )
        }
    }
}

@Composable
private fun ListToggleSample() = CatalogPage {
    Section(text = "On or off")
    SwitchItem(
        leading = { IconBox(main = Icons.Outlined.Notifications) },
        title = { Text("Reminders") },
        text = { Text("A week before a key expires") },
        checked = true,
        onCheckedChange = {},
    )
    Section(text = "An option of a form")
    ItemGroup {
        item {
            CheckboxItem(title = { Text("Remember me") }, checked = true, onCheckedChange = {})
        }
        item {
            CheckboxItem(title = { Text("Cannot be changed") }, checked = true, onCheckedChange = null)
        }
    }
    Section(text = "One of a few")
    ItemGroup(Modifier.selectableGroup()) {
        item {
            RadioItem(title = { Text("Once") }, selected = false, onClick = {})
        }
        item {
            RadioItem(
                title = { Text("Until the vault locks") },
                text = { Text("Or after 8 hours") },
                selected = true,
                onClick = {},
            )
        }
    }
    Section(text = "Some of a few")
    ItemGroup {
        item {
            CheckboxItem(
                title = { Text("Select all") },
                boxAtEnd = true,
                checked = false,
                indeterminate = true,
                onCheckedChange = {},
            )
        }
        // With an icon the box is at the end on its own.
        listOf("Work" to true, "Personal" to false).forEach { (title, checked) ->
            item(key = title) {
                CheckboxItem(
                    leading = { IconBox(main = Icons.Outlined.Key) },
                    title = { Text(title) },
                    checked = checked,
                    onCheckedChange = {},
                )
            }
        }
    }
}

@Composable
private fun SettingsRowsSample() = CatalogPage {
    val components = LocalSettingPaneComponents.current
    ItemGroup {
        item {
            components.KgSwitch(
                icon = Icons.Outlined.Lock,
                title = "Lock after a reboot",
                text = "Lock the vault when the device restarts",
                checked = true,
                onCheckedChange = {},
            )
        }
        item {
            components.KgPicker(
                icon = Icons.Outlined.Schedule,
                title = "Lock after a delay",
                text = "5 minutes",
                dropdown = sampleOptions("5 minutes", "15 minutes", "1 hour"),
            )
        }
        item {
            components.KgSwitch(
                icon = Icons.Outlined.Notifications,
                title = "Not available",
                checked = false,
                onCheckedChange = null,
            )
        }
        item {
            components.KgAction(
                icon = Icons.Outlined.Key,
                title = "Change app password",
                trailing = { ChevronIcon() },
                onClick = {},
            )
        }
    }
}

@Composable
private fun GridCardsSample() = CatalogPage {
    ItemGrid {
        SampleCard(Icons.Outlined.Lock, "Encrypt", "Text or a file for one or more keys")
        SampleCard(Icons.Outlined.LockOpen, "Decrypt", "With a key from the vault")
        SampleCard(Icons.Outlined.Draw, "Sign", "Show that a text or a file comes from you, with a detached signature")
        SampleCard(Icons.Outlined.Verified, "Verify", "Check a signature")
    }
}

/** The grid has the outer padding of a row, so nothing here sets one. */
@Composable
private fun ListWithGridSample() = CatalogPage {
    Section(text = "Keys")
    ItemGroup {
        item { SampleRow(Icons.Outlined.Key, "Work", "Expires in 3 days") }
        item { SampleRow(Icons.Outlined.Key, "Personal", "Does not expire") }
    }
    Section(text = "Tools")
    ItemGrid {
        SampleCard(Icons.Outlined.Lock, "Encrypt", "Text or a file for one or more keys")
        SampleCard(Icons.Outlined.Draw, "Sign", "With a detached signature")
        SampleCard(Icons.Outlined.Verified, "Verify", "Check a signature")
    }
    Section()
    SampleRow(Icons.Outlined.Notifications, "Reminders", "A week before a key expires")
}

@Composable
private fun SampleRow(
    icon: ImageVector,
    title: String,
    text: String,
) {
    FlatItemSimpleExpressive(
        leading = { IconBox(main = icon) },
        title = { Text(title) },
        text = { Text(text) },
        trailing = { ChevronIcon() },
        onClick = {},
    )
}

@Composable
private fun SampleCard(
    icon: ImageVector,
    title: String,
    text: String,
) {
    GridCard(onClick = {}) {
        GridCardContent(
            leading = {
                Avatar {
                    Icon(imageVector = icon, contentDescription = null)
                }
            },
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = LocalContentColor.current.combineAlpha(MediumEmphasisAlpha),
            )
        }
    }
}
