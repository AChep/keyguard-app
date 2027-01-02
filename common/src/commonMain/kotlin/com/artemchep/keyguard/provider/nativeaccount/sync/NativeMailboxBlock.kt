package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxIds
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxKind

/** Only the queued keys of the message that hit the terminal size limit. */
internal class NativeMailboxBlock(
    val local: Id,
    val stateNumber: Long,
    val rows: NativeOutboxIds,
)

// Each key needs at most two bind parameters in addition to the account.
private const val KEY_BATCH = 450

private data class QueuedKey(
    val receiver: Id,
    val kind: String,
    val id: Id,
)

/**
 * An outbox can change without a new statement or relay connection. Require the
 * complete refused message to still be pending, even when the counts stayed the same.
 */
internal fun pendingMailboxBlocks(
    database: Database,
    store: NativeAccountStore,
    blocks: Map<Id, NativeMailboxBlock>,
): Set<Id> {
    if (blocks.isEmpty() || !store.relayStorage) return emptySet()
    val number = store.stateNumber()
    val keys = blocks.flatMap { (receiver, block) ->
        if (block.local != store.device || block.stateNumber != number) return@flatMap emptyList()
        block.rows.statements.map { QueuedKey(receiver, NativeOutboxKind.STATEMENT, it) } +
            block.rows.entries.map { QueuedKey(receiver, NativeOutboxKind.ENTRY, it) }
    }
    val pending = keys.mapTo(mutableSetOf()) { it.receiver }
    keys.chunked(KEY_BATCH).forEach { batch ->
        val queued = database.nativeOutboxQueries.getPendingKeys(
            accountId = store.accountId,
            receivers = batch.map { it.receiver }.distinct().map(Id::toByteArray),
            objectIds = batch.map { it.id }.distinct().map(Id::toByteArray),
        ) { receiver, kind, id -> QueuedKey(Id.of(receiver), kind, Id.of(id)) }
            .executeAsList()
            .toHashSet()
        batch.forEach { if (it !in queued) pending.remove(it.receiver) }
    }
    return pending
}
