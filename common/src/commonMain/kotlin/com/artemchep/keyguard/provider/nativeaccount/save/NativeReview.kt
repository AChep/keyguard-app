package com.artemchep.keyguard.provider.nativeaccount.save

import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.PayloadState
import com.artemchep.keyguard.feature.nativeaccount.pass.answerItem
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeCopyReader
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeExcluded
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopies
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import com.artemchep.keyguard.provider.nativeaccount.store.within
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.time.Instant

/** Null without a deletion means the value is unavailable. It must never become an empty value. */
internal data class NativeAlternative(
    val entry: Id,
    val device: Id,
    val author: Id?,
    val time: Instant,
    val deleted: Boolean,
    val json: String?,
) {
    val available: Boolean get() = deleted || json != null

    override fun toString(): String = "NativeAlternative([redacted])"
}

internal data class NativeConflict(
    val read: NativeRead,
    val view: Boolean,
    val path: String,
    val winner: Id?,
    val alternatives: List<NativeAlternative>,
) {
    val complete: Boolean get() = alternatives.all { it.available }

    override fun toString(): String = "NativeConflict([redacted])"
}

/** Point reads for the item screen. Only the selected field can be acknowledged by a save. */
internal class NativeReview(
    private val db: VaultDatabaseManager,
    private val primitives: Primitives,
    private val save: NativeAccountSave,
    /** The vault's statement snapshots, which a review's store takes the statements from. */
    private val snapshots: NativeStatementSnapshots? = null,
) {
    suspend fun conflicts(
        accountId: String,
        cipherId: String,
    ): List<NativeConflict> = locked(accountId) { database, store -> conflicts(database, store, cipherId) }

    suspend fun resolve(
        accountId: String,
        reviewed: NativeConflict,
        selected: Id,
    ) {
        locked(accountId) { database, store ->
            val id = reviewed.read.id
            // A change to an alternative need not change the displayed value. Compare the
            // complete choice set again in the same transaction as the revision-checked save.
            val current = conflicts(database, store, id).singleOrNull { it == reviewed && it.complete }
                ?: throw NativeItemChangedException()
            val choice = current.alternatives.single { it.entry == selected }
            val part = if (choice.deleted) {
                NativePartChange.Delete(current.path)
            } else {
                NativePartChange.Set(current.path, checkNotNull(choice.json), whole = true)
            }
            val change = if (current.view) {
                NativeChange.View(id, listOf(part), shown = true)
            } else {
                NativeChange.Parts(id, listOf(part), shown = true)
            }
            val command = NativeSave(listOf(change), listOf(current.read))
            save.inTransaction(database, accountId, command).requireSaved()
        }
    }

    private fun conflicts(
        database: Database,
        store: NativeAccountStore,
        cipherId: String,
    ): List<NativeConflict> {
        val row = database.cipherQueries.getByCipherId(cipherId).executeAsOneOrNull()
            ?.takeIf { it.accountId == store.accountId } ?: throw NativeItemChangedException()
        if (database.nativeCopyQueries.getRow(store.accountId, cipherId).executeAsOneOrNull() != null) {
            return emptyList()
        }
        val collection = Id.parseHex(row.data_.collectionIds.single())
        val item = ItemIds.item(cipherId) ?: throw NativeItemChangedException()
        val read = NativeRead(NativeRowKind.Cipher, cipherId, row.dataRevCounter)
        val view = ItemKey(store.person, ItemIds(primitives).view(collection, item))
        return alternatives(store, read, ItemKey(collection, item)) + alternatives(store, read, view)
    }

    private fun alternatives(
        store: NativeAccountStore,
        read: NativeRead,
        key: ItemKey,
    ): List<NativeConflict> {
        val statements = store.statements()
        return answerItem(store, key).fields.mapNotNull { (path, answer) ->
            val field = answer.field
            if (field.alsoThere.isEmpty()) return@mapNotNull null
            val rows = (listOfNotNull(field.winner) + field.alsoThere.sorted()).map { id ->
                val header = checkNotNull(store.header(id)).header
                val writer = statements.statements[header.device] ?: statements.keptBeside[header.device]
                val deleted = path in header.change.deleted
                val value = if (!deleted && store.payload(id) == PayloadState.Held) {
                    store.payloadValues(id)?.firstOrNull { it.path == path.value }?.value
                } else {
                    null
                }
                NativeAlternative(
                    id,
                    header.device,
                    writer?.by,
                    Instant.fromEpochMilliseconds(header.change.time.toLong()),
                    deleted,
                    value,
                )
            }
            NativeConflict(read, key.collection == store.person, path.value, field.winner, rows)
        }.sortedBy { it.path }
    }

    suspend fun excluded(
        accountId: String,
        collection: Id,
    ): List<NativeExcluded> = locked(accountId) { database, store ->
        val copies = NativeKeptCopies(database, store)
        if (collection !in copies.collections()) return@locked emptyList()
        val reader = NativeCopyReader(database, store, copies, collection, ensureActive = store.checkActive)
        reader.prepare()
        reader.excluded()
    }

    /** Check the frozen payload bit again. A later grant may have supplied new bytes. */
    suspend fun values(
        accountId: String,
        collection: Id,
        change: NativeExcluded,
    ): Map<FieldPath, String> = locked(accountId) { database, store ->
        val held = database.nativeCopyQueries
            .getCopyMemberships(accountId, collection.toByteArray(), listOf(change.entry.toByteArray()))
            .executeAsList().any { it.payload == 1L }
        if (!held) return@locked emptyMap()
        val values = store.keptPayloadValues(change.entry, collection).orEmpty()
        values.associate { FieldPath(it.path) to it.value }.filterKeys { it in change.paths }
    }

    private suspend fun <T> locked(
        accountId: String,
        block: (Database, NativeAccountStore) -> T,
    ): T = db.mutate("NativeReview") { database ->
        val context = currentCoroutineContext()
        database.transactionWithResult {
            val token = database.nativeAccountToken(accountId)
            if (token == null) throw NativeItemChangedException()
            val store = NativeAccountStore(
                database,
                token,
                primitives,
                checkActive = { context.ensureActive() },
                shared = snapshots?.within(this),
            )
            block(database, store)
        }
    }.bind()
}
