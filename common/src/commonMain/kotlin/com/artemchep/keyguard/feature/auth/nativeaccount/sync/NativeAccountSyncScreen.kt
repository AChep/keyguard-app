@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.fold
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.auth.keyguard.pairing.rememberMotionEnabled
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeActionMenu
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAddDevice
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.ItemGroup
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesInfoSection
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesStatus
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesStatusSkeleton
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardRelayItem
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardSyncRoute
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_conflicts_title
import com.artemchep.keyguard.res.native_storage_manage
import com.artemchep.keyguard.res.native_storage_section_title
import com.artemchep.keyguard.res.native_sync_add_device
import com.artemchep.keyguard.res.native_waiting_checking
import com.artemchep.keyguard.res.native_waiting_failed
import com.artemchep.keyguard.res.native_waiting_help
import com.artemchep.keyguard.res.native_waiting_other
import com.artemchep.keyguard.res.native_waiting_title
import com.artemchep.keyguard.res.sync
import com.artemchep.keyguard.res.syncstatus_status_syncing
import com.artemchep.keyguard.res.syncstatus_sync_now
import com.artemchep.keyguard.res.tag_items_count_plural
import com.artemchep.keyguard.ui.DefaultFab
import com.artemchep.keyguard.ui.FabScope
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.ScaffoldColumn
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.KeyguardConflicts
import com.artemchep.keyguard.ui.icons.SyncIcon
import com.artemchep.keyguard.ui.screenMaxWidth
import com.artemchep.keyguard.ui.time.SharedRelativeTimeClock
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import com.artemchep.keyguard.ui.wizard.WizardPreview
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun NativeAccountSyncScreen(accountId: String) {
    val loadableState = produceNativeAccountSyncScreenState(
        accountId = accountId,
    )
    NativeAccountSyncContent(
        loadableState = loadableState,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NativeAccountSyncContent(loadableState: Loadable<NativeAccountSyncState>) {
    val scrollBehavior = ToolbarBehavior.behavior()
    val state = loadableState.getOrNull()
    ScaffoldColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = {
                    Text(
                        text = stringResource(Res.string.sync),
                    )
                },
                navigationIcon = {
                    NavigationIcon()
                },
                scrollBehavior = scrollBehavior,
            )
        },
        // Sync now, which waits while a sync runs; none once this device can no longer sync.
        floatingActionState = rememberUpdatedState(
            newValue = state
                ?.takeIf { it.onSyncNow != null || it.syncing }
                ?.let { FabState(onClick = it.onSyncNow, model = null) },
        ),
        floatingActionButton = {
            SyncFab(syncing = state?.syncing == true)
        },
    ) {
        loadableState.fold(
            ifLoading = { KeyguardDevicesStatusSkeleton() },
            ifOk = { value ->
                SharedRelativeTimeClock {
                    NativeAccountSyncBody(state = value)
                }
            },
        )
    }
}

@Composable
internal fun FabScope.SyncFab(syncing: Boolean) {
    // Keep the action at the end of the capped content column on desktop.
    BoxWithConstraints {
        val inset = (maxWidth - screenMaxWidth).coerceAtLeast(0.dp)
        Box(Modifier.padding(end = inset)) {
            SyncFabContent(syncing)
        }
    }
}

