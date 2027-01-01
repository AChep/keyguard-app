package com.artemchep.keyguard.feature.auth.nativeaccount.storage

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.core.store.bitwarden.NativeAttachmentDownloads
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountEmpty
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountLoadError
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountShowMore
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncState
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncState.Segment
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncStorage
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAttachmentDownloadSetting
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.home.vault.component.itemGroup
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.file_action_view_cipher_title
import com.artemchep.keyguard.res.native_storage_cache_empty
import com.artemchep.keyguard.res.native_storage_cache_help
import com.artemchep.keyguard.res.native_storage_clear
import com.artemchep.keyguard.res.native_storage_clear_file
import com.artemchep.keyguard.res.native_storage_failed
import com.artemchep.keyguard.res.native_storage_file_options
import com.artemchep.keyguard.res.native_storage_files_empty
import com.artemchep.keyguard.res.native_storage_files_more
import com.artemchep.keyguard.res.native_storage_files_title
import com.artemchep.keyguard.res.native_storage_unavailable
import com.artemchep.keyguard.res.storage_title
import com.artemchep.keyguard.ui.DefaultProgressBar
import com.artemchep.keyguard.ui.DropdownMenuItemFlat
import com.artemchep.keyguard.ui.EndOrBelowLayout
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.OptionsButton
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.skeleton.skeletonItems
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import com.artemchep.keyguard.ui.wizard.WizardPreview
import kotlinx.collections.immutable.persistentListOf
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun NativeStorageScreen(accountId: String) {
    NativeStorageContent(produceNativeStorageState(accountId))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NativeStorageContent(state: NativeStorageState) {
    val behavior = ToolbarBehavior.behavior()
    ScaffoldLazyColumn(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        topAppBarScrollBehavior = behavior,
        overlay = { DefaultProgressBar(visible = (state as? NativeStorageState.Content)?.busy == true) },
        topBar = {
            LargeToolbar(
                title = { Text(stringResource(Res.string.storage_title)) },
                navigationIcon = { NavigationIcon() },
                scrollBehavior = behavior,
            )
        },
    ) {
        when (state) {
            NativeStorageState.Loading -> skeletonItems()

            NativeStorageState.Unavailable -> item {
                NativeAccountEmpty(Res.string.native_storage_unavailable)
            }

            is NativeStorageState.Failed -> item {
                NativeAccountLoadError(Res.string.native_storage_failed, state.retry)
            }

            is NativeStorageState.Content -> storageItems(state)
        }
    }
}

private fun LazyListScope.storageItems(state: NativeStorageState.Content) {
    item("usage") { NativeAccountSyncStorage(state.usage, showDevice = true) }
    item("cache") {
        Section()
        FlatItemSimpleExpressive(
            contentColor = if (state.clear != null) MaterialTheme.colorScheme.primary else LocalContentColor.current,
            leading = { Icon(Icons.Outlined.CleaningServices, contentDescription = null) },
            title = { Text(stringResource(Res.string.native_storage_clear)) },
            text = {
                Text(
                    text = state.cache ?: stringResource(Res.string.native_storage_cache_empty),
                    color = if (state.clear != null) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
                    style = LocalTextStyle.current.withContentDirection(),
                )
            },
            onClick = state.clear,
        )
        Text(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Dimens.textHorizontalPadding, vertical = 8.dp),
            text = stringResource(Res.string.native_storage_cache_help),
            style = MaterialTheme.typography.bodySmall.withContentDirection(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    state.choose?.let { choose ->
        item("downloads") {
            Section()
            NativeAttachmentDownloadSetting(state.downloads, choose)
        }
    }
    item("title") {
        Section(
            modifier = Modifier.semantics { heading() },
            text = stringResource(Res.string.native_storage_files_title),
        )
    }
    if (state.files.isEmpty()) {
        item {
            NativeAccountEmpty(Res.string.native_storage_files_empty, largeArtwork = false)
        }
    }
    itemGroup(state.files, key = { it.id }) { file -> StorageFile(file) }
    state.more?.let { more ->
        item("more") {
            NativeAccountShowMore(Res.string.native_storage_files_more, more)
        }
    }
}

@Composable
private fun StorageFile(file: NativeStorageState.File) {
    val viewLabel = stringResource(Res.string.file_action_view_cipher_title)
    FlatItemSimpleExpressive(
        rowModifier = if (file.view != null) {
            Modifier.semantics { onClick(label = viewLabel, action = null) }
        } else {
            Modifier
        },
        leading = { Icon(Icons.Outlined.AttachFile, contentDescription = null) },
        title = {
            EndOrBelowLayout(
                keepWords = true,
                end = { Text(file.size, style = MaterialTheme.typography.labelLarge) },
            ) { Text(file.title) }
        },
        text = {
            val color = MaterialTheme.colorScheme.onSurfaceVariant
            file.item?.let { Text(it, color = color) }
            Text(
                modifier = Modifier.padding(top = 2.dp),
                text = file.text,
                style = MaterialTheme.typography.bodySmall.withContentDirection(),
                color = color,
            )
        },
        trailing = when {
            file.clear != null -> {
                { FileOptions(file.title, file.clear) }
            }

            file.view != null -> {
                {
                    // Reserve the same space as an options button so sizes share an end edge.
                    Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) { ChevronIcon() }
                }
            }

            else -> null
        },
        onClick = file.view,
        enabled = true,
    )
}

@Composable
private fun FileOptions(
    name: String,
    clear: () -> Unit,
) {
    OptionsButton(contentDescription = stringResource(Res.string.native_storage_file_options, name)) {
        DropdownMenuItemFlat(
            action = FlatItemAction(
                icon = Icons.Outlined.CleaningServices,
                title = Res.string.native_storage_clear_file.wrap(),
                onClick = clear,
            ),
        )
    }
}

@Preview
@Suppress("MagicNumber") // Sample attachment sizes in MiB.
@Composable
private fun NativeStoragePreview() {
    WizardPreview {
        fun size(mib: Long) = nativeStorageSize(mib * 1_048_576L)
        val usage = NativeAccountSyncState.Storage(
            total = size(61),
            segments = persistentListOf(
                Segment(NativeAccountSyncState.StorageKind.Items, 19, "Items & history", size(19)),
                Segment(NativeAccountSyncState.StorageKind.Files, 42, "Files", size(42)),
            ),
            elsewhere = "2 files are only on other devices · ${size(13)}",
        )
        NativeStorageContent(
            NativeStorageState.Content(
                usage = usage,
                downloads = NativeAttachmentDownloads.Default,
                choose = {},
                cache = "1 file · ${size(34)}",
                clear = {},
                files = listOf(
                    NativeStorageState.File(
                        "1",
                        "Trip.zip",
                        size(34),
                        "Temporary copy · Last used December 28, 2026, 11:42\u202fAM",
                        "Travel",
                        view = {},
                        clear = {},
                    ),
                    NativeStorageState.File(
                        "2",
                        "Policy.pdf",
                        size(8),
                        "Kept for offline use",
                        "Insurance",
                        view = {},
                        clear = null,
                    ),
                ),
                more = null,
            ),
        )
    }
}
