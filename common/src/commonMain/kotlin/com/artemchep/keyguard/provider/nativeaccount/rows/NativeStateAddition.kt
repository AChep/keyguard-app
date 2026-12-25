package com.artemchep.keyguard.provider.nativeaccount.rows

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.KeyState
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.Create
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import com.artemchep.keyguard.feature.nativeaccount.model.Rename
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeRebuild

/**
 * Check every precondition before writing a row. Host statements that add state, and are named
 * by no held header and place nothing, change no fact, winner, ask or timer: only the `profile`,
 * `organization` and `collection` rows read what they change.
 */
internal class NativeStateAddition(
    private val database: Database,
    private val store: NativeAccountStore,
    private val rows: NativeAccountRows,
    private val pass: NativeRebuild,
    private val added: List<Statement>,
) {
    private val accountId = store.accountId
    private val entries = database.nativeEntryQueries
    private val rules = pass.rules

    /** The readable collections whose row to write again; null where only the rebuild can tell. */
    fun collections(): List<Id>? {
        val eligible = added.all(::eligible) && added.any(::addsState) &&
            added.all { independent(it.id) && !placed(it.id) }
        if (!eligible) return null
        val held = store.statementHoldings()
        val before = held.copy(statements = held.statements - added.mapTo(mutableSetOf()) { it.id })
        val old = AccountState.of(before)
        val gained = gained(old)
        val stored = rows.readableCollections(pass).associateWith(rows::storedReadOnly)
        val safe = gained != null && active(old) && keys(KeyState.of(before, old)) && rowsKnown(stored)
        return if (safe) select(stored, gained.orEmpty()) else null
    }

    private fun eligible(statement: Statement): Boolean =
        addsState(statement) || (statement is DeviceAdd && statement.id != store.device)

    private fun independent(id: Id): Boolean = !entries.rebuildDependsOn(accountId, id.toByteArray()).executeAsOne()

    private fun placed(id: Id): Boolean = entries.hasPlacedEntries(accountId, id.toByteArray()).executeAsOne()

    private fun active(old: AccountState): Boolean = old.isActiveDeviceOf(store.device, store.person) &&
        rules.state.isActiveDeviceOf(store.device, store.person)

    /** A key acquired for a generation a held header uses can change a fact or a winner. */
    private fun keys(old: KeyState): Boolean {
        if (old.privatePart != rules.keys.privatePart) return false
        val acquired = rules.keys.held - old.held
        return acquired.isEmpty() || unused(acquired)
    }

    /**
     * A header reads its `gen` as a key of its own collection (`KeyState.holds`), and its secret
     * is stored by collection and key: a header of another collection with the same key id reads
     * nothing new. No header depends on an added statement or is placed under its id, so each
     * stays where it is placed.
     */
    private fun unused(acquired: Set<CollectionKey>): Boolean = acquired.size <= MAX_IDS &&
        acquired.groupBy({ it.collection }, { it.key }).none { (collection, keys) ->
            val gens = keys.distinct().map { it.toByteArray() }
            entries.hasCollectionGeneration(accountId, collection.toByteArray(), gens).executeAsOne()
        }

    /**
     * The collections the person gains access to, before row ownership is applied; null where
     * they lose one, or where one gained has entries: erasure reads whether access is null.
     */
    private fun gained(old: AccountState): Set<Id>? {
        val before = accessed(old)
        val after = accessed(rules.state)
        val gained = after - before
        return gained.takeIf { after.containsAll(before) && gained.none(::placed) }
    }

    private fun accessed(state: AccountState): Set<Id> = state.access.keys
        .filter { it.person == store.person }
        .mapTo(mutableSetOf()) { it.collection }

    /**
     * [stored] is the stored `readOnly` of each readable collection. The rebuild deletes every
     * stored row outside it. A readable collection without a row and with entries is one whose
     * id another account held: its items need the rebuild.
     */
    private fun rowsKnown(stored: Map<Id, Boolean?>): Boolean {
        val ids = stored.keys.mapTo(mutableSetOf()) { it.toString() }
        return rows.collectionRowIds().all(ids::contains) &&
            stored.none { (collection, readOnly) -> readOnly == null && placed(collection) }
    }

    /** Missing rows, rows of a collection gained, and rows whose `readOnly` is stale. */
    private fun select(
        stored: Map<Id, Boolean?>,
        gained: Set<Id>,
    ): List<Id> = stored.filter { (collection, readOnly) ->
        readOnly == null || collection in gained || readOnly != rows.readOnly(collection, rules.state, rules.keys)
    }.keys.toList()

    companion object {
        private const val MAX_IDS = 256

        /** The host kinds that add state without carrying a cut-off. */
        fun addsState(statement: Statement): Boolean = when (statement) {
            is Grant, is PersonAdd, is Create, is Rename, is Rekey, is Settings -> true
            else -> false
        }
    }
}
