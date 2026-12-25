package com.artemchep.keyguard.provider.nativeaccount.store

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.nativeaccount.GetRebuildChainPage
import com.artemchep.keyguard.data.nativeaccount.GetRebuildItem
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.ChainAuthority
import com.artemchep.keyguard.feature.nativeaccount.pass.HeaderFacts
import com.artemchep.keyguard.feature.nativeaccount.pass.HeldHeader
import com.artemchep.keyguard.feature.nativeaccount.pass.ItemAnswer
import com.artemchep.keyguard.feature.nativeaccount.pass.RebuildChain
import com.artemchep.keyguard.feature.nativeaccount.pass.RebuildRules
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeCopyReader
import kotlin.time.Instant

/** The guarded read cannot use a changed fact until it has actually been written. */
internal class NeedsLockedRebuild : Exception()

/** Finish placement before scanning the item index. In a guarded read, never write anything. */
internal class NativeRebuild(
    private val database: Database,
    private val store: NativeAccountStore,
    private val now: Instant,
    val ensureActive: () -> Unit,
    private val budget: NativeRebuildBudget,
    private var copy: NativeCopyReader? = null,
    private val checkingOnly: Boolean = false,
) {
    val rules = RebuildRules(store.statements())
    private val entries = database.nativeEntryQueries
    private val accountId = store.accountId
    private val histories = mutableMapOf<ItemKey, RebuildHistory>()
    private val pages = NativeRebuildPages(database, store, rules, ensureActive)
    private var complete = false
    val batches = ItemBatches()
    private val times = mutableMapOf<Id, ULong>()
    private val resets = RebuildTimerResets(database, accountId, ensureActive)

    /** Only the current item can serve a payload during row projection. */
    var currentPayloads: Map<Id, GetRebuildItem> = emptyMap()
        private set

    /**
     * A fresh placement for every chain in a full rebuild, in reference revision order.
     * An isolated revoke covers only chains under its grant. Their partial histories
     * suffice for finding affected items, but never for sizing multi-writer batches.
     */
    fun prepare(revokedGrant: Id? = null): Set<ItemKey> {
        for (chain in store.chains()) {
            if (revokedGrant == null || chain.auth == revokedGrant) writeChain(chain)
        }
        ensureActive()
        if (revokedGrant != null) return histories.keys
        complete = true
        if (!checkingOnly) database.nativeAskQueries.deleteByAccountId(accountId)
        return histories.orderedItems()
    }

    /**
     * A stopped device has no live collections. Unchanged items keep their asks,
     * and the copy reader judges its own frozen history. Revisit the private part
     * because items formerly identified as views are now also folder candidates.
     */
    fun prepareStopped(
        cut: Id?,
        reader: NativeCopyReader?,
        refresh: (ItemKey) -> Unit,
    ): Set<ItemKey> {
        copy = reader
        val changed = mutableSetOf<ItemKey>()
        for (chain in store.chains()) {
            when {
                chain.auth == store.person -> writeChain(chain)

                chain.device == cut -> writeChain(chain, changed)

                // The copy can share the cut writer's pages. Supply the rest of its
                // chains too, without rebuilding their live verdicts or items.
                else -> reader?.sharedChain(chain)?.read()
            }
        }
        changed.forEach(refresh)
        ensureActive()
        database.nativeAskQueries.deleteByCollection(accountId, store.person.toByteArray())
        database.nativePayloadQueries.clearStoppedTimers(accountId)
        return histories.orderedItems()
    }

    /** Release the copy's maps before projecting the live ciphers. */
    fun takeCopy(): NativeCopyReader? = copy.also { copy = null }

    /** A device cut can change verdicts but never placement or readability.
     * Finish every affected chain before resolving items across their writers. */
    fun prepareDeviceCut(device: Id): Set<ItemKey> {
        val changed = mutableSetOf<ItemKey>()
        val authorities = entries.getCutAuthorities(accountId, device.toByteArray(), store.person.toByteArray())
        for (auth in authorities.executeAsList()) {
            writeChain(ChainId(device, Id.of(auth)), changed)
        }
        return changed
    }

    private fun writeChain(
        chain: ChainId,
        changed: MutableSet<ItemKey>? = null,
    ) {
        val walk = rules.chain(chain)
        val frozen = copy?.sharedChain(chain)
        val collection = walk.collection?.toByteArray()
        var placementCurrent = true
        var first = Long.MIN_VALUE
        do {
            ensureActive()
            val page = entries.getRebuildChainPage(
                accountId,
                chain.device.toByteArray(),
                chain.auth.toByteArray(),
                first,
                PAGE_SIZE,
            ).executeAsList()
            for (row in page) {
                if (!row.collection.contentEquals(collection)) placementCurrent = false
                val key = store.entryKey(chain.auth, row.gen)
                val id = Id.of(row.entryId)
                val prev = row.prev?.let(Id::of)
                walk.add(id, prev, key, row.signed == 1L, row.cached(collection))
                if (changed != null) {
                    frozen?.add(row, id, prev, key, Id.of(row.item))
                    continue
                }
                val item = ItemKey(walk.collection, Id.of(row.item))
                frozen?.add(row, id, prev, key, item.item)
                histories.getOrPut(item) { RebuildHistory(id, row.position) }.include(id, row)
            }
            if (page.size < PAGE_SIZE || page.last().position == Long.MAX_VALUE) break
            first = page.last().position + 1
        } while (true)
        frozen?.finish()
        if (checkingOnly) {
            if (!placementCurrent) throw NeedsLockedRebuild()
            walk.finish(::readableStart) { _, _ -> throw NeedsLockedRebuild() }
            ensureActive()
            return
        }
        FactWriter(chain, collection, changed).write(walk, placementCurrent)
    }

    /** A cut needs the ids of each changed batch, even when the whole chain changed alike. */
    private inner class FactWriter(
        private val chain: ChainId,
        private val collection: ByteArray?,
        private val changed: MutableSet<ItemKey>?,
    ) {
        fun write(
            walk: RebuildChain,
            placementCurrent: Boolean,
        ) {
            val pending = mutableMapOf<HeaderFacts, MutableList<ByteArray>>()
            val writeAll = if (placementCurrent && changed == null) ::writeChainFacts else null
            walk.finish(::readableStart, writeAll) { id, fact ->
                val ids = pending.getOrPut(fact) { mutableListOf() }
                ids += id.toByteArray()
                if (ids.size == FACT_BATCH_LIMIT) {
                    writeFacts(fact, ids)
                    ids.clear()
                }
            }
            pending.forEach { (fact, ids) -> if (ids.isNotEmpty()) writeFacts(fact, ids) }
            ensureActive()
        }

        private fun writeChainFacts(fact: HeaderFacts) {
            ensureActive()
            entries.updateChainFacts(
                readable = fact.readable.toFlag(),
                whole = fact.whole.toFlag(),
                verdict = fact.verdict?.name,
                accountId = accountId,
                dev = chain.device.toByteArray(),
                auth = chain.auth.toByteArray(),
            )
        }

        private fun writeFacts(
            fact: HeaderFacts,
            ids: List<ByteArray>,
        ) {
            ensureActive()
            if (changed != null) {
                val placed = collection?.let(Id::of)
                entries.getCutItems(accountId, ids).executeAsList().mapTo(changed) { ItemKey(placed, Id.of(it)) }
            }
            entries.updateChangedFacts(
                readable = fact.readable.toFlag(),
                whole = fact.whole.toFlag(),
                verdict = fact.verdict?.name,
                collection = collection,
                accountId = accountId,
                entryIds = ids,
            )
        }
    }

    private fun readableStart(id: Id): Boolean {
        val row = entries.getRebuildAuthority(accountId, id.toByteArray()).executeAsOneOrNull() ?: return false
        val chain = ChainId(Id.of(row.dev), Id.of(row.auth))
        return rules.readable(ChainAuthority(chain, store.entryKey(chain.auth, row.gen), row.signed == 1L))
    }

    /**
     * Schedule the live histories once. Only full rebuilds queue work for the
     * copy writer. The partial statement pass uses individual reads instead.
     */
    inner class ItemBatches {
        private val deferred = mutableSetOf<ItemKey>()

        /** Only defer items that would otherwise have no row consumer. */
        fun unshown(
            items: List<ItemKey>,
            defer: (ItemKey) -> Boolean,
        ) {
            val (later, immediate) = items.partition(defer)
            deferred.addAll(later)
            forEach(immediate, byPosition = true, consume = null)
        }

        /** A copy can omit live items, or place a header in a different collection. */
        fun finishUnshown() {
            forEach(deferred.toList(), byPosition = true, consume = null)
            deferred.clear()
        }

        fun canShare(items: List<ItemKey>): Boolean =
            items.all { it in deferred && histories.getValue(it).bytes <= budget.batchBytes }

        /** Share immutable headers only. The copy supplies its own signature and payload flags. */
        fun forEachShared(
            items: List<ItemKey>,
            consume: (ItemKey, Map<Long, EntryHeader>, Int) -> Unit,
        ) {
            readBatches(items, byPosition = true, prefetch = false) { item, rows, slot ->
                check(deferred.remove(item))
                val history = mutableMapOf<Long, EntryHeader>()
                resolve(item, checkNotNull(rows), persist = true, history = history)
                consume(item, history, slot)
            }
        }

        /** Preserve the original slots for revision assignment when reading in storage order. */
        fun forEach(
            items: List<ItemKey>,
            byPosition: Boolean = false,
            consume: ((ItemKey, ItemAnswer, Int) -> Unit)?,
        ) {
            readBatches(items, byPosition, prefetch = consume != null) { item, rows, slot ->
                val payloads = mutableMapOf<Id, GetRebuildItem>()
                val answer = resolve(item, rows, persist = true, payloads = payloads)
                if (consume != null) {
                    // A nested view read must leave this cipher's payloads available.
                    currentPayloads = payloads
                    try {
                        consume(item, answer, slot)
                    } finally {
                        currentPayloads = emptyMap()
                    }
                }
            }
        }

        private fun readBatches(
            items: List<ItemKey>,
            byPosition: Boolean,
            prefetch: Boolean,
            consume: (ItemKey, List<GetRebuildItem>?, Int) -> Unit,
        ) {
            val reads = items.mapIndexed { index, item -> RebuildRead(item, index, histories.getValue(item)) }
            val order = if (byPosition) {
                reads.sortedWith(compareBy({ it.key.collection }, { it.history.firstRow }))
            } else {
                reads
            }
            var offset: Long? = null
            var from = 0
            while (from < order.size) {
                ensureActive()
                val end = budget.endOfBatch(order, from)
                val batch = order.subList(from, end)
                // An oversized history takes one slot. A null list selects the paged reader.
                val loaded = if (batch.first().history.bytes > budget.batchBytes) {
                    null
                } else {
                    load(batch.map { it.key }, prefetch, offset)
                }
                val continues = end < order.size && order[end].key.collection == batch.first().key.collection
                offset = if (byPosition && continues) loaded?.payloadOffset() else null
                val rows = loaded?.groupBy { Id.of(checkNotNull(it.item)) }
                for ((item, slot) in batch) {
                    ensureActive()
                    times.clear()
                    consume(item, rows?.getValue(item.item), slot)
                }
                resets.flush()
                from = end
            }
        }
    }

    private fun load(
        items: List<ItemKey>,
        inline: Boolean = false,
        offset: Long? = null,
    ): List<GetRebuildItem> = entries.getRebuildItem(
        inlineLimit = if (inline) NativeRebuildBudget.INLINE_BYTES else 0L,
        tryPosition = (offset != null).toFlag(),
        payloadOffset = offset ?: 0L,
        accountId = accountId,
        collection = items.first().collection?.toByteArray(),
        items = items.map { it.item.toByteArray() },
    ).executeAsList()

    /**
     * A purge can arrive before the first header. Such an item has no row or view.
     * An additional view read shares its cipher's timestamps and has already been judged.
     */
    fun answer(
        item: ItemKey,
        persist: Boolean = true,
    ): ItemAnswer? {
        ensureActive()
        if (persist) times.clear()
        val oversized = if (complete) {
            (histories[item]?.bytes ?: 0L) > budget.batchBytes
        } else {
            budget.oversized(database, accountId, item)
        }
        val rows = if (oversized) null else load(listOf(item))
        if (rows != null && rows.isEmpty()) return null
        val answer = resolve(item, rows, persist)
        if (persist) resets.flush()
        return answer
    }

    private fun resolve(
        item: ItemKey,
        rows: List<GetRebuildItem>?,
        persist: Boolean,
        payloads: MutableMap<Id, GetRebuildItem> = mutableMapOf(),
        history: MutableMap<Long, EntryHeader>? = null,
    ): ItemAnswer {
        if (rows == null) {
            val answer = pages.read(item, times)
            if (persist) {
                pages.timers(answer, now, resets, checkingOnly)
                if (!checkingOnly) store.appendAsks(item, answer)
            }
            return answer
        }
        val headers = rows.map { row ->
            val held = store.decode(item, row)
            history?.put(row.position, held.header)
            times[held.header.id] = held.header.change.time
            if (row.state == NativePayloadState.HELD) payloads[held.header.id] = row
            held
        }
        val answer = rules.answer(item, headers, payloads.keys) { id ->
            entries.getRebuildReadable(accountId, id.toByteArray()).executeAsOneOrNull()?.readable == 1L
        }
        if (persist && checkingOnly) {
            answer.checkUnchanged(payloads)
        } else if (persist) {
            store.writeRebuiltErasing(answer, payloads, now, resets)
            store.appendAsks(item, answer)
        }
        return answer
    }

    /** A kept row can load a live view without a live cipher to start the next item. */
    fun clearTimes() = times.clear()

    fun timeOf(id: Id): ULong? = times[id]

    private companion object {
        const val PAGE_SIZE = 512L
        const val FACT_BATCH_LIMIT = 256
    }
}

