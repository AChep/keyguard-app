package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Phonelink
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Update
import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.di.LocalVaultSessionId
import com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeDeviceDetailsState.Notice
import com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeDeviceDetailsState.Row
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeDeviceName
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeShownNames
import com.artemchep.keyguard.feature.auth.nativeaccount.shortId
import com.artemchep.keyguard.feature.auth.nativeaccount.status
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.nativeInboxRows
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.title
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.devicePlatformLabel
import com.artemchep.keyguard.feature.nativeaccount.account.AccountFormats
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.SessionProfiles
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.provider.keyguard.keyguardPlatformName
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.people.NativeDevicePresence
import com.artemchep.keyguard.provider.nativeaccount.people.NativeDeviceRecord
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceIssue
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceQueue
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceTransfers
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeerConnection
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeers
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncStatus
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeTransferPeer
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_device_disconnected
import com.artemchep.keyguard.res.app_link_device_never_seen
import com.artemchep.keyguard.res.app_link_this_device
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.generic_list_separator
import com.artemchep.keyguard.res.native_device_connected
import com.artemchep.keyguard.res.native_device_first_seen
import com.artemchep.keyguard.res.native_device_formats
import com.artemchep.keyguard.res.native_device_last_contact
import com.artemchep.keyguard.res.native_device_live_only
import com.artemchep.keyguard.res.native_device_live_only_text
import com.artemchep.keyguard.res.native_device_live_reset
import com.artemchep.keyguard.res.native_device_live_reset_relay
import com.artemchep.keyguard.res.native_device_profile_floor
import com.artemchep.keyguard.res.native_device_profiles
import com.artemchep.keyguard.res.native_device_relay_size_own
import com.artemchep.keyguard.res.native_device_relay_size_shared
import com.artemchep.keyguard.res.native_device_removal_received
import com.artemchep.keyguard.res.native_device_reported_at
import com.artemchep.keyguard.res.native_device_versions_own
import com.artemchep.keyguard.res.native_device_versions_shared
import com.artemchep.keyguard.res.native_device_versions_shared_named
import com.artemchep.keyguard.res.native_people_you
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.datetime.toLocalDateTime
import org.koin.compose.currentKoinScope
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
internal fun produceNativeDeviceDetailsState(
    accountId: String,
    device: Id,
): NativeDeviceDetailsState = with(currentKoinScope()) {
    val sessionId = LocalVaultSessionId.current ?: return@with NativeDeviceDetailsState.Unavailable
    val people = get<NativeAccountPeople>()
    val presence = get<NativeDevicePresence>()
    val transfers = get<NativeDeviceTransfers>()
    val sync = get<NativeSyncStatus>()
    val dates = get<DateFormatter>()
    produceScreenState<NativeDeviceDetailsState>(
        initial = NativeDeviceDetailsState.Loading,
        key = "native_device_details",
        args = arrayOf(accountId, device, sessionId, people, presence, transfers, sync, dates),
    ) {
        val retry = MutableStateFlow(0)
        retry.flatMapLatest {
            people.deviceRecord(accountId, device).flatMapLatest { record ->
                when {
                    record == null -> flowOf(NativeDeviceDetailsState.Unavailable)

                    record.isLocal -> {
                        val local = NativePeers.Capabilities(
                            formats = AccountFormats.Current.readable,
                            profiles = SessionProfiles.Current.allowed,
                        )
                        flowOf(nativeDeviceDetailsState(accountId, record, dates, local))
                    }

                    else -> peerDetails(accountId, record, presence, transfers, sync, dates)
                }
            }.buffer(0).onStart { emit(NativeDeviceDetailsState.Loading) }
                .catch { emit(NativeDeviceDetailsState.Failed { retry.update { it + 1 } }) }
        }.flowOn(Dispatchers.Default)
    }
}

