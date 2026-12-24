@file:OptIn(ExperimentalMaterial3Api::class)

package com.artemchep.keyguard.design.catalog

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.NavAnimation
import com.artemchep.keyguard.common.usecase.GetAllowTwoPanelLayoutInLandscape
import com.artemchep.keyguard.common.usecase.GetAllowTwoPanelLayoutInPortrait
import com.artemchep.keyguard.common.usecase.GetNavAnimation
import com.artemchep.keyguard.feature.dialog.Dialog
import com.artemchep.keyguard.feature.home.HomeLayout
import com.artemchep.keyguard.feature.home.LocalHomeLayout
import com.artemchep.keyguard.feature.home.settings.KgAction
import com.artemchep.keyguard.feature.home.settings.KgPicker
import com.artemchep.keyguard.feature.home.settings.KgSwitch
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.feature.home.vault.component.FlatDropdownSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.ItemGroup
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.home.vault.component.SwitchItem
import com.artemchep.keyguard.feature.home.vault.component.itemGroup
import com.artemchep.keyguard.feature.navigation.LocalNavigationNodeVisualStack
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.feature.twopane.LocalHasDetailPane
import com.artemchep.keyguard.feature.twopane.TwoPaneLayout
import com.artemchep.keyguard.feature.twopane.TwoPaneScaffold
import com.artemchep.keyguard.ui.Avatar
import com.artemchep.keyguard.ui.DefaultFab
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.FlatSimpleNote
import com.artemchep.keyguard.ui.FlatTextField
import com.artemchep.keyguard.ui.PasswordFlatTextField
import com.artemchep.keyguard.ui.ScaffoldColumn
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.UrlFlatTextField
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.screenMaxWidthCompact
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.selectedContainer
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.koin.compose.KoinContext
import org.koin.core.Koin
import org.koin.dsl.module

private const val GROUP = "templates"

internal val templateEntries = listOf(
    CatalogEntry("template-list", GROUP, "A whole list screen. Real one: WordlistListScreen.") { ListTemplate() },
    CatalogEntry("template-form", GROUP, "A whole form screen. Real one: S3SettingsScreen.") { FormTemplate() },
    CatalogEntry("template-settings", GROUP, "A whole settings screen. Real one: SettingPaneContent.") {
        SettingsTemplate()
    },
    CatalogEntry("template-dialog", GROUP, "A whole dialog. Real one: ConfirmationScreen.") { DialogTemplate() },
    CatalogEntry("template-two-pane", GROUP, "A list next to its details. Real one: WordlistsScreen.") {
        TwoPaneTemplate()
    },
)

private class Wordlist(
    val name: String,
    val words: String,
)

private val wordlists = listOf(
    Wordlist("EFF long wordlist", "7776 words"),
    Wordlist("EFF short wordlist", "1296 words"),
    Wordlist("Ukrainian", "2048 words"),
    Wordlist("Company names that nobody else would ever guess", "312 words"),
)

private val words = listOf("abacus", "abdomen", "abdominal", "abide", "abiding", "ability", "ablaze", "able")

@Composable
private fun ListTemplate() {
    val scrollBehavior = ToolbarBehavior.behavior()
    ScaffoldLazyColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = { Text("Wordlists") },
                navigationIcon = { NavigationIcon() },
                actions = {
                    IconButton(onClick = {}) {
                        Icon(Icons.AutoMirrored.Outlined.HelpOutline, contentDescription = "Help")
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionState = remember { mutableStateOf(FabState(onClick = {}, model = null)) },
        floatingActionButton = {
            DefaultFab(
                icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                text = { Text("Add") },
            )
        },
    ) {
        itemGroup(wordlists, key = { it.name }) { item ->
            WordlistRow(
                item = item,
                // On a wide window the details of the open row are in the other pane.
                open = item == wordlists.first() && LocalHasDetailPane.current,
            )
        }
    }
}

@Composable
private fun WordlistRow(
    item: Wordlist,
    open: Boolean,
) {
    FlatItemSimpleExpressive(
        backgroundColor = if (open) MaterialTheme.colorScheme.selectedContainer else Color.Unspecified,
        leading = {
            Avatar {
                Icon(Icons.Outlined.Book, contentDescription = null)
            }
        },
        title = { Text(item.name) },
        text = { Text(item.words) },
        trailing = { ChevronIcon() },
        onClick = {},
    )
}

@Composable
private fun WordsTemplate(wordlist: Wordlist) {
    val scrollBehavior = ToolbarBehavior.behavior()
    ScaffoldLazyColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = { Text(wordlist.name) },
                navigationIcon = { NavigationIcon() },
                scrollBehavior = scrollBehavior,
            )
        },
    ) {
        itemGroup(words, key = { it }) { word ->
            FlatDropdownSimpleExpressive(
                title = { Text(word) },
                dropdown = sampleOptions("Copy"),
            )
        }
    }
}