/**
 * A payload belongs to one item. A rebuild judges it once and the clock runs
 * after the rebuild. Only resets can be grouped, as continuing reasons keep
 * their individual onsets. Flush before the next item batch or single read.
 */
internal class RebuildTimerResets(
    private val database: Database,
    private val accountId: String,
    private val ensureActive: () -> Unit,
) {
    private val positions = mutableListOf<Long>()

    fun add(position: Long) {
        positions += position
        if (positions.size == PAGE_SIZE) flush()
    }

    fun flush() {
        if (positions.isEmpty()) return
        ensureActive()
        database.nativePayloadQueries.clearRebuiltTimers(accountId, positions)
        positions.clear()
    }

    private companion object {
        const val PAGE_SIZE = 512
    }
}

private fun Map<ItemKey, RebuildHistory>.orderedItems(): Set<ItemKey> =
    entries.sortedBy { it.value.firstEntry }.mapTo(linkedSetOf()) { it.key }

// Publication clears the old asks. No new ask or timer write may be required.
private fun ItemAnswer.checkUnchanged(rows: Map<Id, GetRebuildItem>) {
    if (lacking.isNotEmpty() || fields.values.any { it.shown is Shown.NotReceived }) {
        throw NeedsLockedRebuild()
    }
    for ((id, reasons) in payloads) {
        val row = rows.getValue(id)
        if (reasons.isNotEmpty() || row.hasRebuildTimer()) {
            throw NeedsLockedRebuild()
        }
    }
}

