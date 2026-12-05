package com.artemchep.keyguard.feature.googledrive

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.AddToDrive
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.SwitchAccount
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.common.model.getShapeState
import com.artemchep.keyguard.feature.EmptyView
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.feature.remotepicker.RemotePickerError
import com.artemchep.keyguard.feature.s3.gap
import com.artemchep.keyguard.feature.s3.note
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.cancel
import com.artemchep.keyguard.res.database_name
import com.artemchep.keyguard.res.folder
import com.artemchep.keyguard.res.google_drive_settings_databases_empty
import com.artemchep.keyguard.res.google_drive_settings_databases_title
import com.artemchep.keyguard.res.google_drive_settings_folder_note
import com.artemchep.keyguard.res.google_drive_settings_folders_empty
import com.artemchep.keyguard.res.google_drive_settings_folders_title
import com.artemchep.keyguard.res.google_drive_settings_header_title
import com.artemchep.keyguard.res.google_drive_settings_note
import com.artemchep.keyguard.res.google_drive_settings_pick_file
import com.artemchep.keyguard.res.google_drive_settings_pick_file_text
import com.artemchep.keyguard.res.google_drive_settings_picker_waiting
import com.artemchep.keyguard.res.google_drive_settings_sign_in
import com.artemchep.keyguard.res.google_drive_settings_switch_account
import com.artemchep.keyguard.res.save
import com.artemchep.keyguard.ui.DefaultFab
import com.artemchep.keyguard.ui.FabScope
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.FlatTextField
import com.artemchep.keyguard.ui.KeyguardLoadingIndicator
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.skeleton.skeletonItems
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import org.jetbrains.compose.resources.stringResource

@Composable
fun GoogleDriveSettingsScreen(
    route: GoogleDriveSettingsRoute,
    transmitter: RouteResultTransmitter<GoogleDriveSettingsResult>,
) {
    val state = produceGoogleDriveSettingsState(
        route = route,
        transmitter = transmitter,
    )
    state.prompt?.let { prompt ->
        GoogleAuthorizationEffect(prompt)
    }
    state.picker?.let { picker ->
        GoogleDrivePickerEffect(picker)
    }
    GoogleDriveSettingsContent(
        state = state,
        mode = route.args.mode(),
    )
}

