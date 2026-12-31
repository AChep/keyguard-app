package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Update
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.NativeAttachmentDownloads
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAddDevice
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeDeviceName
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeDevicePlatform
import com.artemchep.keyguard.feature.auth.nativeaccount.nativePeerHealth
import com.artemchep.keyguard.feature.auth.nativeaccount.nativePersonName
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeTokenFlow
import com.artemchep.keyguard.feature.auth.nativeaccount.storage.NativeStorageRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.storage.nativeDownloadChoices
import com.artemchep.keyguard.feature.auth.nativeaccount.storage.nativeStorageSize
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardSyncRouteState
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.sync.problemMessage
import com.artemchep.keyguard.provider.keyguard.transport.RelayHoldState
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeAttachmentDownloadSettings
import com.artemchep.keyguard.provider.nativeaccount.pairing.LinkedVaultInvitations
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.people.NativeStorage
import com.artemchep.keyguard.provider.nativeaccount.people.NativeStorageUsage
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeInboxReason
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncSnapshot
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncStatus
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_how_sync_title
import com.artemchep.keyguard.res.app_link_status_relay_connected
import com.artemchep.keyguard.res.app_link_status_relay_connecting
import com.artemchep.keyguard.res.app_link_status_relay_failed
import com.artemchep.keyguard.res.app_link_status_relay_incompatible
import com.artemchep.keyguard.res.app_link_status_relay_offline
import com.artemchep.keyguard.res.app_link_this_device
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.generic_list_separator
import com.artemchep.keyguard.res.native_devices_count_plural
import com.artemchep.keyguard.res.native_devices_how_sync_text
import com.artemchep.keyguard.res.native_storage_elsewhere_plural
import com.artemchep.keyguard.res.native_storage_files
import com.artemchep.keyguard.res.native_storage_items
import com.artemchep.keyguard.res.native_storage_waiting
import com.artemchep.keyguard.res.native_sync_changes_plural
import com.artemchep.keyguard.res.native_sync_how_sending_text
import com.artemchep.keyguard.res.native_sync_how_waiting_text
import com.artemchep.keyguard.res.native_sync_last_done
import com.artemchep.keyguard.res.native_sync_mailbox_failed
import com.artemchep.keyguard.res.native_sync_mailbox_incomplete
import com.artemchep.keyguard.res.native_sync_mailbox_left_plural
import com.artemchep.keyguard.res.native_sync_mailbox_limited
import com.artemchep.keyguard.res.native_sync_mailbox_not_yet
import com.artemchep.keyguard.res.native_sync_mailbox_nothing
import com.artemchep.keyguard.res.native_sync_mailbox_refused_plural
import com.artemchep.keyguard.res.native_sync_mailbox_retry
import com.artemchep.keyguard.res.native_sync_mailbox_taken_plural
import com.artemchep.keyguard.res.native_sync_mailbox_ticket
import com.artemchep.keyguard.res.native_sync_mailbox_unsupported
import com.artemchep.keyguard.res.native_sync_no_exchange
import com.artemchep.keyguard.res.native_sync_no_other_device
import com.artemchep.keyguard.res.native_sync_over_limit
import com.artemchep.keyguard.res.native_sync_over_limit_text
import com.artemchep.keyguard.res.native_sync_read_only
import com.artemchep.keyguard.res.native_sync_sending_section_title
import com.artemchep.keyguard.res.native_sync_waiting_earlier_changes_text
import com.artemchep.keyguard.res.native_sync_waiting_earlier_changes_title
import com.artemchep.keyguard.res.native_sync_waiting_key_text
import com.artemchep.keyguard.res.native_sync_waiting_key_title
import com.artemchep.keyguard.res.native_sync_waiting_next_sync_text
import com.artemchep.keyguard.res.native_sync_waiting_next_sync_title
import com.artemchep.keyguard.res.native_sync_waiting_removal_text
import com.artemchep.keyguard.res.native_sync_waiting_removal_title
import com.artemchep.keyguard.res.native_sync_waiting_section_title
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import org.jetbrains.compose.resources.StringResource
import org.koin.compose.currentKoinScope