@Composable
private fun FormTemplate() {
    val scrollBehavior = ToolbarBehavior.behavior()
    ScaffoldColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = { Text("WebDAV") },
                navigationIcon = { NavigationIcon() },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionState = remember { mutableStateOf(FabState(onClick = {}, model = null)) },
        floatingActionButton = {
            DefaultFab(
                icon = { Icon(Icons.Outlined.Save, contentDescription = null) },
                text = { Text("Save") },
            )
        },
    ) {
        FormFields()
        Spacer(Modifier.height(16.dp))
        SwitchItem(
            title = { Text("Trust any certificate") },
            text = { Text("For a server with a self-signed certificate") },
            checked = false,
            onCheckedChange = {},
        )
        Spacer(Modifier.height(16.dp))
        FlatSimpleNote(
            type = SimpleNote.Type.WARNING,
            title = "The address is not encrypted",
            text = "Anyone on the network can read your password. Use https.",
        )
    }
}

@Composable
private fun ColumnScope.FormFields() {
    val modifier = Modifier.padding(horizontal = Dimens.fieldHorizontalPadding)
    UrlFlatTextField(
        modifier = modifier,
        label = "Address",
        value = sampleField(text = "http://nas.local/dav"),
    )
    FieldNote("The folder on the server where Keyguard keeps the file.")
    ItemGroup {
        item {
            FlatTextField(
                modifier = modifier,
                label = "Username",
                value = sampleField(text = "alice"),
                singleLine = true,
            )
        }
        item {
            Spacer(Modifier.height(3.dp))
            PasswordFlatTextField(modifier = modifier, value = sampleField(text = "correct horse"))
        }
    }
}

@Composable
private fun SettingsTemplate() {
    val scrollBehavior = ToolbarBehavior.behavior()
    ScaffoldLazyColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = { Text("Security") },
                navigationIcon = { NavigationIcon() },
                scrollBehavior = scrollBehavior,
            )
        },
    ) {
        item("lock") {
            LockRows()
        }
        item("clipboard.section") {
            Section(text = "Clipboard")
        }
        item("clipboard") {
            ClipboardRows()
        }
        item("vault.section") {
            Section()
        }
        item("vault") {
            LocalSettingPaneComponents.current.KgAction(
                icon = Icons.Outlined.Key,
                title = "Change app password",
                trailing = { ChevronIcon() },
                onClick = {},
            )
        }
    }
}

@Composable
private fun LockRows() {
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
    }
}

@Composable
private fun ClipboardRows() {
    val components = LocalSettingPaneComponents.current
    ItemGroup {
        item {
            components.KgPicker(
                icon = Icons.Outlined.ContentPaste,
                title = "Clear the clipboard",
                text = "After 30 seconds",
                dropdown = sampleOptions("After 30 seconds", "Never"),
            )
        }
        item {
            components.KgSwitch(
                icon = Icons.Outlined.Visibility,
                title = "Conceal copied values",
                checked = false,
                onCheckedChange = {},
            )
        }
    }
}

@Composable
private fun DialogTemplate() {
    Dialog(
        icon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
        title = { Text("Delete the wordlist?") },
        content = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    modifier = Modifier.padding(horizontal = Dimens.horizontalPadding),
                    text = "Passwords that you made with this wordlist do not change.",
                )
            }
        },
        actions = {
            TextButton(onClick = {}) { Text("Cancel") }
            TextButton(onClick = {}) { Text("Delete") }
        },
    )
}

@Composable
private fun TwoPaneTemplate() {
    val koin = remember {
        val module = module {
            single<GetAllowTwoPanelLayoutInLandscape> { AllowTwoPanes }
            single<GetAllowTwoPanelLayoutInPortrait> { AllowTwoPanes }
            single<GetNavAnimation> { NoNavAnimation }
        }
        Koin().apply { loadModules(listOf(module)) }
    }
    KoinContext(koin) {
        CompositionLocalProvider(LocalHomeLayout provides HomeLayout.Horizontal) {
            TwoPaneScaffold(detailPaneMaxWidth = screenMaxWidthCompact) {
                // On a wide window the details are the first screen of their pane.
                val detailStack = LocalNavigationNodeVisualStack.current
                    .takeUnless { tabletUi }
                    ?: persistentListOf()
                TwoPaneLayout(
                    masterPane = { ListTemplate() },
                    detailPane = {
                        CompositionLocalProvider(LocalNavigationNodeVisualStack provides detailStack) {
                            WordsTemplate(wordlists.first())
                        }
                    },
                )
            }
        }
    }
}

private object AllowTwoPanes :
    GetAllowTwoPanelLayoutInLandscape,
    GetAllowTwoPanelLayoutInPortrait {
    override fun invoke(): StateFlow<Boolean> = MutableStateFlow(true)
}

private object NoNavAnimation : GetNavAnimation {
    override fun invoke(): StateFlow<NavAnimation> = MutableStateFlow(NavAnimation.DISABLED)
}
