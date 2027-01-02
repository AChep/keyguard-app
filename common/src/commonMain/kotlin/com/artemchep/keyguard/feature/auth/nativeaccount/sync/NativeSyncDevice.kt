package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.runtime.Immutable
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeDeviceState
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceIssue
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_device_relay_size
import com.artemchep.keyguard.res.native_device_versions
import com.artemchep.keyguard.res.native_sync_changes_plural
import com.artemchep.keyguard.res.native_transfer_reached
import kotlinx.collections.immutable.persistentListOf
import kotlin.time.Instant

/**
 * Another device of a native account, as the sync popup and the account's sync screen list it, and
 * what waits to be sent to it: [changes], for example "12 changes", the [oldest] written when; both
 * `null` where nothing does.
 */
@Immutable
data class NativeSyncDevice(
    val device: KeyguardDevicesState.Device,
    val changes: String?,
    val oldest: Instant?,
)

/**
 * Every device this device syncs with, a guest's too: first those that changes wait for, most
 * first, then those needing attention, then connected devices, then the others by last contact, latest
 * first and those it never met last. Equal ones stay in the order of the [model]'s peers.
 */
internal suspend fun RememberStateFlowScope.nativeSyncDevices(model: NativeSyncModel): List<NativeSyncDevice> {
    val waits = model.outgoing.associateBy { it.device }
    val presence = model.presence
    val (waiting, settled) = model.peers.partition { it.row.device in waits }
    val (affected, other) = settled.partition { it.row.device in model.deviceIssues }
    val (connected, away) = other.partition { model.isConnected(it.row.device) }
    val peers = waiting.sortedByDescending { waits.getValue(it.row.device).count } +
        affected +
        connected +
        away.sortedByDescending { presence[it.row.device]?.lastMet }
    return peers.map { peer ->
        val wait = waits[peer.row.device]
        val device = nativeDeviceState(
            accountId = model.inputs.token.id,
            row = peer.row,
            presence = presence[peer.row.device],
            dropdown = persistentListOf(),
        )
        val issue = model.deviceIssues[peer.row.device]
        NativeSyncDevice(
            device = device.copy(
                label = nativeSyncPeerLabel(peer),
                health = if (issue != null) KeyguardDevicesState.Health.WARNING else device.health,
                statusText = issue?.let { translate(it.title) } ?: device.statusText,
                lastSeen = device.lastSeen.takeIf { issue == null },
            ),
            changes = wait?.let { translate(Res.plurals.native_sync_changes_plural, it.count, it.count) },
            oldest = wait?.oldest,
        )
    }
}

internal val NativeDeviceIssue.title
    get() = when (this) {
        is NativeDeviceIssue.VersionMismatch -> Res.string.native_device_versions
        is NativeDeviceIssue.DailyLimit -> Res.string.native_transfer_reached
        is NativeDeviceIssue.RelaySize -> Res.string.native_device_relay_size
    }