@Composable
internal fun produceNativeAccountSyncScreenState(accountId: String): Loadable<NativeAccountSyncState> =
    with(currentKoinScope()) {
        produceNativeAccountSyncScreenState(
            accountId = accountId,
            db = get(),
            people = get(),
            sync = get(),
            hasLinkedDevices = get<LinkedVaultInvitations>().hasLinkedDevices,
            storage = get(),
            downloadSettings = get(),
            queueSyncById = get(),
        )
    }

@Composable
internal fun produceNativeAccountSyncScreenState(
    accountId: String,
    db: VaultDatabaseManager,
    people: NativeAccountPeople,
    sync: NativeSyncStatus,
    hasLinkedDevices: Flow<Boolean>,
    storage: NativeStorageUsage,
    downloadSettings: NativeAttachmentDownloadSettings,
    queueSyncById: QueueSyncById,
): Loadable<NativeAccountSyncState> = produceScreenState(
    initial = Loadable.Loading,
    key = "native_account_sync:$accountId",
    args = arrayOf(
        accountId,
        db,
        people,
        sync,
        hasLinkedDevices,
        storage,
        downloadSettings,
        queueSyncById,
    ),
) {
    val tokenFlow = db.nativeTokenFlow(accountId)
    nativeAccountSyncStateProducer(
        accountId = accountId,
        people = people,
        snapshots = sync.status(accountId),
        tokenFlow = tokenFlow,
        hasLinkedDevices = hasLinkedDevices,
        storage = storage.usage(accountId),
        onAttachmentDownloadsChange = { rule -> downloadSettings.set(accountId, rule) },
        onSyncNow = {
            queueSyncById(AccountId(accountId))
                .launchIn(appScope)
        },
    )
}

/**
 * The sync screen follows the account token, [people], sync [snapshots] and local [storage]. It
 * waits for the local device before showing the account. [onSyncNow] starts a sync. A device is
 * added another way where the app [hasLinkedDevices], see [NativeAddDevice].
 */
internal fun RememberStateFlowScope.nativeAccountSyncStateProducer(
    accountId: String,
    people: NativeAccountPeople,
    snapshots: Flow<NativeSyncSnapshot>,
    tokenFlow: Flow<NativeAccountToken?>,
    hasLinkedDevices: Flow<Boolean>,
    storage: Flow<NativeStorage?> = flowOf(null),
    onAttachmentDownloadsChange: suspend (NativeAttachmentDownloads) -> Unit = {},
    onSyncNow: () -> Unit,
): Flow<Loadable<NativeAccountSyncState>> {
    val choose = nativeDownloadChoices(onAttachmentDownloadsChange)
    return combine(
        nativeSyncInputsFlow(people.peopleNow(accountId), snapshots, tokenFlow),
        storage.onStart { emit(null) }.distinctUntilChanged(),
        hasLinkedDevices,
    ) { inputs, stored, linked ->
        val model = inputs?.let(::nativeSyncModel)
            ?: return@combine Loadable.Loading
        Loadable.Ok(nativeAccountSyncState(model, stored, linked, choose, onSyncNow))
    }
}

