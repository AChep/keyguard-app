package com.artemchep.keyguard.provider.nativeaccount.save

import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.answerItem
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeCopyReader
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeExcluded
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopies
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativePayloadState
import kotlinx.coroutines.flow.Flow
import kotlin.time.Instant

internal enum class NativeReviewPayload { Held, Missing, Unavailable }

private fun Database.reviewPayload(
    accountId: String,
    id: Id,
) = when (nativePayloadQueries.getStateByEntryId(accountId, id.toByteArray()).executeAsOneOrNull()) {
    NativePayloadState.HELD -> NativeReviewPayload.Held
    null -> NativeReviewPayload.Missing
    else -> NativeReviewPayload.Unavailable
}

/** Null without a deletion means the value is unavailable. It must never become an empty value. */
internal data class NativeAlternative(
    val entry: Id,
    val device: Id,
    val author: Id?,
    val time: Instant,
    val deleted: Boolean,
    val json: String?,
    val payload: NativeReviewPayload = NativeReviewPayload.Unavailable,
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
    val missing: Boolean get() = alternatives.any { !it.deleted && it.payload == NativeReviewPayload.Missing }

    override fun toString(): String = "NativeConflict([redacted])"
}

internal class NativeReviewSnapshot(
    val target: NativeReviewTarget,
    val title: String?,
    val fields: List<NativeConflict>,
)

/** Discover conflicts from projected rows. Only a protected point read opens the versions. */
internal class NativeReview(
    private val reads: NativeItemReads,
    private val save: NativeAccountSave,
) {
    private val primitives get() = reads.primitives

    fun index(
        accountId: String,
        includeNames: Boolean = false,
        cipherId: String? = null,
    ): Flow<NativeConflictIndex> = reads.observe(
        accountId,
        failed = NativeConflictIndex.Failed,
        restricted = NativeConflictIndex.Restricted,
        tables = { listOf(it.nativeItemConflictQueries.getByAccountId(accountId)) },
    ) { database, store ->
        NativeReviewItems(database, store, primitives).index(includeNames, cipherId)
    }

    /** Only recheck identifiers and availability here. Never reopen values in a background observer. */
    fun isCurrent(
        accountId: String,
        snapshot: NativeReviewSnapshot,
    ): Flow<Boolean> = reads.observe(
        accountId,
        failed = false,
        restricted = false,
        tables = {
            listOf(
                it.nativeItemConflictQueries.getByAccountId(accountId),
                it.nativePayloadQueries.getHeldSize(accountId),
            )
        },
    ) { database, store ->
        val current = NativeReviewItems(database, store, primitives).selected(snapshot.target.id)?.target
        current == snapshot.target && snapshot.fields.all { field ->
            field.alternatives.all { it.deleted || database.reviewPayload(accountId, it.entry) == it.payload }
        }
    }

    suspend fun conflicts(
        accountId: String,
        cipherId: String,
    ): List<NativeConflict> = reads.locked(accountId) { database, store ->
        val target = NativeReviewItems(database, store, primitives).selected(cipherId)?.target
            ?: throw NativeItemChangedException()
        conflicts(database, store, target)
    }

    suspend fun snapshot(
        accountId: String,
        expected: NativeReviewTarget,
        refresh: Boolean,
    ): NativeReviewSnapshot = reads.locked(accountId) { database, store ->
        val row = NativeReviewItems(database, store, primitives).selected(expected.id)
            ?: throw NativeItemChangedException()
        val item = row.target
        val requiresVerification = item.reprompt && !expected.reprompt
        val changed = !refresh && item.revision != expected.revision
        if (item.collectionId != expected.collectionId || requiresVerification || changed) {
            throw NativeItemChangedException()
        }
        NativeReviewSnapshot(item, row.title, conflicts(database, store, item))
    }

    suspend fun resolve(
        accountId: String,
        reviewed: NativeConflict,
        selected: Id,
    ) {
        reads.locked(accountId) { database, store ->
            val id = reviewed.read.id
            // A change to an alternative need not change the displayed value. Compare the
            // complete choice set again in the same transaction as the revision-checked save.
            val item = NativeReviewItems(database, store, primitives).selected(id)?.target
                ?.takeIf { it.canEdit && it.revision == reviewed.read.revision } ?: throw NativeItemChangedException()
            val current = conflicts(database, store, item).singleOrNull { it == reviewed && it.complete }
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
        target: NativeReviewTarget,
    ): List<NativeConflict> {
        val collection = Id.parseHex(target.collectionId)
        val item = ItemIds.item(target.id) ?: throw NativeItemChangedException()
        val read = NativeRead(NativeRowKind.Cipher, target.id, target.revision)
        val view = ItemKey(store.person, ItemIds(primitives).view(collection, item))
        val shared = alternatives(database, store, read, ItemKey(collection, item))
        if (store.giverState().keys.privatePart != store.person) return shared
        return shared + alternatives(database, store, read, view)
    }

    private fun alternatives(
        database: Database,
        store: NativeAccountStore,
        read: NativeRead,
        key: ItemKey,
    ): List<NativeConflict> {
        val statements = store.statements()
        return answerItem(store, key).fields.mapNotNull { (path, answer) ->
            val field = answer.field
            if (field.pendingCut || field.alsoThere.isEmpty()) return@mapNotNull null
            val rows = (listOfNotNull(field.winner) + field.alsoThere.sorted()).map { id ->
                val header = checkNotNull(store.header(id)).header
                val writer = statements.statements[header.device] ?: statements.keptBeside[header.device]
                val deleted = path in header.change.deleted
                val payload = if (deleted) {
                    NativeReviewPayload.Unavailable
                } else {
                    database.reviewPayload(store.accountId, id)
                }
                val value = if (payload == NativeReviewPayload.Held) {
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
                    payload,
                )
            }
            NativeConflict(read, key.collection == store.person, path.value, field.winner, rows)
        }.sortedBy { it.path }
    }

    suspend fun excluded(
        accountId: String,
        collection: Id,
    ): List<NativeExcluded> = reads.locked(accountId) { database, store ->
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
    ): Map<FieldPath, String> = reads.locked(accountId) { database, store ->
        val held = database.nativeCopyQueries
            .getCopyMemberships(accountId, collection.toByteArray(), listOf(change.entry.toByteArray()))
            .executeAsList().any { it.payload == 1L }
        if (!held) return@locked emptyMap()
        val values = store.keptPayloadValues(change.entry, collection).orEmpty()
        values.associate { FieldPath(it.path) to it.value }.filterKeys { it in change.paths }
    }
}