internal fun GetRebuildItem.hasRebuildTimer(): Boolean = dueSince != null || dueRows != null || lastFoundDue != null

internal fun NativeAccountStore.decode(
    item: ItemKey,
    row: GetRebuildItem,
): HeldHeader {
    val auth = Id.of(row.auth)
    val header = EntryHeader(
        id = Id.of(row.entryId),
        device = Id.of(row.dev),
        auth = auth,
        prev = row.prev?.let(Id::of),
        key = entryKey(auth, row.gen),
        signed = row.signed == 1L,
        change = decodedChange(item.item, row.time, row.what),
    )
    return HeldHeader(header, storedFacts(row.readable, row.whole, row.verdict))
}

/**
 * A run of paired inserts can continue into the next batch. Late or missing
 * payloads break the run. SQL checks every prediction, including after a gap.
 */
private fun List<GetRebuildItem>.payloadOffset(): Long? {
    if (size < OFFSET_SAMPLE) return null
    val last = last()
    val offset = last.payloadPosition?.minus(last.position)
    return offset?.takeIf { delta ->
        (size - OFFSET_SAMPLE until lastIndex).all { index ->
            val row = this[index]
            row.payloadPosition == row.position + delta
        }
    }
}

private const val OFFSET_SAMPLE = 8

/** One summary per item across all its writers. Local row numbers are only a read hint. */
internal class RebuildHistory(
    entry: Id,
    position: Long,
) {
    var firstEntry = entry
        private set
    var firstRow = position
        private set
    var bytes = 0L
        private set

    fun include(
        id: Id,
        row: GetRebuildChainPage,
    ) {
        firstEntry = minOf(firstEntry, id)
        firstRow = minOf(firstRow, row.position)
        bytes += NativeRebuildBudget.estimate(1, checkNotNull(row.changeBytes).toDouble()) +
            NativeRebuildBudget.INLINE_BYTES
    }
}

internal data class RebuildRead(
    val key: ItemKey,
    val slot: Int,
    val history: RebuildHistory,
)

// Share these across the whole chain. A malformed cache entry always needs a write.
private val STORED_FACTS = listOf(HeaderFacts.Unread) + EntryVerdict.entries.flatMap {
    listOf(HeaderFacts(true, true, it), HeaderFacts(true, false, it))
}

private fun GetRebuildChainPage.cached(expected: ByteArray?): HeaderFacts? {
    if (!collection.contentEquals(expected)) return null
    return STORED_FACTS.firstOrNull {
        it.readable.toFlag() == readable && it.whole.toFlag() == whole && it.verdict?.name == verdict
    }
}
