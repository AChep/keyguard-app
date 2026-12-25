@file:Suppress("ReturnCount") // A row is not written from the first reason it has none.

package com.artemchep.keyguard.provider.nativeaccount.rows

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCollection
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.nativeaccount.NativeCopyRow
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadValue
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.keep.mergedCopy
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.ItemAnswer
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeCopyReader
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopies
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptIds
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeRebuild
import com.artemchep.keyguard.provider.nativeaccount.store.NeedsLockedRebuild

/**
 * The rows the app reads that the kept copies of one native account have, inside the caller's
 * transaction: for each collection the device keeps a copy of, a read-only `collection` row, and
 * a `cipher` row for each item of the merged copy (`keep.mergedCopy`) that makes one, each with
 * an id of its own, and its attachments too. A row's id is the one the table `nativeCopyRow`
 * maps it to, while no other row holds it; else the first of the ids [NativeKeptIds] works out
 * for it that no other row holds: a row of an item, another copy's, or any row of another
 * account. A row never replaces a row that is not its own, and the table keeps the id taken, so
 * a pass and a rebuild give the same. Its values are those of the merged copy, opened from the
 * payloads the copies hold, whatever their state for the collection as the device reads it; the
 * person's view of it is the view of the item itself, so a mark shows on both. A link in such a
 * row holds the item's id, which leads to the item's own row where the device has one.
 *
 * A rebuild writes every one; a pass writes a copy's row again for its view and its folder, and
 * for nothing else.
 */
