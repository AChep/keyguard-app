// One file for what the account's screen's hero and the sync screen read of a native account, and
// the texts they both show of it: the hero is the sync screen in one card.
package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.MobileOff
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.SyncDisabled
import androidx.compose.material.icons.outlined.Update
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAddDevice
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeDeviceRow
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeOwnDevices
import com.artemchep.keyguard.feature.auth.nativeaccount.awaitingFirstContact
import com.artemchep.keyguard.feature.auth.nativeaccount.firstSyncText
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeAddDevice
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeDeviceName
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeDeviceOrder
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeOwnDevices
import com.artemchep.keyguard.feature.auth.nativeaccount.nativePersonName
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.sync.problemMessage
import com.artemchep.keyguard.provider.bitwarden.mapper.labelRes
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeopleNow
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.people.NativeThisDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceIssue
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeOutboxWait
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncSnapshot
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_device_never_seen
import com.artemchep.keyguard.res.app_link_status_relay_failed
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.linked_vault_first_sync_waiting
import com.artemchep.keyguard.res.native_account_too_old
import com.artemchep.keyguard.res.native_device_of_person
import com.artemchep.keyguard.res.native_devices_alone_text
import com.artemchep.keyguard.res.native_devices_alone_title
import com.artemchep.keyguard.res.native_devices_connected_plural
import com.artemchep.keyguard.res.native_devices_count_plural
import com.artemchep.keyguard.res.native_sync_connecting
import com.artemchep.keyguard.res.native_sync_in_sync
import com.artemchep.keyguard.res.native_sync_no_exchange
import com.artemchep.keyguard.res.native_sync_paused
import com.artemchep.keyguard.res.native_sync_paused_text
import com.artemchep.keyguard.res.native_sync_peer_connected
import com.artemchep.keyguard.res.native_sync_read_only
import com.artemchep.keyguard.res.native_sync_removed
import com.artemchep.keyguard.res.native_sync_too_old
import com.artemchep.keyguard.res.native_sync_waiting_for_devices_plural
import com.artemchep.keyguard.res.native_sync_waiting_for_plural
import com.artemchep.keyguard.res.native_sync_waiting_section_title
import com.artemchep.keyguard.res.native_waiting_checking
import com.artemchep.keyguard.res.native_waiting_failed
import com.artemchep.keyguard.res.native_waiting_headline
import com.artemchep.keyguard.res.syncstatus_issue_retry_text
import com.artemchep.keyguard.res.syncstatus_status_failed
import com.artemchep.keyguard.res.syncstatus_status_syncing
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlin.time.Instant

/** What the screens read of the sync of a native account at one moment. */
internal class NativeSyncInputs(
    val token: NativeAccountToken,
    val people: List<NativePerson>,
    val thisDevice: NativeThisDevice?,
    val snapshot: NativeSyncSnapshot,
)

/**
 * The sync of the native account as its token, its [people] and the [snapshots] of its
 * sync change; null while it has no token.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun nativeSyncInputsFlow(
    people: Flow<NativePeopleNow>,
    snapshots: Flow<NativeSyncSnapshot>,
    tokenFlow: Flow<NativeAccountToken?>,
): Flow<NativeSyncInputs?> = tokenFlow
    .distinctUntilChanged()
    .flatMapLatest { token ->
        if (token == null) return@flatMapLatest flowOf(null)
        combine(
            people,
            snapshots,
        ) { now, snapshot ->
            NativeSyncInputs(token, now.people, now.thisDevice, snapshot)
        }
    }

/**
 * Another active device of the account, [row], of its [person]: this device syncs with it. A
 * device of another person is named by the person.
 */
internal class NativeSyncPeer(
    val row: NativeDeviceRow,
    val person: NativePerson,
)

/**
 * What the screens show of the sync of a native account: its [headline], the [own] devices of this
 * device's person, and the [peers] this device syncs with, this person's first.
 */