@Composable
private fun GoogleDriveSettingsContent(
    state: GoogleDriveSettingsState,
    mode: GoogleDriveSettingsMode,
) {
    val scrollBehavior = ToolbarBehavior.behavior()
    // An existing database is opened by tapping it.
    val fabState = FabState(
        onClick = state.onSave,
        model = null,
    ).takeUnless { mode == GoogleDriveSettingsMode.OpenDatabase }
    ScaffoldLazyColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        floatingActionState = rememberUpdatedState(fabState),
        floatingActionButton = {
            GoogleDriveSettingsFab()
        },
        topBar = {
            LargeToolbar(
                title = {
                    Text(
                        text = stringResource(Res.string.google_drive_settings_header_title),
                    )
                },
                navigationIcon = {
                    NavigationIcon()
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) {
        note("note") {
            stringResource(Res.string.google_drive_settings_note)
        }
        googleDriveAccountItem(state.account)
        googleDriveBrowserItem(state)
        googleDriveNameItems(state)
        googleDriveListItems(state.items, mode)
        item("bottom.spacer") {
            Spacer(
                modifier = Modifier
                    .height(80.dp),
            )
        }
    }
}

@Composable
private fun FabScope.GoogleDriveSettingsFab() {
    // Like WebDAV and S3, this only saves the location: a new database is
    // created when the account signs in.
    DefaultFab(
        icon = {
            Icon(
                imageVector = Icons.Outlined.Save,
                contentDescription = null,
            )
        },
        text = {
            Text(
                text = stringResource(Res.string.save),
            )
        },
    )
}

private fun LazyListScope.googleDriveAccountItem(
    account: GoogleDriveSettingsState.Account,
) {
    item("account") {
        when (account) {
            is GoogleDriveSettingsState.Account.SignedOut -> Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Button(
                    onClick = { account.onSignIn?.invoke() },
                    enabled = account.onSignIn != null,
                ) {
                    Text(
                        text = stringResource(Res.string.google_drive_settings_sign_in),
                    )
                }
            }

            is GoogleDriveSettingsState.Account.SignedIn -> FlatItemSimpleExpressive(
                leading = {
                    Icon(
                        imageVector = Icons.Outlined.AccountCircle,
                        contentDescription = null,
                    )
                },
                title = {
                    Text(
                        text = account.displayName ?: account.email.orEmpty(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                text = account.email
                    ?.takeIf { account.displayName != null }
                    ?.let { email ->
                        {
                            Text(
                                text = email,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                trailing = {
                    IconButton(
                        onClick = { account.onSwitch?.invoke() },
                        enabled = account.onSwitch != null,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.SwitchAccount,
                            contentDescription = stringResource(Res.string.google_drive_settings_switch_account),
                        )
                    }
                },
                // The row itself has no action, but it should not look
                // disabled: only its switch account button acts.
                enabled = true,
            )
        }
    }
}

/**
 * Google's file picker, which opens a database that Keyguard did not create,
 * or a sign-in, while either waits for the browser.
 */
private fun LazyListScope.googleDriveBrowserItem(
    state: GoogleDriveSettingsState,
) {
    // A sign-in and the picker never wait at the same time.
    val onCancel = state.picker?.onCancel ?: state.onCancelSignIn
    val onPick = state.onPick
    if (onCancel == null && onPick == null) {
        return
    }
    item("browser.spacer") {
        Spacer(
            modifier = Modifier
                .height(8.dp),
        )
    }
    item("browser") {
        if (onCancel != null) {
            FlatItemSimpleExpressive(
                leading = {
                    KeyguardLoadingIndicator()
                },
                title = {
                    Text(
                        text = stringResource(Res.string.google_drive_settings_picker_waiting),
                    )
                },
                trailing = {
                    TextButton(
                        onClick = onCancel,
                    ) {
                        Text(
                            text = stringResource(Res.string.cancel),
                        )
                    }
                },
                enabled = true,
            )
        } else {
            FlatItemSimpleExpressive(
                leading = {
                    Icon(
                        imageVector = Icons.Outlined.AddToDrive,
                        contentDescription = null,
                    )
                },
                title = {
                    Text(
                        text = stringResource(Res.string.google_drive_settings_pick_file),
                    )
                },
                text = {
                    Text(
                        text = stringResource(Res.string.google_drive_settings_pick_file_text),
                    )
                },
                onClick = onPick,
            )
        }
    }
}

private fun LazyListScope.googleDriveNameItems(
    state: GoogleDriveSettingsState,
) {
    val folderName = state.folderName
        ?: return
    item("folder.spacer") {
        Spacer(
            modifier = Modifier
                .height(16.dp),
        )
    }
    val fileName = state.fileName
    item("folder") {
        FlatTextField(
            modifier = Modifier
                .padding(horizontal = Dimens.fieldHorizontalPadding),
            label = stringResource(Res.string.folder),
            value = folderName,
            shapeState = if (fileName != null) ShapeState.START else ShapeState.ALL,
            singleLine = true,
            clearButton = true,
        )
    }
    if (fileName != null) {
        gap("file.gap")
        item("file") {
            FlatTextField(
                modifier = Modifier
                    .padding(horizontal = Dimens.fieldHorizontalPadding),
                label = stringResource(Res.string.database_name),
                value = fileName,
                shapeState = ShapeState.END,
                singleLine = true,
                clearButton = true,
            )
        }
    }
    note("folder.note") {
        stringResource(Res.string.google_drive_settings_folder_note)
    }
}

private fun LazyListScope.googleDriveListItems(
    items: GoogleDriveSettingsState.Items,
    mode: GoogleDriveSettingsMode,
) {
    val isDatabase = mode == GoogleDriveSettingsMode.OpenDatabase
    when (items) {
        GoogleDriveSettingsState.Items.SignedOut -> return
        // The title shows only above items Keyguard created, so it does
        // not appear while they load, nor when there are none.
        GoogleDriveSettingsState.Items.Loading -> skeletonItems()

        is GoogleDriveSettingsState.Items.Failed -> {
            googleDriveListTitle(isDatabase)
            item("error") {
                RemotePickerError(message = items.message, onRetry = items.onRetry)
            }
        }

        is GoogleDriveSettingsState.Items.Loaded -> {
            if (items.items.isNotEmpty()) {
                googleDriveListTitle(isDatabase)
            }
            googleDriveLoadedItems(items.items, isDatabase)
        }
    }
}

private fun LazyListScope.googleDriveListTitle(
    isDatabase: Boolean,
) {
    item("list.title") {
        Section(
            text = stringResource(
                if (isDatabase) {
                    Res.string.google_drive_settings_databases_title
                } else {
                    Res.string.google_drive_settings_folders_title
                },
            ),
        )
    }
}

private fun LazyListScope.googleDriveLoadedItems(
    items: List<GoogleDriveSettingsState.Item>,
    isDatabase: Boolean,
) {
    if (items.isEmpty()) {
        item("empty") {
            EmptyView(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 32.dp),
                text = {
                    Text(
                        text = stringResource(
                            if (isDatabase) {
                                Res.string.google_drive_settings_databases_empty
                            } else {
                                Res.string.google_drive_settings_folders_empty
                            },
                        ),
                    )
                },
            )
        }
    }
    items(
        count = items.size,
        key = { index -> "item.${items[index].key}" },
    ) { index ->
        GoogleDriveItem(
            item = items[index],
            shapeState = getShapeState(items, index) { _, _ -> true },
        )
    }
}

@Composable
private fun GoogleDriveItem(
    item: GoogleDriveSettingsState.Item,
    shapeState: Int,
) {
    FlatItemSimpleExpressive(
        shapeState = shapeState,
        leading = {
            Icon(
                imageVector = if (item.isFolder) {
                    Icons.Outlined.Folder
                } else {
                    Icons.Outlined.Description
                },
                contentDescription = null,
            )
        },
        title = {
            Text(
                text = item.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = item.text?.let { text ->
            {
                Text(
                    text = text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        trailing = if (item.selected) {
            {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = null,
                )
            }
        } else {
            null
        },
        onClick = item.onClick,
    )
}
