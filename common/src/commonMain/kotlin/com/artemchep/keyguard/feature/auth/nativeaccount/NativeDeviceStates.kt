// One file for how a native account's devices map to the linked devices screen's kit: the devices
// screen and the people screen both read them through it, so a device reads and acts the same on both.
package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MobileOff
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeDeviceDetailsRoute
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.provider.nativeaccount.people.NativeDeviceRemoval
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeerPresence
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_device_never_seen
import com.artemchep.keyguard.res.native_device_connected
import com.artemchep.keyguard.res.native_device_cut_pending
import com.artemchep.keyguard.res.native_device_cut_status
import com.artemchep.keyguard.res.native_device_details
import com.artemchep.keyguard.res.native_device_remove_self_title
import com.artemchep.keyguard.res.native_device_removed
import com.artemchep.keyguard.res.native_device_reported_lost
import com.artemchep.keyguard.res.native_devices_connected_plural
import com.artemchep.keyguard.res.syncstatus_status_syncing
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.buildContextItems
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList

/**
 * The devices of this device's person in the kit's shape, as [nativeOwnDeviceStates] maps them:
 * [thisDevice], the [others] that are active and the [removed] ones, each with its menu; and
 * [onRemoveThis], as this device's menu runs it, `null` where this device cannot remove itself.
 */
internal class NativeDeviceStates(
    val thisDevice: KeyguardDevicesState.Device,
    val others: List<KeyguardDevicesState.Device>,
    val removed: List<KeyguardDevicesState.Device>,
    val onRemoveThis: (() -> Unit)?,
)

/**
 * The devices of [own] in the kit's shape, as both the devices screen and the people screen show
 * them: another active device has a way to remove it for each that the person's role allows, and
 * shows how this device reaches it, by the [presence] of the devices; this device removes itself,
 * where it signs; the host may still cut off a removed device. No device has a menu while a [change] of the
 * screen's [changes] is under way.
 */
internal suspend fun RememberStateFlowScope.nativeOwnDeviceStates(
    changes: NativeAccountChanges,
    change: NativeAccountChanges.State,
    own: NativeOwnDevices,
    presence: Map<Id, NativePeerPresence>,
): NativeDeviceStates {
    // Below the account's minimum version, or once removed, this device signs nothing.
    val onRemoveThis = if (own.signs) {
        onClick {
            changes.run { removeThisNativeDevice(changes.actions, own.thisDevice.device) }
        }
    } else {
        null
    }
    val thisDropdown = buildContextItems {
        if (onRemoveThis != null && !change.busy) {
            this += FlatItemAction(
                id = "remove_self",
                icon = Icons.AutoMirrored.Outlined.Logout,
                title = Res.string.native_device_remove_self_title.wrap(),
                danger = true,
                onClick = onRemoveThis,
            )
        }
    }
    val accountId = changes.actions.accountId.takeUnless { change.busy }
    val others = own.others.map { row ->
        nativeDeviceState(
            accountId = accountId,
            row = row,
            presence = presence[row.device],
            dropdown = if (change.busy) persistentListOf() else nativeDeviceDropdown(changes, row),
            syncing = change.syncing == row.device,
        )
    }
    val removed = own.removed.map { row ->
        nativeDeviceState(
            accountId = accountId,
            row = row,
            presence = null,
            dropdown = if (change.busy) persistentListOf() else nativeDeviceDropdown(changes, row),
            syncing = change.syncing == row.device,
        )
    }
    return NativeDeviceStates(
        thisDevice = nativeDeviceState(
            accountId = accountId,
            row = own.thisDevice,
            presence = null,
            dropdown = thisDropdown,
        ),
        others = others,
        removed = removed,
        onRemoveThis = onRemoveThis,
    )
}

/**
 * A device of a person in the kit's shape. Another active device shows whether a session with
 * it runs now, else when this device last met it, else that it never did; this device shows none
 * of that, and a removed device shows why sync ended. While its removal waits for a sync, a
 * device shows that it is [syncing].
 */