internal class NativeSyncModel(
    val inputs: NativeSyncInputs,
    val own: NativeOwnDevices,
    val peers: List<NativeSyncPeer>,
    val headline: NativeSyncHeadline,
    val outgoing: List<NativeOutboxWait>,
    val deviceIssues: Map<Id, NativeDeviceIssue> = emptyMap(),
) {
    val snapshot: NativeSyncSnapshot get() = inputs.snapshot

    // A retry registers its stream before the Hellos agree. Only agreement clears the warning.
    val presence = snapshot.presence.mapValues { (id, peer) ->
        if (own.stopped || id in deviceIssues) peer.copy(connected = false) else peer
    }
    val connectedPeers = peers.filter { isConnected(it.row.device) }

    fun isConnected(device: Id): Boolean = presence[device]?.connected == true
}

/**
 * Returns null until [nativeOwnDevices] can identify the local device. The account screen uses the
 * same condition to show its storage row.
 */
internal fun nativeSyncModel(inputs: NativeSyncInputs): NativeSyncModel? {
    val own = nativeOwnDevices(inputs.token, inputs.people, inputs.thisDevice) ?: return null
    val peers = nativeSyncPeers(inputs.people, own.thisDevice.device)
    val active = peers.mapTo(HashSet()) { it.row.device }
    val outgoing = inputs.snapshot.outgoingTo(active)
    val issues = if (inputs.thisDevice?.exchangesItems != true) {
        emptyMap()
    } else {
        inputs.snapshot.deviceIssues.filter { (id, issue) ->
            if (issue.local != own.thisDevice.device || id !in active) return@filter false
            // Relay storage only matters while this device still needs a live exchange.
            if (issue !is NativeDeviceIssue.RelaySize) return@filter true
            inputs.token.relayStorage && inputs.snapshot.presence[id]?.connected != true &&
                outgoing.any { it.device == id }
        }
    }
    val headline = nativeSyncHeadline(
        snapshot = inputs.snapshot,
        stopped = own.stopped,
        tooOld = own.tooOld,
        hasPeers = peers.isNotEmpty(),
        outgoing = outgoing,
        affectedDevices = issues.size,
        firstSync = inputs.token.invitation != null && inputs.token.awaitingFirstContact(inputs.snapshot.presence),
    )
    return NativeSyncModel(inputs, own, peers, headline, outgoing, issues)
}

/** This device syncs now on a click: not while it syncs already, nor where it was removed or its app is too old. */
internal fun nativeSyncCanSyncNow(model: NativeSyncModel): Boolean =
    !model.snapshot.syncing && !model.own.stopped && !model.own.tooOld

/** Adds the account to another device: while it has none, where this device can. */
internal fun RememberStateFlowScope.nativeSyncAddDevice(
    model: NativeSyncModel,
    hasLinkedDevices: Boolean,
): NativeAddDevice? = if (model.headline == NativeSyncHeadline.Alone && model.own.signs) {
    nativeAddDevice(model.inputs.token.id, hasLinkedDevices)
} else {
    null
}

/** The active devices of the active [people] but [thisDevice]: this person's first, each by name. */
internal fun nativeSyncPeers(
    people: List<NativePerson>,
    thisDevice: Id,
): List<NativeSyncPeer> = people
    .filter { it.active }
    .sortedByDescending { it.isOwn }
    .flatMap { person ->
        person.devices
            .filter { it.active && it.id != thisDevice }
            .map { device ->
                val row = NativeDeviceRow(
                    device = device.id,
                    isThis = false,
                    active = true,
                    actions = emptyList(),
                    signs = false,
                    label = device.label,
                    platform = device.platform,
                )
                NativeSyncPeer(row, person)
            }
            .sortedWith(compareBy(nativeDeviceOrder) { it.row })
    }

/**
 * The texts and looks both screens show of [NativeSyncModel]: the [headline]'s [title] and
 * [text], and how this device reaches them: [peersText], or else
 * when it last exchanged with one, [lastExchangeAt], which a screen shows as the time since.
 */
