package com.artemchep.keyguard.provider.nativeaccount.keep

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.nativeaccount.GetCopyCandidates
import com.artemchep.keyguard.data.nativeaccount.GetEntries
import com.artemchep.keyguard.data.nativeaccount.NativeCopy
import com.artemchep.keyguard.data.nativeaccount.NativeEntry
import com.artemchep.keyguard.feature.nativeaccount.keep.CollectionParts
import com.artemchep.keyguard.feature.nativeaccount.keep.CopyRules
import com.artemchep.keyguard.feature.nativeaccount.keep.ErasedBytes
import com.artemchep.keyguard.feature.nativeaccount.keep.KeptCopy
import com.artemchep.keyguard.feature.nativeaccount.keep.Loss
import com.artemchep.keyguard.feature.nativeaccount.keep.erasedBytes
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.ItemAnswer
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeCleanupKind
import com.artemchep.keyguard.provider.nativeaccount.store.NativePayloadState
import com.artemchep.keyguard.provider.nativeaccount.store.toFlag
import kotlin.time.Instant

/**
 * The kept copies of one native account, in the table `nativeCopy` and those beside it, inside
 * the caller's transaction, under the vault's lock. [CopyRules] supplies placement and retention
 * for each statement snapshot. Pages keep full change histories out of memory while freezing
 * copies and discarding them.
 *
 * A copy is stored by ids: the statements the device held at its loss, once for every copy of
 * that loss, with their bytes, since a statement the device holds now may be dropped later; the
 * headers, whose rows of `nativeEntry` stay while a copy holds them, each with its signature as
 * checked then; which of their payloads it holds, whose bytes then stay in `nativePayload`; and
 * the blobs it holds, which stay until it is discarded.
 */
