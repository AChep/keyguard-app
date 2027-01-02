package com.artemchep.keyguard.feature.auth.nativeaccount.waiting

import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.feature.auth.nativeaccount.review.reviewFieldLabel
import com.artemchep.keyguard.feature.detail.DetailBinding
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.screen.itemCollection
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncStatus
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeWaitingDetail
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeWaitingSync
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_sync_guidance
import com.artemchep.keyguard.res.native_sync_guidance_own
import com.artemchep.keyguard.res.native_value_not_received
import com.artemchep.keyguard.res.native_value_unavailable
import com.artemchep.keyguard.res.native_waiting_earlier_text
import com.artemchep.keyguard.res.native_waiting_headline
import com.artemchep.keyguard.res.native_waiting_item_earlier
import com.artemchep.keyguard.res.native_waiting_password
import com.artemchep.keyguard.res.native_waiting_values_text
import com.artemchep.keyguard.res.password
import com.artemchep.keyguard.res.syncstatus_status_failed
import com.artemchep.keyguard.res.syncstatus_status_syncing
import com.artemchep.keyguard.res.syncstatus_sync_now
import com.artemchep.keyguard.res.unknown
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import org.jetbrains.compose.resources.StringResource

/** A permission or revision change invalidates an old point read before its replacement arrives. */
internal data class NativeWaitingSelection(
    val accountId: String,
    val itemId: String,
    val collectionId: String,
    val revision: Long,
    val showFields: Boolean,
) {
    override fun toString() = "NativeWaitingSelection([redacted])"
}

internal fun waitingSelection(
    account: DAccount?,
    item: DSecret?,
    collections: List<DCollection>,
    verified: Boolean,
): NativeWaitingSelection? {
    val collection = item?.let { account?.itemCollection(it, collections) } ?: return null
    return NativeWaitingSelection(
        accountId = item.accountId,
        itemId = item.id,
        collectionId = collection.id,
        revision = item.revision,
        showFields = !collection.hidePasswords && (!item.reprompt || verified),
    )
}

internal class NativeWaitingNotices(
    val selection: NativeWaitingSelection,
    val items: List<VaultViewItem>,
)

@OptIn(ExperimentalCoroutinesApi::class)
internal fun DetailBinding.nativeWaitingNotices(
    account: DAccount,
    cipher: DSecret,
    collections: List<DCollection>,
    verified: Flow<Boolean>,
    sync: NativeSyncStatus,
    queueSyncById: QueueSyncById,
): Flow<NativeWaitingNotices?> = verified
    .map { waitingSelection(account, cipher, collections, it) }
    .distinctUntilChanged()
    .flatMapLatest { selection ->
        if (selection == null) return@flatMapLatest flowOf(null)
        val detail = sync.itemWaits.detail(
            selection.accountId,
            selection.itemId,
            selection.collectionId,
            selection.showFields,
            revision = selection.revision,
        )
        combine(detail, sync.waitingSync(selection.accountId)) { changes, status ->
            if (changes == null) return@combine null
            val notices = waitingNotices(changes, status) {
                runIfCurrent {
                    queueSyncById(AccountId(selection.accountId)).launchIn(appScope)
                }
            }
            NativeWaitingNotices(selection, notices)
        }.onStart { emit(null) }
    }
    .distinctUntilChanged()

/** Only localized schema labels can reach the UI. A placeholder has no value or interactions. */
internal suspend fun RememberStateFlowScope.waitingNotices(
    detail: NativeWaitingDetail,
    status: NativeWaitingSync,
    sync: () -> Unit,
): List<VaultViewItem> = buildList {
    val labels = detail.fieldLabels()
    if (detail.withheld || detail.missing.isNotEmpty() || detail.unavailable.isNotEmpty()) {
        add(
            VaultViewItem.Info(
                id = "waiting.values",
                name = translate(
                    if (Res.string.password in labels) {
                        Res.string.native_waiting_password
                    } else {
                        Res.string.native_waiting_headline
                    },
                ),
                message = translate(
                    when {
                        detail.missing.isEmpty() -> Res.string.native_waiting_values_text
                        detail.privateChanges -> Res.string.native_sync_guidance_own
                        else -> Res.string.native_sync_guidance
                    },
                ),
            ),
        )
        labels.entries.forEachIndexed { index, (label, status) ->
            add(
                VaultViewItem.Action(
                    id = "waiting.field.$index",
                    title = translate(label),
                    text = translate(status),
                    enabled = true,
                ),
            )
        }
    }
    if (detail.earlier) {
        add(
            VaultViewItem.Info(
                id = "waiting.earlier",
                name = translate(Res.string.native_waiting_item_earlier),
                message = translate(Res.string.native_waiting_earlier_text),
            ),
        )
    }
    if (status.failure != null) {
        add(
            VaultViewItem.Info(
                id = "waiting.failure",
                name = translate(Res.string.syncstatus_status_failed),
                message = translate(status.failure.waitingMessage),
            ),
        )
    }
    add(waitingSyncAction(status.busy, sync))
}

private suspend fun RememberStateFlowScope.waitingSyncAction(
    busy: Boolean,
    sync: () -> Unit,
): VaultViewItem = if (busy) {
    VaultViewItem.Action(
        id = "waiting.sync",
        title = translate(Res.string.syncstatus_status_syncing),
        enabled = true,
    )
} else {
    VaultViewItem.Button(id = "waiting.sync", text = translate(Res.string.syncstatus_sync_now), onClick = sync)
}

internal fun NativeWaitingDetail.fieldLabels(): Map<StringResource, StringResource> {
    if (withheld) return emptyMap()
    return buildMap {
        // Several paths may describe elements of one list. Prefer neutral wording when in doubt.
        for (path in missing.sorted()) put(reviewFieldLabel(path), Res.string.native_value_not_received)
        for (path in unavailable.sorted()) put(reviewFieldLabel(path), Res.string.native_value_unavailable)
        remove(Res.string.unknown)
    }
}