internal fun RememberStateFlowScope.peerDetails(
    accountId: String,
    record: NativeDeviceRecord,
    presence: NativeDevicePresence,
    transfers: NativeDeviceTransfers,
    sync: NativeSyncStatus,
    dates: DateFormatter,
): Flow<NativeDeviceDetailsState> {
    val device = record.device.id
    val contacts = presence.contact(accountId, record.local.id, device)
    if (!record.syncs) {
        return contacts.map { nativeDeviceDetailsState(accountId, record, dates, it.capabilities, it.lastMet) }
    }
    return combine(
        contacts,
        presence.connection(accountId, device),
        transfers.queue(NativeTransferPeer(accountId, record.local.id, device)),
        sync.deviceIssues(accountId).map { it[device] }.distinctUntilChanged(),
    ) { contact, path, queue, issue ->
        if (queue == null) {
            NativeDeviceDetailsState.Unavailable
        } else {
            nativeDeviceDetailsState(
                accountId,
                record,
                dates,
                contact.capabilities,
                contact.lastMet,
                path,
                queue,
                issue,
            )
        }
    }
}

internal suspend fun RememberStateFlowScope.nativeDeviceDetailsState(
    accountId: String,
    record: NativeDeviceRecord,
    dates: DateFormatter,
    capabilities: NativePeers.Capabilities,
    lastMet: Instant? = null,
    path: NativePeerConnection? = null,
    queue: NativeDeviceQueue? = null,
    issue: NativeDeviceIssue? = null,
): NativeDeviceDetailsState.Content {
    val device = record.device
    val names = nativeShownNames(record.people, includeRemoved = true)
    val own = record.people.firstOrNull { it.isOwn }?.id
    val you = translate(Res.string.native_people_you)
    fun name(id: Id) = if (id == own) you else names[id] ?: shortId(id)
    val platform = device.platform ?: if (record.isLocal) CurrentPlatform.keyguardPlatformName() else ""
    val person = name(record.person.id)
    val transfers = queue?.takeIf { record.syncs }
    val connected = transfers != null && path != null
    val (health, status) = deviceStatus(record, transfers != null, connected)
    val lastContact = when {
        record.isLocal -> null
        lastMet != null -> dates.formatDateTime(lastMet)
        connected -> null
        else -> translate(Res.string.app_link_device_never_seen)
    }
    val connection = transfers?.let { queue ->
        val peer = NativeTransferPeer(accountId, record.local.id, device.id)
        val current = queue.visibleIssue(peer, issue)
        val notice = if (connected) null else connectionNotice(record, person, queue, current, dates)
        val usage = if (queue.canShowLimits) usageTitle(person, record.person.isOwn) else null
        connectionState(peer, queue, path, lastContact, usage, notice)
    }
    val id = device.id.toString()
    val copy = copier()
    return NativeDeviceDetailsState.Content(
        name = nativeDeviceName(device.label, device.id),
        platform = platform,
        subtitle = deviceSubtitle(person, platform),
        status = status,
        health = health,
        id = id,
        copyId = { copy.copy(id, hidden = false, type = CopyText.Type.ID) },
        history = historyRows(record, dates, lastContact.takeIf { connection?.lastContact == null }, ::name),
        compatibility = compatibilityRows(capabilities, dates),
        connection = connection,
    )
}

private val NativeDeviceQueue.hasSending: Boolean
    get() = relayStorage && outgoing.count > 0

// A queue update can reach the open screen before the corresponding diagnostic update.
private fun NativeDeviceQueue.visibleIssue(
    peer: NativeTransferPeer,
    issue: NativeDeviceIssue?,
): NativeDeviceIssue? = issue?.takeIf { it.local == peer.local }
    ?.takeUnless { it is NativeDeviceIssue.RelaySize && !hasSending }

private suspend fun RememberStateFlowScope.connectionNotice(
    record: NativeDeviceRecord,
    person: String,
    queue: NativeDeviceQueue,
    current: NativeDeviceIssue?,
    dates: DateFormatter,
): Notice? = when (current) {
    is NativeDeviceIssue.VersionMismatch -> Notice(
        icon = Icons.Outlined.Update,
        title = current.title,
        text = when {
            record.person.isOwn -> translate(Res.string.native_device_versions_own)
            record.person.name.isNullOrBlank() -> translate(Res.string.native_device_versions_shared)
            else -> translate(Res.string.native_device_versions_shared_named, person)
        },
    )

    is NativeDeviceIssue.RelaySize -> Notice(
        icon = Icons.Outlined.CloudOff,
        title = current.title,
        text = if (record.person.isOwn) {
            translate(Res.string.native_device_relay_size_own)
        } else {
            translate(Res.string.native_device_relay_size_shared, person)
        },
    )

    is NativeDeviceIssue.DailyLimit -> {
        val reset = current.reset.toLocalDateTime(current.timeZone)
        val message = if (queue.relayStorage && current.relayAvailable) {
            Res.string.native_device_live_reset_relay
        } else {
            Res.string.native_device_live_reset
        }
        Notice(
            icon = Icons.Outlined.Schedule,
            title = current.title,
            text = translate(message, dates.formatTimeShort(reset.time), dates.formatDateMedium(reset.date)),
        )
    }

    null -> if (!queue.relayStorage) {
        Notice(
            icon = Icons.Outlined.Phonelink,
            title = Res.string.native_device_live_only,
            text = translate(Res.string.native_device_live_only_text),
            warning = false,
        )
    } else {
        null
    }
}