// One class for the rows of the copies: writing them, and the ids they take.
@Suppress("TooManyFunctions")
internal class NativeKeptRows(
    private val database: Database,
    private val store: NativeAccountStore,
    private val fields: NativeRowFields,
    private val ids: ItemIds,
    private val written: NativeRowsWritten?,
) {
    private val accountId = store.accountId
    private val copies = NativeKeptCopies(database, store)

    /** The ids of the copies' rows: worked out once, where a row is written. */
    private val keptIds: NativeKeptIds by lazy { store.keptIds() }
    private val queries = database.nativeCopyQueries

    /** Reuse opened values within an item and release them before reading the next one. */
    private val keptOpened = mutableMapOf<Id, Map<String, PayloadValue>>()

    /** The ids of each copy's rows the table maps, by item (null: the `collection` row), read once. */
    private val mapped = mutableMapOf<Id, MutableMap<Id?, String>>()

    /** The id each row of a copy has in this transaction, by collection and item, once worked out. */
    private val resolved = mutableMapOf<Pair<Id, Id?>, String>()

    /** Row ids retained by [writeCopies] during the final sweep. */
    class Written(
        val collections: Set<String>,
        val ciphers: Set<String>,
    )

    fun collections(): Set<Id> = copies.collections()

    /** Only one collection's kept verdicts may be resident at once. */
    fun singleReader(ensureActive: () -> Unit): NativeCopyReader? = collections().singleOrNull()?.let {
        NativeCopyReader(database, store, copies, it, withLiveScan = true, ensureActive = ensureActive)
    }

    /** Each copy draws its collection revision, then its visible items in id order. */
    fun writeCopies(
        context: NativeRowContext,
        pass: NativeRebuild?,
        collections: Set<Id>,
        release: () -> Unit,
    ): Written {
        val names = mutableSetOf<String>()
        val ciphers = mutableSetOf<String>()
        for (collection in collections) {
            fun write(
                item: Id,
                answer: ItemAnswer,
                local: NativeRowContext,
                revision: Long?,
            ): String? = try {
                if (revision != null) prefetch(collection, answer)
                writeCipher(collection, item, answer, local, revision)
            } finally {
                keptOpened.clear()
                release()
            }

            val rows = if (pass == null) {
                val items = mergedCopy(copies.copiesOf(collection)).items
                names += writeCollection(collection, items[ItemKey(collection, ItemIds.CollectionItem)], context)
                keptOpened.clear()
                val ordered = cipherIds(items.keys.asSequence().map { it.item })
                ordered.mapNotNullTo(mutableSetOf()) { item ->
                    val answer = items.getValue(ItemKey(collection, item))
                    write(item, answer, context, null)
                }
            } else {
                pass.ensureActive()
                val reader = pass.takeCopy()
                    ?: NativeCopyReader(database, store, copies, collection, ensureActive = pass.ensureActive)
                check(reader.collection == collection)
                val items = reader.prepare()
                val local = NativeRowContext(
                    collections = context.collections,
                    folderShows = context.folderShows,
                    viewOf = context.viewOf,
                    timeOf = { id -> reader.timeOf(id) ?: context.timeOf(id) },
                )
                names += writeCollection(collection, reader.answer(ItemIds.CollectionItem), local)
                keptOpened.clear()
                writeCiphers(collection, cipherIds(items.asSequence()), reader, pass) { item, answer, revision ->
                    write(item, answer, local, revision)
                }
            }
            cleanMappings(collection, rows)
            ciphers += rows
        }
        return Written(names, ciphers)
    }

    private fun cipherIds(items: Sequence<Id>): List<Id> =
        items.filterNot { it == ItemIds.CollectionItem }.toMutableList().apply { sort() }

    private fun writeCiphers(
        collection: Id,
        items: List<Id>,
        reader: NativeCopyReader,
        pass: NativeRebuild,
        write: (Id, ItemAnswer, Long) -> String?,
    ): Set<String> {
        val revisions = database.nativeAccountStateQueries
        val first = revisions.getByAccountId(accountId).executeAsOne().revision
        val keys = items.map { ItemKey(collection, it) }
        // Allocating a row id can depend on which preceding rows were written.
        // Only reorder when every id is already reserved by its own mapping.
        if (pass.batches.canShare(keys) && stableIds(collection, items, pass.ensureActive)) {
            val slots = arrayOfNulls<String>(items.size)
            pass.batches.forEachShared(keys) { key, history, slot ->
                val answer = reader.sharedAnswer(key.item, history)
                slots[slot] = write(key.item, answer, first + slot + 1)
            }
            return database.finishRevisions(accountId, first, slots, pass.ensureActive)
        }
        val rows = mutableSetOf<String>()
        reader.forEach(items) { item, answer ->
            write(item, answer, first + rows.size + 1)?.let(rows::add)
        }
        if (rows.isNotEmpty()) revisions.advanceRevision(rows.size.toLong(), accountId)
        return rows
    }

    private fun stableIds(
        collection: Id,
        items: List<Id>,
        ensureActive: () -> Unit,
    ): Boolean {
        val mappings = mappedOf(collection)
        return items.all { item ->
            ensureActive()
            val row = mappings[item] ?: return@all false
            row == rowIdOf(collection, item)
        }
    }

    private fun cleanMappings(
        collection: Id,
        rows: Set<String>,
    ) {
        // The way back from a row that no longer shows goes.
        val ways = mappedOf(collection)
        ways.entries
            .filter { (item, rowId) -> item != null && rowId !in rows }
            .toList()
            .forEach { (item, rowId) ->
                queries.deleteRow(accountId, rowId)
                ways -= item
                resolved -= collection to item
            }
    }

    /**
     * Writes again the row of [item] of the kept copy of [collection], where the device keeps
     * one and it has the item: its view or its folder changed.
     */
    fun writeItem(
        key: ItemKey,
        context: NativeRowContext,
    ) {
        val collection = key.collection?.takeIf { key.item != ItemIds.CollectionItem } ?: return
        copies.row(collection, key.item)?.let { answer -> writeCipher(collection, key.item, answer, context) }
    }

    private fun prefetch(
        collection: Id,
        answer: ItemAnswer,
    ) {
        val winners = answer.fields.values.mapNotNullTo(mutableSetOf()) { (it.shown as? Shown.Value)?.entry }
        for ((id, values) in store.smallKeptValues(collection, winners)) {
            keptOpened[id] = values.associateBy { it.path }
        }
    }

    private fun collectionRow(
        collection: Id,
        rowId: String,
        answer: ItemAnswer?,
        context: NativeRowContext,
    ): BitwardenCollection = fields.collection(
        collection = collection,
        rowId = rowId,
        answer = answer,
        timeOf = context.timeOf,
        readOnly = true,
    ) { keptOpened(collection, it) }

    private fun writeCollection(
        collection: Id,
        answer: ItemAnswer?,
        context: NativeRowContext,
    ): String {
        val rowId = rowIdOf(collection, item = null)
        val row = collectionRow(collection, rowId, answer, context)
        val revision = store.drawRevision()
        database.collectionQueries.insertWithRevision(
            data = row,
            revision = revision,
            accountId = accountId,
            collectionId = rowId,
        )
        written?.collections?.set(rowId, NativeWrittenRow(row, revision))
        recordRow(collection, item = null, rowId)
        return rowId
    }

    /**
     * Writes the `cipher` row of [item] of the kept copy of [collection]; null, and nothing
     * written, where it has none: its `/type` does not show.
     */
    private fun writeCipher(
        collection: Id,
        item: Id,
        answer: ItemAnswer,
        context: NativeRowContext,
        batchedRevision: Long? = null,
    ): String? {
        val rowId = rowIdOf(collection, item)
        val key = ItemKey(collection, item)
        val view = fields.recordView(key, context, rebuilding = batchedRevision != null)
        val row = fields.cipher(key, answer, view, context) { keptOpened(collection, it) } ?: return null
        val kept = keptRow(row, collection, item, rowId)
        database.writeNativeCipher(store, kept, batchedRevision, written) ?: return null
        recordRow(collection, item, rowId)
        return rowId
    }

    /** Verify a fully mapped copy without allocating any new ids or retaining opened ciphers. */
    fun prepareUpgrade(
        pass: NativeRebuild,
        reader: NativeCopyReader,
    ): NativeUpgradeRows? {
        val collection = reader.collection
        val visible = reader.prepare()
        if (visible.size > NativeUpgradeRows.itemLimit.last + 1) return null
        val items = visible.filterNot { it == ItemIds.CollectionItem }.sorted()
        if (items.size !in NativeUpgradeRows.itemLimit) return null
        val keys = items.map { ItemKey(collection, it) }
        if (!pass.batches.canShare(keys)) return null
        val mappings = mappedOf(collection)
        val nameId = mappings[null] ?: return null
        if (mappings.size != items.size + 1) return null
        val ordered = items.map { mappings[it] ?: return null }
        // Eligibility excluded live rows and private items. No view or folder can show.
        val context = NativeRowContext(emptySet(), { false }, { null }, reader::timeOf)
        val name = collectionRow(collection, nameId, reader.answer(ItemIds.CollectionItem), context)
        keptOpened.clear()
        pass.batches.forEachShared(keys) { key, history, slot ->
            val answer = reader.sharedAnswer(key.item, history)
            prefetch(collection, answer)
            val row = fields.cipher(key, answer, null, context) { keptOpened(collection, it) }
                ?: throw NeedsLockedRebuild()
            val kept = keptRow(row, collection, key.item, ordered[slot], nameId)
            checkStored(collection, key.item, kept)
            keptOpened.clear()
        }
        return NativeUpgradeRows(name, ordered)
    }

    private fun checkStored(
        collection: Id,
        item: Id,
        row: BitwardenCipher,
    ) {
        val view = ids.view(collection, item)
        val mapped = database.nativeViewQueries.hasMapping(
            accountId,
            view.toByteArray(),
            collection.toByteArray(),
            item.toByteArray(),
            null,
        ).executeAsOne()
        if (!mapped) throw NeedsLockedRebuild()
        val held = database.cipherQueries.getRebuiltCipher(
            accountId,
            row.folderId,
            row.revisionDate,
            row,
            row.cipherId,
        ).executeAsOneOrNull()
        if (held == null || held.accountId != accountId || held.data_ != null) throw NeedsLockedRebuild()
    }

    // ---------------------------------------------------------------- ids

    private fun mappedOf(collection: Id): MutableMap<Id?, String> = mapped.getOrPut(collection) {
        queries.getRowsOf(accountId, collection.toByteArray()).executeAsList()
            .associateTo(mutableMapOf()) { row -> row.item?.let(Id::of) to row.rowId }
    }

    /**
     * The id of the row of [item] of the kept copy of [collection], the `collection` row where
     * [item] is null: the one the table maps it to, where no other row holds it; else the first
     * of the ids [NativeKeptIds] works out for it that no other row holds.
     */
    private fun rowIdOf(
        collection: Id,
        item: Id?,
    ): String = resolved.getOrPut(collection to item) {
        mappedOf(collection)[item]?.takeUnless { isTaken(it, collection, item) }
            ?: generateSequence(0) { it + 1 }
                .map { attempt ->
                    if (item == null) {
                        keptIds.collection(collection, attempt)
                    } else {
                        keptIds.item(collection, item, attempt)
                    }
                }
                .first { !isTaken(it, collection, item) }
    }

    /**
     * `true` where a row other than the row of [item] of the kept copy of [collection] holds
     * [rowId]: another copy's row, of any account, as the tables that map them say; or a row of
     * its table (`collection` where [item] is null, else `cipher`) that is not this one: a row of
     * an item of this account, or any row of another account.
     */
    private fun isTaken(
        rowId: String,
        collection: Id,
        item: Id?,
    ): Boolean {
        val ways = queries.getRowsById(rowId).executeAsList()
        val isThis = { way: NativeCopyRow ->
            way.accountId == accountId &&
                way.collection.contentEquals(collection.toByteArray()) &&
                way.item.contentEqualsNullable(item?.toByteArray())
        }
        if (ways.any { !isThis(it) }) return true
        val owner = if (item == null) {
            database.collectionQueries.getByCollectionId(rowId).executeAsOneOrNull()?.accountId
        } else {
            database.cipherQueries.getOwnerByCipherId(rowId).executeAsOneOrNull()
        }
        return owner != null && (owner != accountId || ways.isEmpty())
    }

    /**
     * Keeps in the table that the row of [item] of the copy of [collection] is [rowId], and lets
     * go of the id it had.
     */
    private fun recordRow(
        collection: Id,
        item: Id?,
        rowId: String,
    ) {
        val ways = mappedOf(collection)
        if (ways[item] == rowId) return
        ways[item]?.let { before -> queries.deleteRow(accountId, before) }
        queries.insertRow(
            collection = collection.toByteArray(),
            item = item?.toByteArray(),
            accountId = accountId,
            rowId = rowId,
        )
        ways[item] = rowId
    }

    /**
     * [row], made for the item [item] of [collection], as the row of its kept copy: ids of its
     * own, its attachments' too.
     */
    private fun keptRow(
        row: BitwardenCipher,
        collection: Id,
        item: Id,
        rowId: String,
        collectionId: String = rowIdOf(collection, item = null),
    ): BitwardenCipher = row.copy(
        cipherId = rowId,
        collectionIds = setOf(collectionId),
        service = BitwardenService(
            remote = BitwardenService.Remote(
                id = rowId,
                revisionDate = row.revisionDate,
                deletedDate = row.deletedDate,
            ),
            version = BitwardenService.VERSION,
        ),
        attachments = row.attachments.map { attachment ->
            when (attachment) {
                is BitwardenCipher.Attachment.Remote ->
                    attachment.copy(id = keptIds.attachment(collection, item, attachment.id))

                else -> attachment
            }
        },
    )

    private fun keptOpened(
        collection: Id,
        entry: Id,
    ): Map<String, PayloadValue> = keptOpened.getOrPut(entry) {
        store.keptPayloadValues(entry, collection).orEmpty().associateBy { it.path }
    }
}

private fun ByteArray?.contentEqualsNullable(other: ByteArray?): Boolean = when {
    this == null -> other == null
    other == null -> false
    else -> contentEquals(other)
}
