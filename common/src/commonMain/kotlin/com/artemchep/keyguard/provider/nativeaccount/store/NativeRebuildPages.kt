package com.artemchep.keyguard.provider.nativeaccount.store

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.ItemAnswer
import com.artemchep.keyguard.feature.nativeaccount.pass.RebuildRules
import kotlin.time.Instant

/** Read only within the transaction that finished placement. Never write through an open cursor. */
internal class NativeRebuildPages(
    private val database: Database,
    private val store: NativeAccountStore,
    private val rules: RebuildRules,
    private val ensureActive: () -> Unit,
) {
    private val accountId = store.accountId

    fun read(
        item: ItemKey,
        times: MutableMap<Id, ULong>,
    ): ItemAnswer {
        val entries = database.nativeEntryQueries
        val graph = rules.itemHistory(item)
        val collection = item.collection?.toByteArray()
        val key = item.item.toByteArray()
        var first = Long.MIN_VALUE
        do {
            ensureActive()
            // Decode in the mapper so even a page of wide changes keeps just one JSON value.
            val positions = entries.getRebuildItemPage(accountId, collection, key, first, PAGE_SIZE) {
                    position,
                    entry,
                    device,
                    auth,
                    time,
                    what,
                    readable,
                    verdict,
                    state,
                ->
                checkNotNull(readable)
                graph.add(
                    Id.of(entry),
                    ChainId(Id.of(device), Id.of(auth)),
                    store.decodedChange(item.item, time, what),
                    verdict?.let(EntryVerdict::valueOf),
                    state == NativePayloadState.HELD,
                )
                position
            }.executeAsList()
            if (positions.size < PAGE_SIZE || positions.last() == Long.MAX_VALUE) break
            first = positions.last() + 1
        } while (true)
        ensureActive()
        val answer = graph.finish { id ->
            entries.getRebuildReadable(accountId, id.toByteArray()).executeAsOneOrNull()?.readable == 1L
        }
        for (field in answer.fields.values) {
            val winner = field.field.winner ?: continue
            times[winner] = graph.timeOf(winner)
        }
        return answer
    }

    /** Timer onsets are read only after the graph is released. Each payload belongs to one page. */
    fun timers(
        answer: ItemAnswer,
        now: Instant,
        resets: RebuildTimerResets,
        checkingOnly: Boolean,
    ) {
        if (checkingOnly) {
            if (answer.lacking.isNotEmpty() || answer.fields.values.any { it.shown is Shown.NotReceived }) {
                throw NeedsLockedRebuild()
            }
        }
        for (ids in answer.payloads.keys.asSequence().chunked(PAGE_SIZE.toInt())) {
            ensureActive()
            val page = database.nativePayloadQueries
                .getRebuildTimers(accountId, ids.map(Id::toByteArray))
                .executeAsList()
            check(page.size == ids.size)
            for (row in page) {
                val reasons = answer.payloads.getValue(Id.of(row.entryId))
                val timer = row.dueSince != null || row.dueRows != null || row.lastFoundDue != null
                when {
                    checkingOnly && (reasons.isNotEmpty() || timer) -> throw NeedsLockedRebuild()
                    reasons.isNotEmpty() -> store.writeDue(row.entryId, reasons, row.dueRows, now)
                    timer -> resets.add(row.position)
                }
            }
        }
    }

    private companion object {
        const val PAGE_SIZE = 256L
    }
}