private suspend fun RememberStateFlowScope.deviceStatus(
    record: NativeDeviceRecord,
    active: Boolean,
    connected: Boolean,
): Pair<KeyguardDevicesState.Health, String?> = when {
    !record.device.active -> KeyguardDevicesState.Health.WARNING to translate(record.device.removal.status)
    record.isLocal -> KeyguardDevicesState.Health.NEUTRAL to translate(Res.string.app_link_this_device)
    !active -> KeyguardDevicesState.Health.NEUTRAL to null
    connected -> KeyguardDevicesState.Health.OK to translate(Res.string.native_device_connected)
    else -> KeyguardDevicesState.Health.NEUTRAL to translate(Res.string.app_link_device_disconnected)
}

private suspend fun RememberStateFlowScope.historyRows(
    record: NativeDeviceRecord,
    dates: DateFormatter,
    lastContact: String?,
    name: (Id) -> String,
): List<Row> = buildList {
    lastContact?.let { add(Row(Res.string.native_device_last_contact, it)) }
    record.firstSeen?.let { add(Row(Res.string.native_device_first_seen, dates.formatDateTime(it))) }
    record.removal?.let {
        val value = translate(Res.string.generic_detail_pair, name(it.by), dates.formatDateTime(it.at))
        add(Row(Res.string.native_device_removal_received, value))
    }
}

private suspend fun RememberStateFlowScope.connectionState(
    peer: NativeTransferPeer,
    queue: NativeDeviceQueue,
    path: NativePeerConnection?,
    lastContact: String?,
    usage: String?,
    notice: Notice?,
): NativeDeviceDetailsState.Connection {
    fun action(kind: NativeTransferRoute.Kind) = nativeTransferAction(peer.accountId, peer.local, peer.device, kind)
    return NativeDeviceDetailsState.Connection(
        lastContact = lastContact.takeIf { path == null && notice == null },
        notice = notice,
        relayStorage = queue.relayStorage,
        transport = path?.transport,
        summary = queue.outgoing.summary(),
        waiting = nativeInboxRows(queue.incoming),
        onShowSending = if (queue.hasSending) {
            action(NativeTransferRoute.Kind.Sending)
        } else {
            null
        },
        usage = usage,
        onShowLimits = if (queue.canShowLimits) action(NativeTransferRoute.Kind.Limits) else null,
    )
}

internal suspend fun RememberStateFlowScope.deviceSubtitle(
    person: String,
    platform: String,
): String =
    if (platform.isBlank()) person else translate(Res.string.generic_detail_pair, person, devicePlatformLabel(platform))

private val NativeDeviceRecord.isLocal: Boolean get() = device.id == local.id

internal val NativeDeviceRecord.syncs: Boolean
    get() = !isLocal && device.active && person.active && local.exchangesItems

private suspend fun RememberStateFlowScope.compatibilityRows(
    capabilities: NativePeers.Capabilities,
    dates: DateFormatter,
): List<Row> = buildList {
    val separator = translate(Res.string.generic_list_separator)
    capabilities.observedAt?.let {
        add(Row(Res.string.native_device_reported_at, dates.formatDateTime(Instant.fromEpochMilliseconds(it))))
    }
    if (capabilities.formats.isNotEmpty()) {
        add(Row(Res.string.native_device_formats, capabilities.formats.joinToString(separator)))
    }
    capabilities.profiles?.let { add(Row(Res.string.native_device_profiles, it.joinToString(separator))) }
    capabilities.floor?.takeIf { it > 0 }?.let { add(Row(Res.string.native_device_profile_floor, it.toString())) }
}
