package com.artemchep.keyguard.provider.nativeaccount.keep

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.nativeaccount.GetCopyChanges
import com.artemchep.keyguard.data.nativeaccount.GetCopyFlagPage
import com.artemchep.keyguard.data.nativeaccount.GetRebuildChainPage
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.keep.CopyRules
import com.artemchep.keyguard.feature.nativeaccount.keep.mergedStatements
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.pass.ChainAuthority
import com.artemchep.keyguard.feature.nativeaccount.pass.ItemAnswer
import com.artemchep.keyguard.feature.nativeaccount.pass.RebuildRules
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import kotlin.time.Instant

private const val PAGE_SIZE = 512L

/** No plaintext is loaded while listing an entire kept collection. */
internal data class NativeExcluded(
    val item: Id,
    val entry: Id,
    val device: Id,
    val time: Instant,
    val paths: List<FieldPath>,
    val deleted: Set<FieldPath>,
)

/**
 * The row projection of one merged kept collection, inside a single transaction.
 * Eligibility comes from each loss separately. Winners come from the union of
 * frozen headers under the merged statements. Live facts never enter that judgment.
 * Keep the merged signature and payload bits alongside the row numbers so projecting
 * an item needs no second pass through copy membership.
 */
internal class NativeCopyReader(
    database: Database,
    private val store: NativeAccountStore,
    copies: NativeKeptCopies,
    val collection: Id,
    withLiveScan: Boolean = false,
    private val ensureActive: () -> Unit,
) {
    private val entries = database.nativeEntryQueries
    private val queries = database.nativeCopyQueries
    private val accountId = store.accountId
    private val key = collection.toByteArray()
    private val snapshots = copies.snapshots(collection)
    private val losses = snapshots.mapValues { CopyRules(it.value) }
    private val expected = losses.keys.sumOf { queries.countEntriesOf(accountId, key, it.toByteArray()).executeAsOne() }
    private var flags = losses.keys.singleOrNull()
        ?.takeIf { expected > PAGE_SIZE && expected <= CopyFlags.CAPACITY }
        ?.let { id ->
            val loss = id.toByteArray()
            CopyFlags.load { after ->
                ensureActive()
                queries.getCopyFlagPage(accountId, key, loss, after, PAGE_SIZE).executeAsList()
            }
        }

    // Only a person removal can move a writer's deviceAdd beside the merged
    // statements. In that case the exact frozen writer set is needed up front.
    private val sharing = withLiveScan && flags != null &&
        snapshots.values.single().statements.values.none { it is PersonRemove } &&
        (expected <= MAX_SHARED_HEADERS || !queries.hasLongCopyChain(accountId, MAX_SHARED_HEADERS).executeAsOne())
    private val chains = if (sharing) {
        emptyList()
    } else {
        queries.getCopyChains(accountId, key).executeAsList()
            .map { ChainId(Id.of(it.dev), Id.of(it.auth)) }
    }
    private val rules = RebuildRules(mergedStatements(snapshots.values, chains.mapTo(mutableSetOf()) { it.device }))
    private var flaggedCount = 0L
    private val positions = mutableMapOf<Id, MutableList<FrozenRow>>()
    private val verdicts = HashMap<Id, EntryVerdict>()
    private val visible = mutableSetOf<Id>()
    private val times = mutableMapOf<Id, ULong>()

    fun prepare(): Set<Id> {
        val count = if (flags == null) {
            chains.sumOf(::scanJoined)
        } else {
            // The full scan has already supplied the headers when sharing.
            if (!sharing) chains.forEach { FlaggedChain(it).read() }
            flaggedCount
        }
        flags = null
        check(count == expected) { "A header a kept copy holds is missing or unreadable." }
        return visible
    }

    fun sharedChain(chain: ChainId): FlaggedChain? = if (sharing) FlaggedChain(chain) else null

    /** Only immutable header fields come from the live walk. The two graphs
     * have separate links, cut-offs, signatures and verdicts. */
    inner class FlaggedChain(private val chain: ChainId) {
        private val walk = rules.chain(chain)
        private val source = losses.values.single()
        private val belongs = source.collection(chain.auth) == collection
        private val membership = checkNotNull(flags)
        private var empty = true

        /** An isolated revoke, for example, has no full live scan to join. */
        fun read() {
            val device = chain.device.toByteArray()
            val auth = chain.auth.toByteArray()
            var first = Long.MIN_VALUE
            do {
                ensureActive()
                val page = entries.getRebuildChainPage(accountId, device, auth, first, PAGE_SIZE).executeAsList()
                for (row in page) {
                    if (membership.bits(row.position) == 0) continue
                    val key = store.entryKey(chain.auth, row.gen)
                    add(row, Id.of(row.entryId), row.prev?.let(Id::of), key, Id.of(row.item))
                }
                if (page.size < PAGE_SIZE || page.last().position == Long.MAX_VALUE) break
                first = page.last().position + 1
            } while (true)
            finish()
        }

        fun add(
            row: GetRebuildChainPage,
            id: Id,
            prev: Id?,
            key: KeyRef,
            item: Id,
        ) {
            val bits = membership.bits(row.position)
            if (bits == 0) return
            empty = false
            flaggedCount++
            val signed = bits and CopyFlags.SIGNED != 0
            if (belongs && !source.purged(collection, item)) visible += item
            if (walk.collection == collection) {
                val payload = bits and CopyFlags.PAYLOAD != 0
                val frozen = FrozenRow(row.position, signed, payload, checkNotNull(row.changeBytes))
                positions.getOrPut(item) { mutableListOf() } += frozen
            }
            walk.add(id, prev, key, signed)
        }

        fun finish() {
            if (empty) return
            walk.finish(::readableStart) { id, fact -> fact.verdict?.let { verdicts[id] = it } }
        }
    }

    private fun scanJoined(chain: ChainId): Long {
        val walk = rules.chain(chain)
        val sources = losses.filterValues { it.collection(chain.auth) == collection }
        var count = 0L
        var first = Long.MIN_VALUE
        val device = chain.device.toByteArray()
        val auth = chain.auth.toByteArray()
        do {
            ensureActive()
            val page = queries.getCopyChainPage(accountId, device, auth, first, PAGE_SIZE, key).executeAsList()
            if (page.isEmpty()) break
            val groups = page.groupBy { it.position }
            for ((position, forms) in groups) {
                val row = forms.first()
                if (row.loss == null) continue
                count += forms.size
                val item = Id.of(row.item)
                if (forms.any { sources[Id.of(checkNotNull(it.loss))]?.purged(collection, item) == false }) {
                    visible += item
                }
                val signed = forms.any { it.signed == 1L }
                if (walk.collection == collection) {
                    val payload = forms.any { it.payload == 1L }
                    val frozen = FrozenRow(position, signed, payload, checkNotNull(row.changeBytes))
                    positions.getOrPut(item) { mutableListOf() } += frozen
                }
                walk.add(Id.of(row.entryId), row.prev?.let(Id::of), store.entryKey(chain.auth, row.gen), signed)
            }
            val last = page.last().position
            if (last != Long.MAX_VALUE) first = last + 1
        } while (groups.size.toLong() == PAGE_SIZE && last != Long.MAX_VALUE)
        walk.finish(::readableStart) { id, fact -> fact.verdict?.let { verdicts[id] = it } }
        return count
    }

    private fun readableStart(id: Id): Boolean {
        val bytes = id.toByteArray()
        val members = queries.getCopyMemberships(accountId, key, listOf(bytes)).executeAsList()
        if (members.isEmpty()) return false
        val row = entries.getRebuildAuthority(accountId, bytes).executeAsOne()
        val chain = ChainId(Id.of(row.dev), Id.of(row.auth))
        val signed = members.any { it.signed == 1L }
        return rules.readable(ChainAuthority(chain, store.entryKey(chain.auth, row.gen), signed))
    }

    fun timeOf(id: Id): ULong? = times[id]

    /** Read small histories together. Decode one item at a time, in revision order. */
    fun forEach(
        items: List<Id>,
        consume: (Id, ItemAnswer) -> Unit,
    ) {
        var from = 0
        while (from < items.size) {
            val batch = mutableListOf<Long>()
            var bytes = 0L
            var end = from
            while (end < items.size && end - from < MAX_ITEMS) {
                val rows = positions[items[end]].orEmpty()
                bytes += rows.sumOf { it.bytes }
                if (batch.size + rows.size > PAGE_SIZE || bytes > MAX_CHANGE_BYTES) break
                rows.mapTo(batch) { it.position }
                end++
            }
            // The single-item reader pages an oversized history on its own.
            val loaded = if (batch.isEmpty()) null else changes(batch)
            for (index in from until maxOf(from + 1, end)) {
                val item = items[index]
                consume(item, checkNotNull(answer(item, loaded)))
            }
            from = maxOf(from + 1, end)
        }
    }

    private fun changes(batch: List<Long>): Map<Long, GetCopyChanges> {
        ensureActive()
        val rows = queries.getCopyChanges(accountId, batch).executeAsList()
        check(rows.size == batch.size)
        return rows.associateBy { it.position }
    }

    /**
     * Local positions identify the same immutable entries throughout this transaction.
     * Ignore extra live entries. A different live placement can leave a frozen entry
     * out of this batch, in which case read the complete item through the copy index.
     */
    fun sharedAnswer(
        item: Id,
        history: Map<Long, EntryHeader>,
    ): ItemAnswer {
        ensureActive()
        check(item in visible)
        times.clear()
        val payloads = mutableSetOf<Id>()
        val headers = positions[item].orEmpty().map { form ->
            val header = history[form.position] ?: return checkNotNull(answer(item))
            times[header.id] = header.change.time
            if (form.payload) payloads += header.id
            if (header.signed == form.signed) header else header.copy(signed = form.signed)
        }
        return rules.keptRow(headers, verdicts, payloads)
    }

    fun answer(
        item: Id,
        loaded: Map<Long, GetCopyChanges>? = null,
    ): ItemAnswer? {
        ensureActive()
        times.clear()
        val forms = positions[item].orEmpty()
        if (item !in visible) return null
        val ordinary = loaded != null || (forms.size <= PAGE_SIZE && forms.sumOf { it.bytes } <= MAX_CHANGE_BYTES)
        return if (ordinary) {
            val payloads = mutableSetOf<Id>()
            val headers = headers(item, loaded, payloads)
            rules.keptRow(headers, verdicts, payloads)
        } else {
            val graph = rules.keptHistory()
            for (page in forms.pages()) {
                val rows = changes(page.map { it.position })
                for (form in page) {
                    val row = rows.getValue(form.position)
                    val id = Id.of(row.entryId)
                    val change = store.decodedChange(item, checkNotNull(row.time), checkNotNull(row.what))
                    graph.add(id, ChainId(Id.of(row.dev), Id.of(row.auth)), change, verdicts[id], form.payload)
                }
            }
            val answer = graph.finish { false }
            for (field in answer.fields.values) {
                val winner = field.field.winner ?: continue
                times[winner] = graph.timeOf(winner)
            }
            answer
        }
    }

    /** Only the review screen needs excluded edits. No account-wide payloads or decoded
     * histories are retained. Foreign cut-off witnesses never enter a collection's positions. */
    fun excluded(): List<NativeExcluded> {
        val items = mutableSetOf<Id>()
        verdicts.asSequence()
            .filter { it.value == EntryVerdict.Void }
            .map { it.key.toByteArray() }
            .chunked(PAGE_SIZE.toInt())
            .forEach { ids ->
                ensureActive()
                queries.getExcludedItems(accountId, ids).executeAsList().forEach { bytes ->
                    val item = Id.of(bytes)
                    if (item in visible) items += item
                }
            }
        return items.flatMap { item ->
            ensureActive()
            times.clear()
            val payloads = mutableSetOf<Id>()
            val headers = headers(item, null, payloads)
            rules.excludedPaths(headers, verdicts, payloads).map { (header, paths) ->
                NativeExcluded(
                    item,
                    header.id,
                    header.device,
                    Instant.fromEpochMilliseconds(header.change.time.toLong()),
                    paths.sortedBy { it.value },
                    header.change.deleted,
                )
            }
        }.sortedWith(compareByDescending<NativeExcluded> { it.time }.thenBy { it.entry })
    }

    private fun headers(
        item: Id,
        loaded: Map<Long, GetCopyChanges>?,
        payloads: MutableSet<Id>,
    ): List<EntryHeader> = positions[item].orEmpty().pages().flatMap { batch ->
        val rows = loaded ?: changes(batch.map { it.position })
        batch.map { form ->
            val row = rows.getValue(form.position)
            val id = Id.of(row.entryId)
            val auth = Id.of(row.auth)
            val change = store.decodedChange(item, checkNotNull(row.time), checkNotNull(row.what))
            times[id] = change.time
            if (form.payload) payloads += id
            EntryHeader(
                id,
                Id.of(row.dev),
                auth,
                row.prev?.let(Id::of),
                store.entryKey(auth, row.gen),
                form.signed,
                change,
            )
        }
    }.toList()

    private class FrozenRow(
        val position: Long,
        val signed: Boolean,
        val payload: Boolean,
        val bytes: Long,
    )

    private companion object {
        /** Bound each fetch by both row count and encoded bytes. Always admit the first row. */
        fun List<FrozenRow>.pages(): Sequence<List<FrozenRow>> = sequence {
            var from = 0
            while (from < size) {
                var end = from
                var bytes = 0L
                while (end < size && end - from < PAGE_SIZE) {
                    bytes += get(end).bytes
                    if (end > from && bytes > MAX_CHANGE_BYTES) break
                    end++
                }
                yield(subList(from, end))
                from = end
            }
        }

        const val MAX_SHARED_HEADERS = 16_384L
        const val MAX_ITEMS = 128
        const val MAX_CHANGE_BYTES = 256 * 1024L
    }
}