private suspend fun RememberStateFlowScope.nativeAccountSyncState(
    model: NativeSyncModel,
    storage: NativeStorage?,
    hasLinkedDevices: Boolean,
    onAttachmentDownloadsChange: (NativeAttachmentDownloads) -> Unit,
    onSyncNow: () -> Unit,
): NativeAccountSyncState {
    val accountId = model.inputs.token.id
    val summary = nativeSyncSummary(model)
    val relay = nativeSyncRelay(model)
    return NativeAccountSyncState(
        route = nativeSyncRoute(model, relay),
        health = summary.health,
        title = summary.title,
        text = when (model.headline) {
            NativeSyncHeadline.TooOld -> translate(Res.string.native_sync_read_only)

            NativeSyncHeadline.Connecting,
            is NativeSyncHeadline.Waiting,
            NativeSyncHeadline.InSync,
            -> when (model.snapshot.lastSync?.done) {
                true -> translate(Res.string.native_sync_last_done)
                false -> translate(Res.string.native_sync_no_exchange)
                null -> summary.text
            }

            else -> summary.text
        },
        peersText = summary.peersText,
        lastExchangeAt = summary.lastExchangeAt,
        relay = relay,
        onRelaySettings = {
            navigate(NavigationIntent.NavigateToRoute(NativeAccountRelayRoute(accountId)))
        },
        devices = nativeSyncDevices(model).toPersistentList(),
        waiting = nativeSyncWaiting(model).toPersistentList(),
        mailbox = if (model.inputs.token.relayStorage) nativeSyncMailbox(model.snapshot) else null,
        storage = storage?.let { nativeStorageState(it) },
        onManageStorage = { navigate(NavigationIntent.NavigateToRoute(NativeStorageRoute(accountId))) },
        attachmentDownloads = model.inputs.token.attachmentDownloads,
        onAttachmentDownloadsChange = onAttachmentDownloadsChange.takeUnless { model.own.stopped },
        notes = nativeSyncNotes,
        syncing = model.headline == NativeSyncHeadline.Syncing,
        onSyncNow = onSyncNow.takeIf { nativeSyncCanSyncNow(model) },
        addDevice = nativeSyncAddDevice(model, hasLinkedDevices),
    )
}

internal suspend fun RememberStateFlowScope.nativeSyncRoute(
    model: NativeSyncModel,
    relay: NativeAccountSyncState.Relay? = null,
): KeyguardSyncRouteState {
    val currentRelay = relay ?: nativeSyncRelay(model)
    val snapshot = model.snapshot
    // The node where no other device is cannot be clicked: it says so, and offers nothing.
    val peersLabel = if (model.peers.isEmpty()) {
        translate(Res.string.native_sync_no_other_device)
    } else {
        translate(Res.plurals.native_devices_count_plural, model.peers.size, model.peers.size)
    }
    return KeyguardSyncRouteState(
        thisPlatform = nativeDevicePlatform(model.own.thisDevice),
        thisLabel = translate(Res.string.app_link_this_device),
        relayLabel = currentRelay.name,
        relayHealth = if (model.own.stopped) KeyguardDevicesState.Health.NEUTRAL else currentRelay.health,
        peerPlatforms = model.peers.map { nativeDevicePlatform(it.row) }.toPersistentList(),
        peersLabel = peersLabel,
        peersHealth = nativePeerHealth(model.connectedPeers.isNotEmpty()),
        sending = model.outgoing.isNotEmpty(),
        sendingToPeers = model.outgoing.any { model.isConnected(it.device) },
        receiving = snapshot.hasIncomingChanges,
        busy = model.headline == NativeSyncHeadline.Syncing,
    )
}

/**
 * The relay of the account, the one of its token, and how the link reaches it: no link, a
 * relay out of reach for a while and why, a connection that opened, or one that connects. A link
 * that holds no connection with no room, with none to fetch from, reaches it through its rooms.
 */
private suspend fun RememberStateFlowScope.nativeSyncRelay(model: NativeSyncModel): NativeAccountSyncState.Relay {
    val snapshot = model.snapshot
    val name = nativeRelayName(model.inputs.token)
    val joined = snapshot.rooms.values.any { it.joined }
    // The link's own failure says nothing of the relay.
    val failure = snapshot.relayFailure.takeUnless { it == SyncFailureCause.SYNC }
    val (health, status) = when {
        !snapshot.running -> KeyguardDevicesState.Health.NEUTRAL to Res.string.app_link_status_relay_offline

        failure == SyncFailureCause.RELAY_INCOMPATIBLE ->
            KeyguardDevicesState.Health.ERROR to Res.string.app_link_status_relay_incompatible

        failure != null -> KeyguardDevicesState.Health.ERROR to Res.string.app_link_status_relay_failed

        snapshot.relay is RelayHoldState.Open || joined ->
            KeyguardDevicesState.Health.OK to Res.string.app_link_status_relay_connected

        // A connection lost a moment ago too. With nobody to sync with, there is none to open.
        !model.own.stopped && (snapshot.relay != null || model.peers.isNotEmpty()) ->
            KeyguardDevicesState.Health.WARNING to Res.string.app_link_status_relay_connecting

        else -> KeyguardDevicesState.Health.NEUTRAL to Res.string.app_link_status_relay_offline
    }
    return NativeAccountSyncState.Relay(
        name = name,
        health = health,
        status = translate(status),
        // The status says it already.
        error = failure?.takeIf { it != SyncFailureCause.RELAY_INCOMPATIBLE }?.problemMessage()?.let { translate(it) },
    )
}

