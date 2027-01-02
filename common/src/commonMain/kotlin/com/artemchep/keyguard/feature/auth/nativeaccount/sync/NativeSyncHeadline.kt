package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.provider.keyguard.transport.RelayHoldState
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeOutboxWait
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncSnapshot
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_sync_devices_attention_plural
import com.artemchep.keyguard.res.native_waiting_count_plural
import com.artemchep.keyguard.res.native_waiting_earlier_text
import com.artemchep.keyguard.res.native_waiting_other
import com.artemchep.keyguard.res.native_waiting_other_text
import com.artemchep.keyguard.res.native_waiting_values_text
import org.jetbrains.compose.resources.StringResource

/**
 * The first applicable sync status on the account screen. Show [InSync] only when the
 * link is running, the relay is reachable and nothing waits in either direction.
 */
internal sealed interface NativeSyncHeadline {
    val health: KeyguardDevicesState.Health

    /** This device was removed from the account: it syncs nothing more. */
    data object Removed : NativeSyncHeadline {
        override val health get() = KeyguardDevicesState.Health.ERROR
    }

    /** This version of the app is below the account's minimum. */
    data object TooOld : NativeSyncHeadline {
        override val health get() = KeyguardDevicesState.Health.ERROR
    }

    /** A sync of the account runs now. */
    data object Syncing : NativeSyncHeadline {
        override val health get() = KeyguardDevicesState.Health.WARNING
    }

    /** The last sync of the account failed, or its link keeps failing on its own: another try may do. */
    data object Failed : NativeSyncHeadline {
        override val health get() = KeyguardDevicesState.Health.ERROR
    }

    /** The link has not reached the relay for a while, for [cause]: it tries again. */
    data class RelayFailed(val cause: SyncFailureCause) : NativeSyncHeadline {
        override val health get() = KeyguardDevicesState.Health.ERROR
    }

    /** No link runs: the app is in the background, or the vault is locked. */
    data object Paused : NativeSyncHeadline {
        override val health get() = KeyguardDevicesState.Health.NEUTRAL
    }

    /** The account has no other active device: there is nobody to sync with. */
    data object Alone : NativeSyncHeadline {
        override val health get() = KeyguardDevicesState.Health.NEUTRAL
    }

    /** A link runs and has not reached the relay yet: neither its connection nor a room is up. */
    data object Connecting : NativeSyncHeadline {
        override val health get() = KeyguardDevicesState.Health.NEUTRAL
    }

    /** The relay is reachable, but some changes are still missing on this device. */
    data class ItemsWaiting(val items: DItemWaits.Waiting) : NativeSyncHeadline {
        override val health get() = KeyguardDevicesState.Health.WARNING
    }

    data object CheckingChanges : NativeSyncHeadline {
        override val health get() = KeyguardDevicesState.Health.NEUTRAL
    }

    data object ChangesUnavailable : NativeSyncHeadline {
        override val health get() = KeyguardDevicesState.Health.NEUTRAL
    }

    /** Changes wait to be sent to the active [devices], most first. */
    data class Waiting(val devices: List<NativeOutboxWait>) : NativeSyncHeadline {
        override val health get() = KeyguardDevicesState.Health.WARNING
    }

    /** The last bounded sync did not settle with a device or bring new mail. */
    data object NoExchange : NativeSyncHeadline {
        override val health get() = KeyguardDevicesState.Health.NEUTRAL
    }

    /** Changes have arrived but cannot be applied yet. */
    data object Incoming : NativeSyncHeadline {
        override val health get() = KeyguardDevicesState.Health.WARNING
    }

    /** The invitation was installed but no peer has confirmed the new device. */
    data object FirstSync : NativeSyncHeadline {
        override val health get() = KeyguardDevicesState.Health.NEUTRAL
    }

    /** The link knows why it cannot exchange changes with these devices. */
    data class DeviceAttention(val count: Int) : NativeSyncHeadline {
        override val health get() = KeyguardDevicesState.Health.WARNING
    }

