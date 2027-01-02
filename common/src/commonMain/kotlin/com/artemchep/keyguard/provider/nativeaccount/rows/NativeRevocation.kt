package com.artemchep.keyguard.provider.nativeaccount.rows

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.KeyState
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.pass.RebuildRules
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore

/** Check every precondition before changing a cached fact, ask, timer or row. */
internal class NativeRevocation(
    private val database: Database,
    private val store: NativeAccountStore,
    private val rules: RebuildRules,
    private val revoke: Revoke,
) {
    private val accountId = store.accountId
    private val entries = database.nativeEntryQueries

    /** A single known grant. Other removals can change more than one writer or collection. */
    fun affected(collections: Set<Id>): Id? {
        val grant = rules.state.counting[revoke.grant] as? Grant ?: return null
        val collection = grant.collection
        val held = store.statementHoldings()
        val before = held.copy(statements = held.statements - revoke.id)
        val old = AccountState.of(before)
        val eligible = revoke.id in rules.state.counting && rules.state.isActive(store.device) &&
            collection in old.collections && old.accessOf(store.person, collection) != null &&
            !entries.rebuildDependsOn(accountId, revoke.id.toByteArray()).executeAsOne() &&
            localKeys(collection, KeyState.of(before, old))
        return collection.takeIf { eligible && (it in collections || firstLoss(it, collections)) }
    }

    /**
     * Closing a key changes write access. Opening a key already used by a header can also
     * change a foreign cut-off or a missing reference. Allow only new, unused generations.
     */
    private fun localKeys(
        collection: Id,
        old: KeyState,
    ): Boolean {
        val declared = revoke.keys.declarations
        val fresh = declared.mapTo(mutableSetOf()) { it.key }
        if (declared.any { it.collection != collection } || old.after.keys.any { it.key in fresh }) return false
        val boxes = revoke.keys.boxes.filter { it.person == store.person }
        val acquired = rules.keys.held - old.held
        return boxes.all { fresh.containsAll(it.keys) } &&
            acquired.all { it.collection == collection } && unused(acquired)
    }

    private fun unused(acquired: Set<CollectionKey>): Boolean {
        if (acquired.isEmpty()) return true
        val keys = acquired.map { it.key.toByteArray() }
        return keys.size <= MAX_IDS && !entries.hasGeneration(accountId, keys).executeAsOne()
    }

    /** Merged losses, view/folder reclassification and ownership changes use the full evaluator. */
    private fun firstLoss(
        collection: Id,
        collections: Set<Id>,
    ): Boolean {
        val bytes = collection.toByteArray()
        val copy = database.nativeCopyQueries.getCopiesOf(accountId, bytes).executeAsList().singleOrNull()
        val name = ItemIds.CollectionItem.toByteArray()
        return rules.state.accessOf(store.person, collection) == null &&
            copy?.loss.contentEquals(revoke.id.toByteArray()) &&
            database.collectionQueries.getByCollectionId(collection.toString()).executeAsOneOrNull()
                ?.accountId == accountId &&
            !entries.hasPlacedEntries(accountId, store.person.toByteArray()).executeAsOne() &&
            collections.none { entries.hasOtherOwner(accountId, it.toByteArray(), name, bytes).executeAsOne() }
    }

    /** The freeze has already erased purged payloads and excluded foreign witnesses. */
    fun clearTimers(collection: Id) {
        database.nativePayloadQueries.clearLostTimers(accountId, collection.toByteArray(), revoke.id.toByteArray())
    }

    fun removeLiveRows(
        collection: Id,
        ensureActive: () -> Unit,
    ) {
        val items = entries.placedItems(accountId, collection.toByteArray()).executeAsList()
            .map { Id.of(it) }.filterNot { it == ItemIds.CollectionItem }
        for (batch in items.chunked(MAX_IDS)) {
            ensureActive()
            database.nativeCopyQueries.deleteLostCiphers(accountId, batch.map(ItemIds::text))
        }
        // A kept copy can reuse the live cipher id without a cascading delete.
        database.nativeItemConflictQueries.deleteByCollection(accountId, collection.toString())
        database.collectionQueries.deleteByCollectionId(collection.toString())
    }

    private companion object {
        const val MAX_IDS = 256
    }
}