// One class for the copies of one account: fixing, reading, erasing and discarding them.
@Suppress("TooManyFunctions")
class NativeKeptCopies(
    private val database: Database,
    private val store: NativeAccountStore,
) {
    private val accountId = store.accountId
    private val queries = database.nativeCopyQueries

    /** The statements of each loss, held and kept beside a header, as read once. */
    private val sets = mutableMapOf<Id, Pair<Map<Id, Statement>, Map<Id, Statement>>>()

    /**
     * Fixes a copy of each collection of each of [losses], in their order, each with every copy
     * the device fixed of the collection before, one fixed earlier in the same call included
     * (`keep.fixCopies`: the copies of one loss at once). The caller runs this in the transaction
     * that took the statements and before anything else is taken, so the headers and payloads the
     * device holds now are those it held at each loss.
     *
     * The payloads that are erased for a copy (see `keep.fixCopies`) lose their bytes where the
     * module says they may go ([ErasedBytes.bytesGone]). Those whose bytes stay for an earlier
     * copy are erased for the collection as the device reads it where it does not read it at the
     * end of the batch: not shown, not handed on, marked with the time, as the pass by the clock
     * erases a payload a copy holds. Where it reads the collection again by then, the module's
     * answer stands: they stay held for that reading, and its rules erase them.
     */
    fun fix(
        losses: List<Loss>,
        now: Instant,
    ) {
        if (losses.isEmpty()) return
        current = null
        val end = CopyRules(store.statements())
        val withBlobs = queries.hasHeldBlobs(accountId).executeAsOne()
        val plans = losses.map { loss ->
            insertStatements(loss)
            loss.collections.sorted().forEach { collection ->
                queries.insertCopy(
                    accountId,
                    collection.toByteArray(),
                    loss.statement.toByteArray(),
                    loss.statements.device?.toByteArray(),
                )
            }
            CopyPlan(loss, CopyRules(loss.statements))
        }
        val single = plans.singleOrNull()
        if (!withBlobs && single != null && freezeSingle(single)) return

        val checkBlobs: (Id) -> Boolean = if (withBlobs) heldBlobCandidates() else { _ -> false }
        // Read the original held bit once across all losses, even when fixing an
        // earlier copy erases a purged payload. Later copies see earlier references.
        pages { page ->
            store.checkActive()
            for (plan in plans) freezePage(plan, page, end, now, checkBlobs)
        }
    }

    /**
     * Both local saves and received payloads index the items that list each file.
     * Ignore placement here. The frozen authority and the actual payload decide
     * membership. A missing or oversized listing calls for checking every payload.
     */
    private fun heldBlobCandidates(): (Id) -> Boolean {
        val rows = queries.getHeldBlobItems(accountId, COPY_PAGE + 1).executeAsList()
        if (rows.size > COPY_PAGE || rows.any { it.item == null }) return { true }
        val items = rows.mapTo(mutableSetOf()) { Id.of(checkNotNull(it.item)) }
        return items::contains
    }

    private class CopyPlan(
        val loss: Loss,
        val rules: CopyRules,
    ) {
        val blobs = mutableMapOf<Id, MutableSet<Id>>()
    }

    /**
     * A single collection without purge or blob work can be frozen directly from
     * decoded headers and held payloads. Use the loss's authorities, never the
     * current placement cache. Decline before inserting the first membership.
     */
    private fun freezeSingle(plan: CopyPlan): Boolean {
        val collection = plan.loss.collections.singleOrNull() ?: return false
        val held = plan.loss.statements
        val purges = held.statements.values.any { it is Purge && it.collection == collection }
        val authorities = (held.statements.keys + held.keptBeside.keys)
            .filter { plan.rules.collection(it) == collection }
            .map { it.toByteArray() }
        val eligible = !purges && authorities.size in 1..COPY_BIND_GROUP
        if (eligible) {
            insertRanges(collection.toByteArray(), plan.loss.statement.toByteArray(), authorities)
            for (named in plan.rules.named.chunked(COPY_BIND_GROUP)) {
                queries.insertCopyWitnesses(
                    collection = collection.toByteArray(),
                    loss = plan.loss.statement.toByteArray(),
                    accountId = accountId,
                    named = named.map { it.toByteArray() },
                    authorities = authorities,
                )
            }
        }
        return eligible
    }

    private fun insertRanges(
        collection: ByteArray,
        loss: ByteArray,
        authorities: List<ByteArray>,
    ) {
        var first = byteArrayOf()
        while (true) {
            store.checkActive()
            queries.insertCopyRange(accountId, collection, loss, first, COPY_RANGE_SIZE, authorities)
            store.checkActive()
            first = queries.getNextCopyRange(accountId, first, COPY_RANGE_SIZE).executeAsOneOrNull() ?: break
        }
    }

    private fun freezePage(
        plan: CopyPlan,
        page: List<GetCopyCandidates>,
        end: CopyRules,
        now: Instant,
        checkBlobs: (Id) -> Boolean,
    ) {
        val groups = mutableMapOf<Pair<Id, Boolean>, MutableList<Long>>()
        for (row in page) {
            val entry = Id.of(row.entryId)
            val own = plan.rules.collection(Id.of(row.auth))?.takeIf { it in plan.loss.collections }
            if (entry in plan.rules.named) {
                for (other in plan.loss.collections) {
                    if (other != own) groups.getOrPut(other to false) { mutableListOf() } += row.position
                }
            }
            if (own == null) continue
            val held = row.state == NativePayloadState.HELD
            val item = Id.of(row.item)
            val purged = held && plan.rules.purged(own, item)
            val payload = held && !purged
            groups.getOrPut(own to payload) { mutableListOf() } += row.position
            if (purged && !end.reads(own)) store.erasePayload(entry, now, keepBytes = holdsPayload(entry))
            if (payload && checkBlobs(item)) recordBlobs(plan, own, entry)
        }
        for ((key, entries) in groups) {
            queries.insertCopyPage(
                accountId = accountId,
                collection = key.first.toByteArray(),
                loss = plan.loss.statement.toByteArray(),
                payload = key.second.toFlag(),
                positions = entries,
            )
        }
    }

    private fun recordBlobs(
        plan: CopyPlan,
        own: Id,
        entry: Id,
    ) {
        val seen = plan.blobs.getOrPut(own) { mutableSetOf() }
        for (blob in store.heldBlobsOf(entry)) {
            if (seen.add(blob)) {
                queries.insertBlob(accountId, own.toByteArray(), plan.loss.statement.toByteArray(), blob.toByteArray())
            }
        }
    }

    private inline fun pages(visit: (List<GetCopyCandidates>) -> Unit) {
        var first = Long.MIN_VALUE
        do {
            val page = queries.getCopyCandidates(accountId, first, COPY_PAGE).executeAsList()
            if (page.isEmpty()) break
            visit(page)
            val last = page.last().position
            if (last != Long.MAX_VALUE) first = last + 1
        } while (page.size.toLong() == COPY_PAGE && last != Long.MAX_VALUE)
    }

    /**
     * The statements [loss] holds, each with its bytes: read and inserted a group at a time
     * ([NativeAccountStore.readStatementBytes]), each group's bytes let go once it is inserted, so
     * that a loss of a large account holds one group of copies at once, not every statement's.
     */
    private fun insertStatements(loss: Loss) {
        val lossId = loss.statement.toByteArray()
        val held = loss.statements.statements.values.map { it to false } +
            loss.statements.keptBeside.values.map { it to true }
        var at = 0
        store.readStatementBytes(held.map { it.first.id }) { group ->
            group.forEach { (id, bytes) ->
                val (statement, beside) = held[at++]
                check(statement.id == id)
                insertStatement(lossId, statement, beside, bytes)
            }
        }
    }

    private fun insertStatement(
        lossId: ByteArray,
        statement: Statement,
        beside: Boolean,
        bytes: ByteArray?,
    ) {
        val id = statement.id.toByteArray()
        checkNotNull(bytes) { "A statement the device holds has no bytes." }
        queries.insertBytes(accountId = accountId, statementId = id, bytes = bytes)
        queries.insertStatement(
            accountId = accountId,
            loss = lossId,
            statementId = id,
            beside = if (beside) 1L else 0L,
            personSigned = if (statement.personSigned) 1L else 0L,
            deviceSigned = if (statement is DeviceAdd && statement.deviceSigned) 1L else 0L,
        )
    }

    // ---------------------------------------------------------------- reading

    /** The collections the device keeps a copy of. */
    fun collections(): Set<Id> = queries.getCollections(accountId).executeAsList()
        .mapTo(linkedSetOf(), Id::of)

    /** `true` where the device keeps any copy. */
    fun any(): Boolean = queries.hasCopies(accountId).executeAsOne()

    /** One projection per collection at a time for a save or a private-view update. */
    private var current: Pair<Id, NativeCopyReader?>? = null

    internal fun row(
        collection: Id,
        item: Id,
    ): ItemAnswer? {
        if (current?.first != collection) {
            current = null
            val reader = if (collection in collections()) {
                NativeCopyReader(database, store, this, collection) {}.also { it.prepare() }
            } else {
                null
            }
            current = collection to reader
        }
        return current?.second?.answer(item)
    }

    /** Every copy the device fixed of [collection], as it was fixed. */
    fun copiesOf(collection: Id): List<KeptCopy> = queries
        .getCopiesOf(accountId, collection.toByteArray())
        .executeAsList()
        .map(::load)

    /** Every copy the device keeps, by collection. */
    fun all(): Map<Id, List<KeptCopy>> = queries
        .getCopies(accountId)
        .executeAsList()
        .groupBy({ Id.of(it.collection) }, ::load)

    internal fun snapshots(collection: Id): Map<Id, StatementsHeld> =
        queries.getCopiesOf(accountId, collection.toByteArray()).executeAsList().associate { row ->
            val loss = Id.of(row.loss)
            val (held, beside) = statementsOf(loss)
            loss to StatementsHeld(store.account, store.person, row.device?.let(Id::of), held, beside, emptySet())
        }

    private fun load(row: NativeCopy): KeptCopy {
        val loss = Id.of(row.loss)
        val (statements, beside) = statementsOf(loss)
        val entries = queries.getEntries(accountId, row.collection, row.loss).executeAsList()
        val count = queries.countEntriesOf(accountId, row.collection, row.loss).executeAsOne()
        check(entries.size.toLong() == count) { "A header a kept copy holds is not stored." }
        val headers = entries.associate { entry ->
            val header = checkNotNull(store.keptHeader(entry.toEntry(), signed = entry.copySigned == 1L)) {
                "A header a kept copy holds does not read."
            }
            header.id to header
        }
        return KeptCopy(
            account = store.account,
            person = store.person,
            device = row.device?.let(Id::of),
            collection = Id.of(row.collection),
            statements = statements,
            keptBeside = beside,
            headers = headers,
            payloads = entries.filter { it.copyPayload == 1L }.mapTo(mutableSetOf()) { Id.of(it.entryId) },
            blobs = queries.getBlobs(accountId, row.collection, row.loss).executeAsList().mapTo(mutableSetOf(), Id::of),
        )
    }

    private fun statementsOf(loss: Id): Pair<Map<Id, Statement>, Map<Id, Statement>> = sets.getOrPut(loss) {
        val held = mutableMapOf<Id, Statement>()
        val beside = mutableMapOf<Id, Statement>()
        queries.getStatements(accountId, loss.toByteArray()).executeAsList().forEach { row ->
            val statement = checkNotNull(
                store.keptStatement(
                    bytes = row.bytes,
                    personSigned = row.personSigned == 1L,
                    deviceSigned = row.deviceSigned == 1L,
                ),
            ) { "A statement a kept copy holds does not read." }
            if (row.beside == 1L) beside[statement.id] = statement else held[statement.id] = statement
        }
        held to beside
    }

    // ---------------------------------------------------------------- erasing

    private fun holdsPayload(entry: Id): Boolean =
        queries.holdsPayload(accountId, entry.toByteArray()).executeAsOne() > 0L

    fun erasedBytes(erased: Set<Id>): ErasedBytes {
        // With no kept copies, one check covers the entire batch.
        if (erased.size > 1 && !any()) return ErasedBytes(erased, emptySet())
        return erasedBytes(erased, ::holdsPayload)
    }

    fun holdsBlob(blob: Id): Boolean = queries.holdsBlob(accountId, blob.toByteArray()).executeAsOne() > 0L

    /** All blobs the sweep must keep, once each even where several copies hold them. */
    fun blobsKept(): Set<Id> = queries.getKeptBlobs(accountId).executeAsList().mapTo(mutableSetOf(), Id::of)

    // ---------------------------------------------------------------- discarding

    /**
     * Discards every copy the device fixed of [collection]: their rows of `nativeCopy` and those
     * beside it, the rows the app reads that they have, and what only they held, as
     * `keep.discard` answers: headers, payloads and the rows of blobs. The file of each blob that
     * went is written into `nativeCleanup`, as the app keeps what it must still delete outside
     * the database: the caller has the blob store delete them by name after the transaction
     * (`NativeBlobStore.deleteFreed`), and one that is open then stays on the list for later.
     * What the device holds of the collection as it reads it again stays. It signs nothing, and
     * is not handed to any device. The caller rebuilds the rows after it.
     *
     * @return what it freed; null where the device keeps no copy of [collection].
     */
    fun discard(
        collection: Id,
        now: Instant,
    ): CollectionParts? {
        if (collection !in collections()) return null
        current = null
        val freed = freedByDiscard(collection)
        val id = collection.toByteArray()
        queries.getRowsOf(accountId, id).executeAsList().forEach { row ->
            if (row.item == null) {
                database.collectionQueries.getByCollectionId(row.rowId).executeAsOneOrNull()
                    ?.takeIf { it.accountId == accountId }
                    ?.let { database.collectionQueries.deleteByCollectionId(row.rowId) }
            } else {
                database.cipherQueries.getByCipherId(row.rowId).executeAsOneOrNull()
                    ?.takeIf { it.accountId == accountId }
                    ?.let { database.cipherQueries.deleteByCipherId(row.rowId) }
            }
        }
        queries.deleteRowsOf(accountId, id)
        queries.deleteEntriesOf(accountId, id)
        queries.deleteBlobsOf(accountId, id)
        queries.deleteCopiesOf(accountId, id)
        queries.deleteUnusedStatements(accountId)
        store.forget(freed, now)
        freed.blobs.forEach { blob ->
            database.nativeCleanupQueries.insert(
                accountId = accountId,
                account = store.account.host.toString(),
                kind = NativeCleanupKind.BLOB,
                target = blob.toString(),
            )
        }
        return freed
    }

    private fun discardableBlobs(
        collection: Id,
        copies: List<NativeCopy>,
    ): MutableSet<Id> {
        val blobs = mutableSetOf<Id>()
        val others = mutableSetOf<Id>()
        for (copy in copies) {
            val target = if (Id.of(copy.collection) == collection) blobs else others
            queries.getBlobs(accountId, copy.collection, copy.loss).executeAsList().mapTo(target, Id::of)
        }
        blobs.removeAll(others)
        return blobs
    }

    /** Apply keep.discard by id. Only the result sets have to outlive a page. */
    private fun freedByDiscard(collection: Id): CollectionParts {
        val end = CopyRules(store.statements())
        val headers = mutableSetOf<Id>()
        val payloads = mutableSetOf<Id>()
        val copies = queries.getCopies(accountId).executeAsList()
        val blobs = discardableBlobs(collection, copies)
        val expected = copies.sumOf { queries.countEntriesOf(accountId, it.collection, it.loss).executeAsOne() }
        var visited = 0L
        pages { page ->
            val refs = queries.getCopyReferences(accountId, page.map { it.entryId })
                .executeAsList().groupBy { Id.of(it.entryId) }
            for (row in page) {
                val entry = Id.of(row.entryId)
                val read = end.inUse(Id.of(row.auth))
                val held = read && row.state == NativePayloadState.HELD
                if (held && blobs.isNotEmpty()) blobs.removeAll(store.heldBlobsOf(entry))
                val references = refs[entry].orEmpty()
                visited += references.size
                val (own, kept) = references.partition { Id.of(it.collection) == collection }
                if (own.isEmpty()) continue
                if (!read && entry !in end.named && kept.isEmpty()) headers += entry
                if (!held && own.any { it.payload == 1L } && kept.none { it.payload == 1L }) payloads += entry
            }
        }
        check(visited == expected) { "A header a kept copy holds is missing or unreadable." }
        return CollectionParts(headers, payloads, blobs)
    }

    private fun GetEntries.toEntry() = NativeEntry(
        accountId = accountId,
        entryId = entryId,
        bytes = bytes,
        dev = dev,
        auth = auth,
        prev = prev,
        gen = gen,
        what = what,
        item = item,
        time = time,
        collection = collection,
        signed = signed,
        readable = readable,
        whole = whole,
        verdict = verdict,
        receivedAt = receivedAt,
        payloadHash = payloadHash,
    )
}

private const val COPY_PAGE = 512L
private const val COPY_BIND_GROUP = 256
private const val COPY_RANGE_SIZE = 65_536L