    /** The link reaches the relay with no outstanding work or known peer issue. */
    data object InSync : NativeSyncHeadline {
        override val health get() = KeyguardDevicesState.Health.OK
    }
}

/**
 * The headline of the sync of a native account, from what its link and tables show now
 * ([snapshot]): this device [stopped] or is [tooOld] first; then a sync that runs, a last sync that
 * failed, a relay out of reach for a while, no link, no other active device, a
 * link that has not reached the relay yet, and changes that wait for one of them. A link with nobody
 * to sync with reaches for nothing, so being alone comes before connecting; what waits shows once
 * the link could send it.
 */
@Suppress("ReturnCount", "CyclomaticComplexMethod") // One return for each row of the table.
internal fun nativeSyncHeadline(
    snapshot: NativeSyncSnapshot,
    stopped: Boolean,
    tooOld: Boolean,
    hasPeers: Boolean,
    outgoing: List<NativeOutboxWait>,
    firstSync: Boolean = false,
    affectedDevices: Int = 0,
): NativeSyncHeadline {
    if (stopped) return NativeSyncHeadline.Removed
    if (tooOld) return NativeSyncHeadline.TooOld
    if (snapshot.syncing) return NativeSyncHeadline.Syncing
    val linkFailure = snapshot.relayFailure.takeIf { snapshot.running }
    if (snapshot.syncFailure != null || linkFailure == SyncFailureCause.SYNC) return NativeSyncHeadline.Failed
    if (linkFailure != null) return NativeSyncHeadline.RelayFailed(linkFailure)
    if (firstSync && hasPeers) return NativeSyncHeadline.FirstSync
    if (!snapshot.running) return NativeSyncHeadline.Paused
    if (!hasPeers) return NativeSyncHeadline.Alone
    val reached = snapshot.relay is RelayHoldState.Open || snapshot.rooms.values.any { it.joined }
    if (!reached) return NativeSyncHeadline.Connecting
    when (val items = snapshot.itemWaits) {
        is DItemWaits.Waiting -> return NativeSyncHeadline.ItemsWaiting(items)
        DItemWaits.Checking -> return NativeSyncHeadline.CheckingChanges
        DItemWaits.Unavailable -> return NativeSyncHeadline.ChangesUnavailable
        DItemWaits.None -> Unit
    }
    if (outgoing.isNotEmpty()) return NativeSyncHeadline.Waiting(outgoing.sortedByDescending { it.count })
    if (snapshot.lastSync?.done == false) return NativeSyncHeadline.NoExchange
    if (snapshot.hasIncomingChanges) return NativeSyncHeadline.Incoming
    if (affectedDevices > 0) return NativeSyncHeadline.DeviceAttention(affectedDevices)
    return NativeSyncHeadline.InSync
}

/** Ignore queued changes for devices that have left the account. */
internal fun NativeSyncSnapshot.outgoingTo(peers: Set<Id>): List<NativeOutboxWait> =
    outbox.filter { it.device in peers && it.count > 0 }

internal val NativeSyncSnapshot.hasIncomingChanges: Boolean
    get() = inbox.values.any { it > 0 } || overLimit.isNotEmpty()

internal suspend fun RememberStateFlowScope.nativeWaitCount(waits: DItemWaits.Waiting): String = if (waits.count > 0) {
    translate(Res.plurals.native_waiting_count_plural, waits.count, waits.count)
} else {
    translate(Res.string.native_waiting_other)
}

internal val DItemWaits.Waiting.explanation: StringResource
    get() = when {
        count == 0 -> Res.string.native_waiting_other_text
        missingValues -> Res.string.native_waiting_values_text
        else -> Res.string.native_waiting_earlier_text
    }

internal suspend fun RememberStateFlowScope.nativeDeviceAttention(count: Int): String =
    translate(Res.plurals.native_sync_devices_attention_plural, count, count)
