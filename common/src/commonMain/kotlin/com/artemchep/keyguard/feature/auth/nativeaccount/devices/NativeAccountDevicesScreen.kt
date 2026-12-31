package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddLink
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.fold
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAddDevice
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDeviceItem
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesAloneHero
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesInfoSection
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesLeaveItem
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesList
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesMesh
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesPairCard
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesStatus
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesStatusSkeleton
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_how_sync_title
import com.artemchep.keyguard.res.app_link_link_device_text
import com.artemchep.keyguard.res.app_link_other_devices_section_title
import com.artemchep.keyguard.res.app_link_this_device
import com.artemchep.keyguard.res.linked_vault_send_intro
import com.artemchep.keyguard.res.native_device_remove_self_summary
import com.artemchep.keyguard.res.native_device_remove_self_title
import com.artemchep.keyguard.res.native_devices_alone_text
import com.artemchep.keyguard.res.native_devices_alone_title
import com.artemchep.keyguard.res.native_devices_how_remove_text
import com.artemchep.keyguard.res.native_devices_how_remove_title
import com.artemchep.keyguard.res.native_devices_how_sync_text
import com.artemchep.keyguard.res.native_devices_removed_section_title
import com.artemchep.keyguard.res.native_devices_title
import com.artemchep.keyguard.res.native_pair_add_title
import com.artemchep.keyguard.ui.DefaultProgressBar
import com.artemchep.keyguard.ui.FlatSimpleNote
import com.artemchep.keyguard.ui.ScaffoldColumn
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.time.SharedRelativeTimeClock
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import com.artemchep.keyguard.ui.wizard.WizardPreview
import kotlinx.collections.immutable.persistentListOf
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun NativeAccountDevicesScreen(accountId: String) {
    val loadableState = produceNativeAccountDevicesScreenState(
        accountId = accountId,
    )
    NativeAccountDevicesContent(
        loadableState = loadableState,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NativeAccountDevicesContent(loadableState: Loadable<NativeAccountDevicesState>) {
    val scrollBehavior = ToolbarBehavior.behavior()
    ScaffoldColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        overlay = { DefaultProgressBar(visible = loadableState.getOrNull()?.busy == true) },
        topBar = {
            LargeToolbar(
                title = {
                    Text(
                        text = stringResource(Res.string.native_devices_title),
                    )
                },
                navigationIcon = {
                    NavigationIcon()
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) {
        loadableState.fold(
            ifLoading = { KeyguardDevicesStatusSkeleton() },
            ifOk = { state ->
                SharedRelativeTimeClock {
                    NativeAccountDevicesBody(state)
                }
            },
        )
    }
}

/**
 * Show restrictions before pairing or connection status. Keep removed devices separate
 * from the active devices and their actions.
 */
@Composable
private fun NativeAccountDevicesBody(state: NativeAccountDevicesState) {
    NativeAccountDevicesTop(
        state = state,
    )
    NativeAccountDevicesThisDevice(
        state = state,
    )
    if (state.removed.isNotEmpty()) {
        Section(
            text = stringResource(Res.string.native_devices_removed_section_title),
        )
        // Nothing adds a removed device back.
        KeyguardDevicesList(
            devices = state.removed,
            busy = state.busy,
        )
    }
    KeyguardDevicesInfoSection(
        notes = nativeDevicesInfo,
    )
}

@Composable
private fun NativeAccountDevicesTop(state: NativeAccountDevicesState) {
    val add = state.addDevice.takeUnless { state.busy }
    NativeAccountDevicesNotes(state.notes)
    if (state.peers.isEmpty()) {
        if (state.addDevice != null) {
            KeyguardDevicesAloneHero(
                title = stringResource(Res.string.native_devices_alone_title),
                text = stringResource(Res.string.native_devices_alone_text),
            )
            Spacer(Modifier.height(8.dp))
            NativeAccountDevicesPairCard(
                add = add,
                invites = state.addDevice.onClick != null,
            )
        }
        return
    }
    KeyguardDevicesStatus(
        title = state.header.upToDateText.orEmpty(),
        health = state.header.health,
    ) {
        KeyguardDevicesMesh(
            thisLabel = state.thisDevice.label,
            thisPlatform = state.thisDevice.platform,
            thisDropdown = state.thisDevice.meshActions,
            peers = state.peers,
        )
    }
    Section(text = stringResource(Res.string.app_link_other_devices_section_title))
    // Keep pairing within reach even when the device list is long.
    val addTitle = state.addDevice?.let { stringResource(Res.string.native_pair_add_title) }
    KeyguardDevicesList(
        devices = state.peers,
        addDeviceTitle = addTitle,
        addDeviceActions = add?.actions.orEmpty(),
        onAddDevice = add?.onClick,
        busy = state.busy,
    )
}

/** This device, and how it removes itself. */
@Composable
private fun NativeAccountDevicesThisDevice(state: NativeAccountDevicesState) {
    Section(
        text = stringResource(Res.string.app_link_this_device),
    )
    KeyguardDeviceItem(
        // Removal already has a dedicated row. Keep the menu on the mesh only.
        device = state.thisDevice.copy(dropdown = persistentListOf()),
        showThisDeviceBadge = false,
    )
    val onRemoveThis = state.onRemoveThis
    if (onRemoveThis != null) {
        Section(
            divider = false,
        )
        KeyguardDevicesLeaveItem(
            title = stringResource(Res.string.native_device_remove_self_title),
            text = stringResource(Res.string.native_device_remove_self_summary),
            onClick = onRemoveThis.takeUnless { state.busy },
        )
    }
}

@Composable
private fun NativeAccountDevicesNotes(notes: List<SimpleNote>) {
    notes.forEach { note ->
        FlatSimpleNote(
            note = note,
        )
        Spacer(Modifier.height(8.dp))
    }
}

/** Says how the account gets to another device: by an invitation where this device [invites], else by a code. */
@Composable
private fun NativeAccountDevicesPairCard(
    add: NativeAddDevice?,
    invites: Boolean,
) {
    KeyguardDevicesPairCard(
        modifier = Modifier.padding(horizontal = Dimens.horizontalPadding),
        icon = Icons.Outlined.AddLink,
        title = stringResource(Res.string.native_pair_add_title),
        text = stringResource(
            if (invites) Res.string.linked_vault_send_intro else Res.string.app_link_link_device_text,
        ),
        actions = add?.actions.orEmpty(),
        onClick = add?.onClick,
    )
    Spacer(Modifier.height(8.dp))
}

/** How removing a device and syncing work, a title and a text each. */
private val nativeDevicesInfo: List<Pair<StringResource, StringResource>>
    get() = listOf(
        Res.string.native_devices_how_remove_title to Res.string.native_devices_how_remove_text,
        Res.string.app_link_how_sync_title to Res.string.native_devices_how_sync_text,
    )

@Preview
@Composable
private fun NativeAccountDevicesLoadingPreview() {
    WizardPreview {
        NativeAccountDevicesContent(Loadable.Loading)
    }
}
