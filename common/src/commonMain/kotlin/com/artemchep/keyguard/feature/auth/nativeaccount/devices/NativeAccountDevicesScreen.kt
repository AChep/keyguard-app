@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddLink
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.fold
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDeviceItem
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesAloneHero
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesHeader
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesInfoSection
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesLeaveItem
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesList
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesMesh
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesPairCard
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_how_sync_title
import com.artemchep.keyguard.res.app_link_other_devices_section_title
import com.artemchep.keyguard.res.app_link_this_device
import com.artemchep.keyguard.res.native_device_remove_self_summary
import com.artemchep.keyguard.res.native_device_remove_self_title
import com.artemchep.keyguard.res.native_devices_add_text
import com.artemchep.keyguard.res.native_devices_alone_text
import com.artemchep.keyguard.res.native_devices_alone_title
import com.artemchep.keyguard.res.native_devices_how_remove_text
import com.artemchep.keyguard.res.native_devices_how_remove_title
import com.artemchep.keyguard.res.native_devices_how_sync_text
import com.artemchep.keyguard.res.native_devices_removed_section_title
import com.artemchep.keyguard.res.native_devices_title
import com.artemchep.keyguard.res.native_pair_add_title
import com.artemchep.keyguard.res.native_pair_join_title
import com.artemchep.keyguard.ui.FlatSimpleNote
import com.artemchep.keyguard.ui.ScaffoldColumn
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.skeleton.SkeletonItem
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.time.SharedRelativeTimeClock
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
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
            ifLoading = {
                repeat(2) {
                    SkeletonItem()
                }
            },
            ifOk = { state ->
                SharedRelativeTimeClock {
                    NativeAccountDevicesBody(state)
                }
            },
        )
    }
}

/**
 * The devices, as the linked devices screen shows its own: the mesh, or this device alone and how
 * to add another; why this device changes nothing, if it does not; the other devices, this one,
 * the removed ones; and how removing and syncing work.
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
        )
    }
    KeyguardDevicesInfoSection(
        notes = nativeDevicesInfo,
    )
}

/**
 * This device alone and how to add another, or the mesh of the devices and the other ones; and
 * why this device changes nothing, if it does not.
 */
@Composable
private fun NativeAccountDevicesTop(state: NativeAccountDevicesState) {
    if (state.peers.isEmpty()) {
        KeyguardDevicesAloneHero(
            title = stringResource(Res.string.native_devices_alone_title),
            // Where this device cannot add another, a note says why instead.
            text = if (state.onAddDevice != null) stringResource(Res.string.native_devices_alone_text) else null,
        )
        Spacer(Modifier.height(24.dp))
        NativeAccountDevicesNotes(
            notes = state.notes,
        )
        if (state.onAddDevice != null) {
            NativeAccountDevicesPairCard(
                vaultLabel = state.vaultLabel,
                onClick = state.onAddDevice.takeUnless { state.busy },
            )
        }
    } else {
        KeyguardDevicesMesh(
            thisLabel = state.thisDevice.label,
            thisPlatform = state.thisDevice.platform,
            thisDropdown = state.thisDevice.dropdown,
            peers = state.peers,
        )
        KeyguardDevicesHeader(header = state.header)
        NativeAccountDevicesNotes(
            notes = state.notes,
        )
        Section(
            text = stringResource(Res.string.app_link_other_devices_section_title),
        )
        KeyguardDevicesList(
            devices = state.peers,
            addDeviceTitle = state.onAddDevice?.let { stringResource(Res.string.native_pair_add_title) },
            onAddDevice = state.onAddDevice.takeUnless { state.busy },
        )
    }
}

/** This device, and how it removes itself. */
@Composable
private fun NativeAccountDevicesThisDevice(state: NativeAccountDevicesState) {
    Section(
        text = stringResource(Res.string.app_link_this_device),
    )
    KeyguardDeviceItem(
        device = state.thisDevice,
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

/**
 * Adds the account to another device: this device shows the code, and the other one reads it as
 * an account of the type [vaultLabel] names that is on another device. Not shown where this
 * device cannot add one.
 */
@Composable
private fun NativeAccountDevicesPairCard(
    vaultLabel: StringResource,
    onClick: (() -> Unit)?,
) {
    KeyguardDevicesPairCard(
        modifier = Modifier
            .padding(horizontal = Dimens.horizontalPadding)
            .fillMaxWidth(),
        icon = Icons.Outlined.AddLink,
        shape = MaterialShapes.Cookie9Sided,
        title = stringResource(Res.string.native_pair_add_title),
        text = stringResource(
            Res.string.native_devices_add_text,
            stringResource(vaultLabel),
            stringResource(Res.string.native_pair_join_title),
        ),
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        actions = emptyList(),
        onClick = onClick,
    )
    Spacer(Modifier.height(8.dp))
}

/** How removing a device and syncing work, a title and a text each. */
private val nativeDevicesInfo: List<Pair<StringResource, StringResource>>
    get() = listOf(
        Res.string.native_devices_how_remove_title to Res.string.native_devices_how_remove_text,
        Res.string.app_link_how_sync_title to Res.string.native_devices_how_sync_text,
    )
