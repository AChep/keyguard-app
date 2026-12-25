package com.artemchep.keyguard.provider.nativeaccount.store

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey

/** A snapshot for sizing work. A missing platform estimate uses a conservative fixed budget. */
internal expect fun nativeHeapHeadroom(): Long?

/**
 * Performance policy only. Measure once per rebuild. The cap limits exposure to a stale
 * estimate, and the bounded probe stops as soon as even the header count rules out a full load.
 */
internal class NativeRebuildBudget(headroom: Long?) {
    private val allowance = headroom?.coerceIn(0, MAX_HEADROOM)?.let { it * 2 / 5 } ?: MIN_BATCH
    val batchBytes = allowance.coerceIn(MIN_BATCH, MAX_BATCH)

    fun fitsInMemory(
        database: Database,
        accountId: String,
    ): Boolean {
        val limit = allowance / HEADER_BYTES + 1
        if (database.nativeEntryQueries.getRebuildCount(accountId, limit).executeAsOne() == limit) return false
        val cost = database.nativeEntryQueries.getRebuildCost(accountId).executeAsOne()
        val entries = estimate(cost.headers, cost.changes) + cost.encoded
        // The payloads are read only where the entries fit.
        return entries <= allowance &&
            entries + database.nativePayloadQueries.getHeldSize(accountId).executeAsOne() * PAYLOAD_FACTOR <= allowance
    }

    /** A grant or device pass knows only some writers. Probe the whole item in that case. */
    fun oversized(
        database: Database,
        accountId: String,
        item: ItemKey,
    ): Boolean {
        val limit = batchBytes / HEADER_BYTES + 1
        val cost = database.nativeEntryQueries.getRebuildItemCost(
            accountId,
            item.collection?.toByteArray(),
            item.item.toByteArray(),
            limit,
        ).executeAsOne()
        return estimate(cost.headers, cost.changes) + cost.headers * INLINE_BYTES > batchBytes
    }

    /** One collection per query. Always make progress even when one item exceeds the target. */
    fun endOfBatch(
        items: List<RebuildRead>,
        start: Int,
    ): Int {
        var end = start
        var left = batchBytes
        val collection = items[start].key.collection
        while (end < items.size && end - start < MAX_ITEMS && items[end].key.collection == collection) {
            val size = items[end].history.bytes
            if (end > start && size > left) break
            left -= size
            end++
        }
        return end
    }

    companion object {
        /** Maximum combined sealed header and payload size charged to each batched row. */
        const val INLINE_BYTES = 1024L
        private const val MAX_ITEMS = 256
        private const val MIB = 1024L * 1024L
        private const val MIN_BATCH = 8 * MIB
        private const val MAX_BATCH = 32 * MIB
        private const val MAX_HEADROOM = 160 * MIB
        private const val HEADER_BYTES = 6144L
        private const val CHANGE_FACTOR = 8
        private const val PAYLOAD_FACTOR = 4

        /** Heuristic for decoded objects, field sets and replacement links, in bytes. */
        fun estimate(
            headers: Long,
            changes: Double,
        ): Long = (headers * HEADER_BYTES + changes * CHANGE_FACTOR).toLong()
    }
}
