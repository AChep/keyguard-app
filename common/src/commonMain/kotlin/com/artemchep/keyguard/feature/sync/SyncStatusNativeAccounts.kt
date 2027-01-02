package com.artemchep.keyguard.feature.sync

import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.common.model.DSyncStatus
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeTokenFlow
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeSyncHeadline
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeSyncInputs
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeSyncModel
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeSyncSummary
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.nativeSyncDevices
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.nativeSyncInputsFlow
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.nativeSyncModel
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.nativeSyncPeerLabel
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.nativeSyncSummary
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.nativeWaitCount
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.title
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceIssue
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncStatus
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.native_device_versions_short
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** How many devices the popup lists under the row of an account. */
private const val MAX_DEVICES = 5

/**
 * What the row of each native account in the [status] says, as the account's screen reads it from
 * the [db], its [people] and its [sync].
 */
internal fun RememberStateFlowScope.syncStatusNativeFlow(
    status: Flow<DSyncStatus>,
    db: VaultDatabaseManager,
    people: NativeAccountPeople,
    sync: NativeSyncStatus,
): Flow<Map<String, SyncStatusState.Native?>> = syncStatusNativeFlow(
    accountIds = status.map { now ->
        now.accounts
            .filter { it.type == AccountType.NATIVE }
            .mapTo(mutableSetOf()) { it.id.id }
    },
    inputs = { accountId ->
        nativeSyncInputsFlow(
            people = people.peopleNow(accountId),
            snapshots = sync.status(
                accountId,
                // The popup already observes the account's local waits in its global status.
                waitsFlow = status.map { now ->
                    now.accounts.firstOrNull { it.id.id == accountId }?.itemWaits ?: DItemWaits.Checking
                }.distinctUntilChanged(),
            ),
            tokenFlow = db.nativeTokenFlow(accountId),
        )
    },
)

/**
 * What the row of each native account of [accountIds] says, by the local id of the account; `null`
 * until its [inputs] are read, which wait for the lock of the vault, and where that fails. They
 * are read again only where the ids change.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun RememberStateFlowScope.syncStatusNativeFlow(
    accountIds: Flow<Set<String>>,
    inputs: suspend (accountId: String) -> Flow<NativeSyncInputs?>,
): Flow<Map<String, SyncStatusState.Native?>> = accountIds
    .distinctUntilChanged()
    .flatMapLatest { ids ->
        if (ids.isEmpty()) return@flatMapLatest flowOf(emptyMap())
        val rows = ids.map { accountId ->
            flow {
                emit(accountId to null)
                emitAll(inputs(accountId).map { accountId to it?.let(::nativeSyncModel)?.let { syncStatusNative(it) } })
            }.catch {
                // The popup shows the other accounts too.
                emit(accountId to null)
            }
        }
        combine(rows) { it.toMap() }
    }

/** What the row of a native account says of its [model], which the account's screen shows in full. */
internal suspend fun RememberStateFlowScope.syncStatusNative(model: NativeSyncModel): SyncStatusState.Native {
    val summary = nativeSyncSummary(model)
    val detail = syncStatusDetail(model, summary)
    val row = SyncStatusState.Native(
        title = summary.title.takeIf { detail == null && showsTitle(model) },
        text = detail ?: summary.peersText,
        lastExchangeAt = summary.lastExchangeAt.takeIf { detail == null },
        hasDeviceIssues = model.deviceIssues.isNotEmpty(),
    )
    // The row says all there is to one device, and a removed one syncs with none.
    if (model.own.stopped || model.peers.size < 2) return row
    val devices = nativeSyncDevices(model)
    return row.copy(
        devices = devices.take(MAX_DEVICES).toImmutableList(),
        onShowAll = if (devices.size > MAX_DEVICES) {
            // The sync screen, not the devices screen, which has no devices of the guests.
            { navigateInstead(NativeAccountSyncRoute(model.inputs.token.id)) }
        } else {
            null
        },
    )
}

/** A headline that takes the second line in place of the last exchange. */
private suspend fun RememberStateFlowScope.syncStatusDetail(
    model: NativeSyncModel,
    summary: NativeSyncSummary,
): String? = when (val headline = summary.headline) {
    is NativeSyncHeadline.ItemsWaiting -> nativeWaitCount(headline.items)

    is NativeSyncHeadline.DeviceAttention -> {
        // A single peer has no list to expand. Identify the obstacle here too.
        val peer = model.peers.singleOrNull { it.row.device in model.deviceIssues }
        if (peer != null) {
            val issue = model.deviceIssues.getValue(peer.row.device)
            val title = if (issue is NativeDeviceIssue.VersionMismatch) {
                Res.string.native_device_versions_short
            } else {
                issue.title
            }
            translate(Res.string.generic_detail_pair, translate(title), nativeSyncPeerLabel(peer))
        } else {
            summary.title
        }
    }

    NativeSyncHeadline.CheckingChanges,
    NativeSyncHeadline.ChangesUnavailable,
    is NativeSyncHeadline.Waiting,
    NativeSyncHeadline.Incoming,
    NativeSyncHeadline.FirstSync,
    NativeSyncHeadline.Alone,
    -> summary.title

    // Retain the higher-priority headline when the side of the row already has a status.
    else -> summary.title.takeIf { model.deviceIssues.isNotEmpty() }
}

/** Whether the title fits the side of the row, and says what the status of the account does not. */
private fun showsTitle(model: NativeSyncModel): Boolean = when (model.headline) {
    // Nothing waits, but nothing was ever exchanged either.
    NativeSyncHeadline.InSync -> model.peers.any { peer ->
        val presence = model.presence[peer.row.device]
        presence != null && (presence.connected || presence.lastMet != null)
    }

    NativeSyncHeadline.Connecting,
    NativeSyncHeadline.Paused,
    -> true

    else -> false
}