internal class NativeSyncSummary(
    val headline: NativeSyncHeadline,
    val icon: ImageVector,
    val title: String,
    val text: String?,
    val peersText: String?,
    val lastExchangeAt: Instant?,
) {
    val health: KeyguardDevicesState.Health get() = headline.health
}

internal suspend fun RememberStateFlowScope.nativeSyncSummary(model: NativeSyncModel): NativeSyncSummary {
    val headline = model.headline
    val connected = model.connectedPeers
    val lastExchangeAt = model.peers.mapNotNull { model.presence[it.row.device]?.lastMet }.maxOrNull()
    val peersText = when {
        model.own.stopped || model.peers.isEmpty() || headline is NativeSyncHeadline.DeviceAttention -> null

        connected.size == 1 -> translate(Res.string.native_sync_peer_connected, nativeSyncPeerName(connected.single()))

        connected.isNotEmpty() -> translate(
            Res.plurals.native_devices_connected_plural,
            model.peers.size,
            connected.size,
            model.peers.size,
        )

        // The screen shows the time since, so that it stays current.
        lastExchangeAt != null -> null

        else -> translate(Res.string.app_link_device_never_seen)
    }
    return NativeSyncSummary(
        headline = headline,
        icon = headline.icon,
        title = nativeSyncTitle(model),
        text = nativeSyncText(model),
        peersText = peersText,
        lastExchangeAt = lastExchangeAt.takeIf {
            connected.isEmpty() && headline !is NativeSyncHeadline.DeviceAttention
        },
    )
}

/** What a screen calls [peer] in a sentence: a device of this person by its name, another's by the person. */
internal suspend fun RememberStateFlowScope.nativeSyncPeerName(peer: NativeSyncPeer): String = if (peer.person.isOwn) {
    nativeDeviceName(peer.row.label, peer.row.device)
} else {
    nativePersonName(peer.person)
}

/** What a list calls [peer]: a device of this person by its name, another's with the person's. */
internal suspend fun RememberStateFlowScope.nativeSyncPeerLabel(peer: NativeSyncPeer): String {
    val device = nativeDeviceName(peer.row.label, peer.row.device)
    if (peer.person.isOwn) return device
    val person = nativePersonName(peer.person)
    return translate(Res.string.native_device_of_person, person, device)
}

@Suppress("CyclomaticComplexMethod") // One localized title per headline.
private suspend fun RememberStateFlowScope.nativeSyncTitle(model: NativeSyncModel): String =
    when (val headline = model.headline) {
        NativeSyncHeadline.Removed -> translate(Res.string.native_sync_removed)
        NativeSyncHeadline.TooOld -> translate(Res.string.native_sync_too_old)
        NativeSyncHeadline.Syncing -> translate(Res.string.syncstatus_status_syncing)
        NativeSyncHeadline.Failed -> translate(Res.string.syncstatus_status_failed)
        is NativeSyncHeadline.RelayFailed -> translate(Res.string.app_link_status_relay_failed)
        NativeSyncHeadline.Paused -> translate(Res.string.native_sync_paused)
        NativeSyncHeadline.Alone -> translate(Res.string.native_devices_alone_title)
        NativeSyncHeadline.Connecting -> translate(Res.string.native_sync_connecting)
        is NativeSyncHeadline.ItemsWaiting -> translate(Res.string.native_waiting_headline)
        NativeSyncHeadline.CheckingChanges -> translate(Res.string.native_waiting_checking)
        NativeSyncHeadline.ChangesUnavailable -> translate(Res.string.native_waiting_failed)
        is NativeSyncHeadline.Waiting -> nativeWaitingTitle(model, headline.devices)
        NativeSyncHeadline.Incoming -> translate(Res.string.native_sync_waiting_section_title)
        NativeSyncHeadline.NoExchange -> translate(Res.string.native_sync_no_exchange)
        NativeSyncHeadline.FirstSync -> translate(Res.string.linked_vault_first_sync_waiting)
        is NativeSyncHeadline.DeviceAttention -> nativeDeviceAttention(headline.count)
        NativeSyncHeadline.InSync -> translate(Res.string.native_sync_in_sync)
    }