/**
 * What waits on this device: one row for each reason, in the order a change goes through them,
 * then one for each person whose share of today this device used up.
 */
private suspend fun RememberStateFlowScope.nativeSyncWaiting(
    model: NativeSyncModel,
): List<NativeAccountSyncState.Waiting> {
    val snapshot = model.snapshot
    val reasons = NativeInboxReason.entries.mapNotNull { reason ->
        val count = snapshot.inbox[reason]?.takeIf { it > 0 } ?: return@mapNotNull null
        val look = reason.look
        NativeAccountSyncState.Waiting(
            key = "reason.${reason.name}",
            icon = look.icon,
            title = translate(look.title),
            text = translate(look.text),
            count = translate(Res.plurals.native_sync_changes_plural, count, count),
        )
    }
    val overLimit = snapshot.overLimit.map { id ->
        NativeAccountSyncState.Waiting(
            key = "limit.$id",
            icon = Icons.Outlined.Speed,
            title = translate(Res.string.native_sync_over_limit, nativeSyncSenderName(model.inputs.people, id)),
            text = translate(Res.string.native_sync_over_limit_text),
            // What waits with them is theirs to count.
            count = null,
        )
    }
    return reasons + overLimit
}

/**
 * Whom a share of the intake is of: a person by name; a device whose person this device could not
 * tell, by its own name.
 */
private suspend fun RememberStateFlowScope.nativeSyncSenderName(
    people: List<NativePerson>,
    id: Id,
): String {
    people.firstOrNull { it.id == id }?.let { person ->
        return nativePersonName(person)
    }
    val device = people.firstNotNullOfOrNull { person -> person.devices.firstOrNull { it.id == id } }
    return nativeDeviceName(device?.label, id)
}

private class NativeWaitLook(
    val icon: ImageVector,
    val title: StringResource,
    val text: StringResource,
)

private val NativeInboxReason.look: NativeWaitLook
    get() = when (this) {
        NativeInboxReason.Key -> NativeWaitLook(
            icon = Icons.Outlined.Key,
            title = Res.string.native_sync_waiting_key_title,
            text = Res.string.native_sync_waiting_key_text,
        )

        NativeInboxReason.Removal -> NativeWaitLook(
            icon = Icons.Outlined.RemoveCircleOutline,
            title = Res.string.native_sync_waiting_removal_title,
            text = Res.string.native_sync_waiting_removal_text,
        )

        NativeInboxReason.Earlier -> NativeWaitLook(
            icon = Icons.Outlined.History,
            title = Res.string.native_sync_waiting_earlier_changes_title,
            text = Res.string.native_sync_waiting_earlier_changes_text,
        )

        NativeInboxReason.NextPass -> NativeWaitLook(
            icon = Icons.Outlined.Update,
            title = Res.string.native_sync_waiting_next_sync_title,
            text = Res.string.native_sync_waiting_next_sync_text,
        )
    }

/**
 * How the last round of fetching of the link went: its end, and what else it came to; "not
 * checked yet" while a link that holds the relay has run none; null where no link checks.
 */
