package com.artemchep.keyguard.feature.home.vault.screen

import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.feature.auth.nativeaccount.waiting.nativeWaitingNotices
import com.artemchep.keyguard.feature.auth.nativeaccount.waiting.waitingSelection
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeConflictIndex
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart

internal class VaultNativeItems(
    val conflict: VaultConflictAction? = null,
    val waiting: List<VaultViewItem> = emptyList(),
    val history: VaultViewItem.Action? = null,
)

internal class VaultDetailNative(
    private val sync: NativeSyncStatus,
    private val save: NativeAccountSave,
    private val queueSyncById: QueueSyncById,
    private val expectedCollectionId: String?,
    private val sessionId: String?,
) {
    /** A row opened from a collection must never follow the item into another collection. */
    fun guard(
        selected: Flow<VaultDetailTarget?>,
        accountId: String,
        itemId: String,
    ): Flow<VaultDetailTarget?> {
        val collectionId = expectedCollectionId ?: return selected
        val allowed = sync.itemWaits.canOpen(accountId, itemId, collectionId)
        return combine(selected, allowed) { target, readable ->
            target?.takeIf {
                val cipher = it.cipher
                readable && !cipher.isKeptCopy && !cipher.deleted && cipher.collectionIds.singleOrNull() == collectionId
            }
        }
    }

    fun observe(access: VaultDetailAccess): Flow<VaultNativeItems> = with(access) {
        val collection = account.itemCollection(cipher, collections) ?: return flowOf(VaultNativeItems())
        val conflicts = if (sessionId != null && !collection.hidePasswords) {
            save.review.index(cipher.accountId, cipherId = cipher.id)
                .onStart { emit(NativeConflictIndex.Checking) }
        } else {
            flowOf(null)
        }
        val waiting = binding.nativeWaitingNotices(
            account,
            cipher,
            collections,
            granted,
            sync,
            queueSyncById,
        )
        combine(conflicts, waiting) { index, notices ->
            VaultNativeItems(
                conflict = sessionId?.let { vaultConflictAction(index, it) },
                waiting = notices?.takeIf {
                    it.selection == waitingSelection(account, cipher, collections, granted.value)
                }?.items.orEmpty(),
                history = vaultHistoryAction(index, sessionId),
            )
        }
    }
}
