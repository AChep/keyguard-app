@file:OptIn(ExperimentalMaterial3Api::class)

package com.artemchep.keyguard.design.catalog

import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.ItemGroup
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.home.vault.component.itemGroup
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.ui.ScaffoldColumn
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.SmallToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import com.artemchep.keyguard.ui.wizard.WizardBackButton
import com.artemchep.keyguard.ui.wizard.WizardBottomBar
import com.artemchep.keyguard.ui.wizard.WizardChoice
import com.artemchep.keyguard.ui.wizard.WizardHeader
import com.artemchep.keyguard.ui.wizard.WizardScaffold

private const val GROUP = "screens"

internal val screenEntries = listOf(
    CatalogEntry("scaffold-lazy-column", GROUP, "A screen with a list, at most 768 dp.") { ScaffoldLazyColumnSample() },
    CatalogEntry("scaffold-column", GROUP, "A screen with fixed content, 768 dp wide at most.") {
        ScaffoldColumnSample()
    },
    CatalogEntry("wizard", GROUP, "A flow of steps with one decision each.") { WizardSample() },
)

@Composable
private fun ScaffoldLazyColumnSample() {
    val scrollBehavior = ToolbarBehavior.behavior()
    ScaffoldLazyColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = { Text("LargeToolbar") },
                navigationIcon = { NavigationIcon() },
                actions = {
                    IconButton(onClick = {}) {
                        Icon(Icons.Outlined.MoreVert, contentDescription = "More")
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) {
        val rows = List(30) { "Row ${it + 1}" }
        item("section") {
            Section(text = "Rows")
        }
        itemGroup(rows, key = { it }) { row ->
            FlatItemSimpleExpressive(
                title = { Text(row) },
                trailing = { ChevronIcon() },
                onClick = {},
            )
        }
    }
}

@Composable
private fun ScaffoldColumnSample() {
    val scrollBehavior = ToolbarBehavior.behavior()
    ScaffoldColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            SmallToolbar(
                title = { Text("SmallToolbar") },
                navigationIcon = { NavigationIcon() },
                scrollBehavior = scrollBehavior,
            )
        },
    ) {
        FlatItemSimpleExpressive(
            title = { Text("The content stops at 768 dp and stays at the start") },
            onClick = {},
        )
        FieldNote("Bare text starts at textHorizontalPadding.")
    }
}

@Composable
private fun WizardSample() {
    WizardScaffold(
        title = "Automatic backups",
        step = 1,
        navigationIcon = { WizardBackButton(onBack = {}) },
        bottomBar = { WizardBottomBar(text = "Continue", onClick = {}) },
    ) { step ->
        WizardHeader(
            stepNumber = step,
            stepCount = 4,
            title = "Choose a destination",
            detail = "Keyguard saves the backups there after each change.",
        )
        ItemGroup(Modifier.selectableGroup()) {
            item { WizardChoice("Local folder", Icons.Outlined.Folder, selected = true) {} }
            item { WizardChoice("WebDAV", Icons.Outlined.Cloud, selected = false) {} }
            item { WizardChoice("Network share", Icons.Outlined.Share, selected = false) {} }
        }
    }
}