private suspend fun RememberStateFlowScope.nativeSyncMailbox(
    snapshot: NativeSyncSnapshot,
): NativeAccountSyncState.Mailbox? {
    val check = snapshot.mailbox
    if (check == null && (!snapshot.running || snapshot.relay == null)) return null
    val round = check?.round
    val end = check?.end
    val taken = round?.taken?.takeIf { end == NativeFetchEnd.Done && it > 0 }
    val title = when {
        end == NativeFetchEnd.Failed && check.incomplete ->
            translate(Res.string.native_sync_mailbox_incomplete)

        taken != null -> translate(Res.plurals.native_sync_mailbox_taken_plural, taken, taken)

        else -> translate(end.mailboxTitle)
    }
    val extras = listOfNotNull(
        if (snapshot.mailboxLimited) translate(Res.string.native_sync_mailbox_limited) else null,
        round?.refused?.takeIf { it > 0 }
            ?.let { translate(Res.plurals.native_sync_mailbox_refused_plural, it, it) },
        round?.left?.takeIf { it > 0 }
            ?.let { translate(Res.plurals.native_sync_mailbox_left_plural, it, it) },
    )
    return NativeAccountSyncState.Mailbox(
        health = end.mailboxHealth(incomplete = check?.incomplete == true),
        title = title,
        text = extras.takeIf { it.isNotEmpty() }?.joinToString(translate(Res.string.generic_list_separator)),
        at = check?.at,
    )
}

/** Unfinished work is reported separately from a failed mailbox check. */
private fun NativeFetchEnd?.mailboxHealth(incomplete: Boolean): KeyguardDevicesState.Health = when (this) {
    NativeFetchEnd.Done -> KeyguardDevicesState.Health.OK
    NativeFetchEnd.NoAccount -> KeyguardDevicesState.Health.ERROR
    NativeFetchEnd.Failed -> if (incomplete) KeyguardDevicesState.Health.NEUTRAL else KeyguardDevicesState.Health.ERROR
    else -> KeyguardDevicesState.Health.NEUTRAL
}

/** What a round that ended so came to, where it took nothing; null before the first. */
private val NativeFetchEnd?.mailboxTitle: StringResource
    get() = when (this) {
        NativeFetchEnd.Done -> Res.string.native_sync_mailbox_nothing

        NativeFetchEnd.RetryLater -> Res.string.native_sync_mailbox_retry

        NativeFetchEnd.TicketRequired -> Res.string.native_sync_mailbox_ticket

        NativeFetchEnd.Unsupported -> Res.string.native_sync_mailbox_unsupported

        NativeFetchEnd.NoAccount,
        NativeFetchEnd.Failed,
        -> Res.string.native_sync_mailbox_failed

        null -> Res.string.native_sync_mailbox_not_yet
    }

/**
 * What [storage] says on a screen: its total, the parts that take anything, the items' where none
 * does, and the files only on other devices with their size, where any are.
 */
internal suspend fun RememberStateFlowScope.nativeStorageState(
    storage: NativeStorage,
): NativeAccountSyncState.Storage {
    val parts = listOf(
        NativeStoragePart(NativeAccountSyncState.StorageKind.Items, storage.items, Res.string.native_storage_items),
        NativeStoragePart(NativeAccountSyncState.StorageKind.Files, storage.files, Res.string.native_storage_files),
        NativeStoragePart(
            NativeAccountSyncState.StorageKind.Waiting,
            storage.waiting,
            Res.string.native_storage_waiting,
        ),
    )
    val segments = parts
        .filter { it.bytes > 0 }
        .ifEmpty { parts.take(1) }
        .map { part ->
            NativeAccountSyncState.Segment(
                kind = part.kind,
                bytes = part.bytes,
                label = translate(part.label),
                size = nativeStorageSize(part.bytes),
            )
        }
    val elsewhere = storage.elsewhere.takeIf { it > 0 }?.let { count ->
        translate(
            Res.string.generic_detail_pair,
            translate(Res.plurals.native_storage_elsewhere_plural, count, count),
            nativeStorageSize(storage.elsewhereBytes),
        )
    }
    return NativeAccountSyncState.Storage(
        total = nativeStorageSize(storage.total),
        segments = segments.toPersistentList(),
        elsewhere = elsewhere,
    )
}

private class NativeStoragePart(
    val kind: NativeAccountSyncState.StorageKind,
    val bytes: Long,
    val label: StringResource,
)

/** How sync works, what waits to be sent, and what waits here; a title and a text each. */
private val nativeSyncNotes = persistentListOf(
    Res.string.app_link_how_sync_title to Res.string.native_devices_how_sync_text,
    Res.string.native_sync_sending_section_title to Res.string.native_sync_how_sending_text,
    Res.string.native_sync_waiting_section_title to Res.string.native_sync_how_waiting_text,
)