internal suspend fun RememberStateFlowScope.nativeDeviceState(
    accountId: String?,
    row: NativeDeviceRow,
    presence: NativePeerPresence?,
    dropdown: ImmutableList<ContextItem>,
    syncing: Boolean = false,
): KeyguardDevicesState.Device {
    val peer = row.active && !row.isThis
    val connected = peer && presence?.connected == true
    val lastSeen = presence?.lastMet
        ?.takeIf { peer && !connected && !syncing }
        ?.let { at -> KeyguardDevicesState.LastSeen(at = at, transportText = null) }
    val statusText = when {
        syncing -> translate(Res.string.syncstatus_status_syncing)
        !row.active -> translate(row.removal.status)
        !peer || lastSeen != null -> null
        connected -> translate(Res.string.native_device_connected)
        else -> translate(Res.string.app_link_device_never_seen)
    }
    return KeyguardDevicesState.Device(
        id = row.device.toString(),
        label = nativeDeviceName(row.label, row.device),
        platform = nativeDevicePlatform(row),
        // The fallback label already contains the short ID.
        fingerprint = row.label?.let { shortId(row.device) },
        isThisDevice = row.isThis,
        addedText = null,
        health = if (peer) nativePeerHealth(connected) else null,
        statusText = statusText,
        lastSeen = lastSeen,
        // Device actions are in the menu on both screens.
        onRemove = null,
        dropdown = dropdown,
        details = nativeDetailsAction(accountId, row.device),
    )
}

private fun RememberStateFlowScope.nativeDetailsAction(
    accountId: String?,
    device: Id,
): FlatItemAction? {
    if (accountId == null) return null
    val route = NativeDeviceDetailsRoute(accountId, device)
    return FlatItemAction(
        id = "details",
        icon = Icons.Outlined.Info,
        title = Res.string.native_device_details.wrap(),
        onClick = { navigate(NavigationIntent.NavigateToRoute(route)) },
    )
}

internal val NativeDeviceRemoval?.status
    get() = when (this) {
        NativeDeviceRemoval.Lost -> Res.string.native_device_reported_lost
        NativeDeviceRemoval.PendingCut -> Res.string.native_device_cut_pending
        NativeDeviceRemoval.Cut -> Res.string.native_device_cut_status
        NativeDeviceRemoval.Removed, null -> Res.string.native_device_removed
    }

internal fun nativePeerHealth(connected: Boolean): KeyguardDevicesState.Health =
    if (connected) KeyguardDevicesState.Health.OK else KeyguardDevicesState.Health.NEUTRAL

/** The allowed actions for another device on either screen. */
internal fun RememberStateFlowScope.nativeDeviceDropdown(
    changes: NativeAccountChanges,
    row: NativeDeviceRow,
): ImmutableList<ContextItem> = row.actions
    .map { action ->
        nativeDeviceActionItem(changes, action) { runNativeDeviceAction(changes, row, action) }
    }
    .toPersistentList()

private fun RememberStateFlowScope.nativeDeviceActionItem(
    changes: NativeAccountChanges,
    action: NativeOwnDeviceAction,
    block: suspend () -> Unit,
) = FlatItemAction(
    id = action.name,
    icon = action.icon,
    title = action.title.wrap(),
    danger = action != NativeOwnDeviceAction.Sync,
    onClick = onClick { changes.run(block) },
)

private val NativeOwnDeviceAction.icon: ImageVector
    get() = when (this) {
        NativeOwnDeviceAction.Replaced -> Icons.Outlined.Delete

        NativeOwnDeviceAction.Lost,
        NativeOwnDeviceAction.LostAndCut,
        -> Icons.Outlined.MobileOff

        NativeOwnDeviceAction.Cut -> Icons.Outlined.Block

        NativeOwnDeviceAction.Sync -> Icons.Outlined.Sync
    }

/** How many of the [peers], the other active devices, are connected now: a session runs with them. */
internal suspend fun RememberStateFlowScope.nativeDevicesHeader(
    peers: List<KeyguardDevicesState.Device>,
): KeyguardDevicesState.Header {
    val connected = peers.count { it.health == KeyguardDevicesState.Health.OK }
    val upToDateText = if (peers.isNotEmpty()) {
        translate(Res.plurals.native_devices_connected_plural, peers.size, connected, peers.size)
    } else {
        null
    }
    return KeyguardDevicesState.Header(
        health = nativePeerHealth(connected = connected > 0),
        relayText = null,
        upToDate = connected,
        total = peers.size,
        upToDateText = upToDateText,
        storageText = null,
    )
}
