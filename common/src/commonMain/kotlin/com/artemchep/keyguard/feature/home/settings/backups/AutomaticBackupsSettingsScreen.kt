package com.artemchep.keyguard.feature.home.settings.backups

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.tooling.preview.Preview
import com.artemchep.keyguard.common.model.fold
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.util.int
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.feature.navigation.LocalNavigationEntry
import com.artemchep.keyguard.feature.navigation.NavigationEntryImpl
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.DefaultFab
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.KeyguardLoadingIndicator
import com.artemchep.keyguard.ui.RequestLazyListScrollOnRevision
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.focus.rememberListFocus
import com.artemchep.keyguard.ui.skeleton.skeletonItems
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

@Composable
fun AutomaticBackupsSettingsScreen() {
    val dateFormatter = koinInject<DateFormatter>()
    val state = produceAutomaticBackupsSettingsScreenState()
    state.fold(
        ifLoading = {
            AutomaticBackupsSettingsLoadingContent()
        },
        ifOk = { okState ->
            AutomaticBackupsSettingsContent(
                state = okState,
                dateFormatter = dateFormatter,
            )
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AutomaticBackupsSettingsLoadingContent() {
    val scrollBehavior = ToolbarBehavior.behavior()
    ScaffoldLazyColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = {
                    Text(
                        text = stringResource(Res.string.settings_automatic_backups_header_title),
                    )
                },
                navigationIcon = {
                    NavigationIcon()
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) {
        skeletonItems()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AutomaticBackupsSettingsContent(
    state: AutomaticBackupsSettingsState,
    dateFormatter: DateFormatter,
) {
    val setupSectionTitle =
        stringResource(Res.string.pref_section_automatic_backups_setup_title)
    val automationSectionTitle =
        stringResource(Res.string.pref_section_automatic_backups_automation_title)
    val managementSectionTitle =
        stringResource(Res.string.pref_section_automatic_backups_management_title)

    val scrollBehavior = ToolbarBehavior.behavior()
    val isSupported = CurrentPlatform is Platform.Desktop ||
            CurrentPlatform is Platform.Mobile.Android
    val components = LocalSettingPaneComponents.current

    val isBackupRunning = state.status.currentRun != null
    val fabState = if (state.config.enabled && isSupported && !state.needsSetup) {
        FabState(
            onClick = state.onRunNow.takeIf {
                state.config.canRun() && !isBackupRunning
            },
            model = state.status.currentRun,
        )
    } else {
        null
    }

    val listState = remember {
        LazyListState(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffset = 0,
        )
    }

    RequestLazyListScrollOnRevision(
        listState = listState,
        revision = state.config.enabled.int,
    )

    val configExpanded = remember(state.config.enabled) {
        mutableStateOf(false)
    }
    val statusExpanded = remember(state.config.enabled) {
        mutableStateOf(false)
    }
    val items = automaticBackupsListItems {
        if (state.needsSetup) {
            item("setup.verify") {
                Text(
                    modifier = Modifier.padding(Dimens.horizontalPadding),
                    text = stringResource(Res.string.pref_item_automatic_backups_setup_again),
                )
            }
            item("setup.disable") {
                DisableAutomaticBackupsAction(state.onDisableClick)
            }
        }
        if (state.config.enabled && !state.needsSetup) {
            AutomaticBackupsEnabledContent(
                state = state,
                dateFormatter = dateFormatter,
                configExpanded = configExpanded,
                statusExpanded = statusExpanded,
                automationSectionTitle = automationSectionTitle,
                managementSectionTitle = managementSectionTitle,
                components = components,
            )
        } else {
            automaticBackupsDisabledContent(
                onSetupClick = state.onSetupClick,
                isSupported = isSupported,
                setupSectionTitle = setupSectionTitle,
                components = components,
            )
        }
    }
    val focus = rememberListFocus(
        listState = listState,
        listKeys = items.map { it.key },
        focusFirstOnEnter = true,
    )
    ScaffoldLazyColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        floatingActionState = rememberUpdatedState(fabState),
        floatingActionButton = {
            DefaultFab(
                icon = {
                    Crossfade(
                        targetState = isBackupRunning,
                    ) { isLoading ->
                        if (isLoading) {
                            KeyguardLoadingIndicator()
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.PlayArrow,
                                contentDescription = null,
                            )
                        }
                    }
                },
                text = {
                    Text(
                        text = stringResource(Res.string.pref_item_automatic_backups_run_now_title),
                    )
                },
            )
        },
        topBar = {
            LargeToolbar(
                title = {
                    Text(
                        text = stringResource(Res.string.settings_automatic_backups_header_title),
                    )
                },
                navigationIcon = {
                    NavigationIcon()
                },
                scrollBehavior = scrollBehavior,
            )
        },
        listModifier = focus.listModifier,
        listState = listState,
        contentFocus = focus.rememberScaffoldContentFocus(),
    ) {
        items(
            items = items,
            key = { item -> item.key },
        ) { item ->
            // A column stacks the content like a lazy item does.
            Column(
                modifier = focus.target(item.key),
            ) {
                item.content()
            }
        }
    }
}

@Composable
private fun AutomaticBackupsSettingsPreview(
    state: AutomaticBackupsSettingsState = AutomaticBackupsPreviewData.settings(),
    dark: Boolean = false,
) {
    AutomaticBackupsPreview(dark = dark) {
        // The list keeps its focus in a navigation entry.
        val scope = rememberCoroutineScope()
        val entry = remember(scope) {
            NavigationEntryImpl(
                source = "preview",
                parent = scope,
                id = "automatic_backups",
                route = AutomaticBackupsSettingsRoute,
            )
        }
        CompositionLocalProvider(
            LocalNavigationEntry provides entry,
        ) {
            AutomaticBackupsSettingsContent(
                state = state,
                dateFormatter = AutomaticBackupsPreviewData.dateFormatter,
            )
        }
    }
}

@Preview(name = "Settings — setup landing", group = "Backup settings", widthDp = 390, heightDp = 844)
@Composable
internal fun AutomaticBackupsSettingsDisabledPreview() {
    AutomaticBackupsSettingsPreview(state = AutomaticBackupsPreviewData.settings(enabled = false))
}

@Preview(name = "Settings — enabled", group = "Backup settings", widthDp = 390, heightDp = 844)
@Composable
internal fun AutomaticBackupsSettingsEnabledPreview() {
    AutomaticBackupsSettingsPreview()
}

@Preview(name = "Settings — upgrade available, dark", group = "Backup settings", widthDp = 390, heightDp = 844)
@Composable
internal fun AutomaticBackupsSettingsDarkPreview() {
    AutomaticBackupsSettingsPreview(
        state = AutomaticBackupsPreviewData.settings().copy(
            canUpgradeEncryption = true,
            onUpgradeEncryption = {},
        ),
        dark = true,
    )
}