private suspend fun RememberStateFlowScope.nativeWaitingTitle(
    model: NativeSyncModel,
    devices: List<NativeOutboxWait>,
): String {
    val recipient = devices.singleOrNull()?.device
    val peer = model.peers.firstOrNull { it.row.device == recipient }
    return if (peer != null) {
        val count = devices.single().count
        translate(Res.plurals.native_sync_waiting_for_plural, count, count, nativeSyncPeerName(peer))
    } else {
        translate(Res.plurals.native_sync_waiting_for_devices_plural, devices.size, devices.size)
    }
}

/** What explains the headline; where nothing is wrong, the account's type and how many devices it is on. */
private suspend fun RememberStateFlowScope.nativeSyncText(model: NativeSyncModel): String? =
    when (val headline = model.headline) {
        NativeSyncHeadline.Removed -> translate(Res.string.native_sync_read_only)

        NativeSyncHeadline.TooOld -> translate(Res.string.native_account_too_old)

        NativeSyncHeadline.Failed -> translate(Res.string.syncstatus_issue_retry_text)

        is NativeSyncHeadline.RelayFailed -> headline.cause.problemMessage()?.let { translate(it) }

        NativeSyncHeadline.FirstSync -> firstSyncText(model.inputs.token)

        is NativeSyncHeadline.ItemsWaiting -> translate(headline.items.explanation)

        NativeSyncHeadline.ChangesUnavailable, NativeSyncHeadline.CheckingChanges -> null

        NativeSyncHeadline.Paused -> translate(Res.string.native_sync_paused_text)

        NativeSyncHeadline.Alone -> translate(Res.string.native_devices_alone_text)

        NativeSyncHeadline.Syncing,
        NativeSyncHeadline.Connecting,
        is NativeSyncHeadline.Waiting,
        NativeSyncHeadline.Incoming,
        NativeSyncHeadline.NoExchange,
        is NativeSyncHeadline.DeviceAttention,
        NativeSyncHeadline.InSync,
        -> {
            val devices = model.peers.size + 1
            translate(
                Res.string.generic_detail_pair,
                translate(model.inputs.token.type.labelRes),
                translate(Res.plurals.native_devices_count_plural, devices, devices),
            )
        }
    }

/** The icon of the headline, in the hero's shape. */
internal val NativeSyncHeadline.icon: ImageVector
    get() = when (this) {
        NativeSyncHeadline.Removed -> Icons.Outlined.MobileOff

        NativeSyncHeadline.TooOld -> Icons.Outlined.Update

        NativeSyncHeadline.Syncing -> Icons.Outlined.Sync

        NativeSyncHeadline.Failed -> Icons.Outlined.ErrorOutline

        is NativeSyncHeadline.RelayFailed -> Icons.Outlined.CloudOff

        NativeSyncHeadline.Paused -> Icons.Outlined.SyncDisabled

        NativeSyncHeadline.Alone -> Icons.Outlined.Devices

        NativeSyncHeadline.Connecting -> Icons.Outlined.CloudSync

        NativeSyncHeadline.CheckingChanges,
        NativeSyncHeadline.ChangesUnavailable,
        is NativeSyncHeadline.ItemsWaiting,
        NativeSyncHeadline.Incoming,
        -> Icons.Outlined.Schedule

        is NativeSyncHeadline.Waiting -> Icons.Outlined.Schedule

        NativeSyncHeadline.NoExchange -> Icons.Outlined.CloudSync

        NativeSyncHeadline.FirstSync -> Icons.Outlined.Schedule

        is NativeSyncHeadline.DeviceAttention -> Icons.Outlined.ErrorOutline

        NativeSyncHeadline.InSync -> Icons.Outlined.CloudDone
    }