/**
 * One byte per local header position, allocated in blocks so gaps and signed
 * row numbers are harmless. A sparse copy can exhaust the budget early, in
 * which case the reader uses the original join for the entire collection.
 */
private class CopyFlags private constructor() {
    private val blocks = mutableMapOf<Long, ByteArray>()

    private fun add(row: GetCopyFlagPage): Boolean {
        val block = blocks.getOrPut(row.position shr SHIFT) {
            if (blocks.size >= BLOCK_LIMIT) return false
            ByteArray(BLOCK_SIZE)
        }
        var bits = PRESENT
        if (row.signed == 1L) bits = bits or SIGNED
        if (row.payload == 1L) bits = bits or PAYLOAD
        block[row.position.toInt() and MASK] = bits.toByte()
        return true
    }

    fun bits(position: Long): Int = blocks[position shr SHIFT]?.get(position.toInt() and MASK)?.toInt() ?: 0

    companion object {
        private const val SHIFT = 12
        private const val BLOCK_SIZE = 1 shl SHIFT
        private const val MASK = BLOCK_SIZE - 1
        private const val BLOCK_LIMIT = 256
        const val CAPACITY = BLOCK_SIZE * BLOCK_LIMIT
        private const val PRESENT = 1
        const val SIGNED = 2
        const val PAYLOAD = 4

        // Read in copy index order. Fall back to the join if the whole index cannot fit.
        fun load(readPage: (after: ByteArray) -> List<GetCopyFlagPage>): CopyFlags? {
            val flags = CopyFlags()
            var after = byteArrayOf()
            while (true) {
                val page = readPage(after)
                for (row in page) if (!flags.add(row)) return null
                if (page.size.toLong() < PAGE_SIZE) return flags
                after = page.last().entryId
            }
        }
    }
}