@Composable
private fun FabScope.SyncFabContent(syncing: Boolean) {
    val label = stringResource(
        if (syncing) Res.string.syncstatus_status_syncing else Res.string.syncstatus_sync_now,
    )
    if (syncing) {
        // A non-interactive status has no ripple, elevation or click action.
        Surface(
            modifier = Modifier.clearAndSetSemantics {
                contentDescription = label
                disabled()
            },
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ) {
            Row(
                modifier = Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SyncIcon(rotating = rememberMotionEnabled())
                if (expanded.value) {
                    Spacer(Modifier.width(12.dp))
                    Text(label, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    } else {
        DefaultFab(
            modifier = Modifier.semantics { contentDescription = label },
            icon = { SyncIcon(rotating = false) },
            text = { Text(label) },
        )
    }
}

/**
 * The route, the headline, and the sections: the other devices with what waits to be sent to each,
 * the relay, the activity (the last check of the mailbox, and what waits here, each only where
 * there is something to say), what the account takes here, and how sync works.
 */
@Composable
private fun NativeAccountSyncBody(state: NativeAccountSyncState) {
    KeyguardDevicesStatus(
        title = state.title,
        text = state.text,
        detail = nativeSyncPeersText(state.peersText, state.lastExchangeAt),
        health = state.health,
    ) {
        KeyguardSyncRoute(state = state.route)
    }
    NativeAccountSyncItems(state)
    NativeAccountSyncAddDevice(add = state.addDevice)
    NativeAccountSyncDevices(
        devices = state.devices,
    )
    Spacer(Modifier.height(16.dp))
    val relay = state.relay
    KeyguardRelayItem(
        name = relay.name,
        onClick = state.onRelaySettings,
        health = relay.health,
        status = relay.status.takeUnless { it == state.title },
        error = relay.error.takeUnless { it == state.text },
        iconDescription = relay.status.takeIf { it == state.title },
    )
    NativeAccountSyncActivity(
        state = state,
    )
    val storage = state.storage
    if (storage != null) {
        Section(
            text = stringResource(Res.string.native_storage_section_title),
        )
        ItemGroup {
            item { NativeAccountSyncStorage(storage) }
            state.onManageStorage?.let { manage ->
                item {
                    FlatItemSimpleExpressive(
                        leading = { Icon(Icons.Outlined.Storage, contentDescription = null) },
                        title = { Text(stringResource(Res.string.native_storage_manage)) },
                        trailing = { ChevronIcon() },
                        onClick = manage,
                    )
                }
            }
            state.onAttachmentDownloadsChange?.let { change ->
                item { NativeAttachmentDownloadSetting(state.attachmentDownloads, change) }
            }
        }
    }
    KeyguardDevicesInfoSection(
        notes = state.notes,
    )
}

@Composable
private fun NativeAccountSyncItems(state: NativeAccountSyncState) {
    if (state.itemWaits != DItemWaits.None || state.conflictCount > 0) {
        ItemGroup {
            if (state.itemWaits != DItemWaits.None) {
                item { NativeAccountWaitingRow(state.itemWaits, state.onShowWaiting) }
            }
            if (state.conflictCount > 0) {
                item {
                    FlatItemSimpleExpressive(
                        leading = { Icon(Icons.Outlined.KeyguardConflicts, contentDescription = null) },
                        title = { Text(stringResource(Res.string.native_conflicts_title)) },
                        text = {
                            val count = state.conflictCount
                            Text(pluralStringResource(Res.plurals.tag_items_count_plural, count, count))
                        },
                        trailing = { ChevronIcon() },
                        onClick = state.onShowConflicts,
                    )
                }
            }
        }
    }
}

@Composable
private fun NativeAccountWaitingRow(
    waits: DItemWaits,
    onClick: (() -> Unit)?,
) {
    val title = when (waits) {
        DItemWaits.None -> return

        DItemWaits.Checking -> Res.string.native_waiting_checking

        DItemWaits.Unavailable -> Res.string.native_waiting_failed

        is DItemWaits.Waiting -> {
            if (waits.count > 0) Res.string.native_waiting_title else Res.string.native_waiting_other
        }
    }
    val description = when {
        waits !is DItemWaits.Waiting -> null
        waits.count == 0 -> stringResource(Res.string.native_waiting_help)
        else -> pluralStringResource(Res.plurals.tag_items_count_plural, waits.count, waits.count)
    }
    FlatItemSimpleExpressive(
        leading = { Icon(Icons.Outlined.Schedule, contentDescription = null) },
        title = { Text(stringResource(title)) },
        text = description?.let { { Text(it, style = LocalTextStyle.current.withContentDirection()) } },
        enabled = true,
        trailing = if (onClick != null) ({ ChevronIcon() }) else null,
        onClick = onClick,
    )
}

/** Adds the account to another device, under the headline of an account that has no other one. */
@Composable
private fun NativeAccountSyncAddDevice(add: NativeAddDevice?) {
    if (add == null) {
        return
    }
    Spacer(Modifier.height(8.dp))
    Box(
        modifier = Modifier
            .fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        NativeActionMenu(add.onClick, add.actions) { onClick ->
            FilledTonalButton(
                onClick = onClick,
            ) {
                Icon(
                    modifier = Modifier
                        .size(ButtonDefaults.IconSize),
                    imageVector = Icons.Outlined.Add,
                    contentDescription = null,
                )
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(
                    text = stringResource(Res.string.native_sync_add_device),
                )
            }
        }
    }
}

@Preview
@Composable
private fun NativeAccountSyncLoadingPreview() {
    WizardPreview {
        NativeAccountSyncContent(Loadable.Loading)
    }
}
