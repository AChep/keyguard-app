package com.artemchep.keyguard.provider.nativeaccount.save

import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.nativeaccount.GetItemHistory
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAskKind
import com.artemchep.keyguard.provider.nativeaccount.store.StoredWhat
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlin.time.Instant

/** The item that was verified. Neither an item name nor a field name belongs in a route. */
internal data class NativeHistoryItem(
    val accountId: String,
    val cipherId: String,
    val collectionId: String,
    val reprompt: Boolean,
) {
    override fun toString() = "NativeHistoryItem([redacted])"
}

internal sealed interface NativeHistorySource {
    data object Failed : NativeHistorySource

    data object Restricted : NativeHistorySource

    data class Current(
        val revision: Long,
        val title: String?,
        val collection: String?,
        val keys: List<ItemKey>,
        val partial: Boolean,
    ) : NativeHistorySource {
        override fun toString() = "NativeHistorySource.Current([redacted])"
    }
}

/** SQLite orders BLOBs by unsigned bytes, just like [Id]. Both parts are needed for one sync batch. */
internal data class NativeHistoryCursor(
    val receivedAt: Long,
    val id: Id,
) : Comparable<NativeHistoryCursor> {
    override fun compareTo(other: NativeHistoryCursor): Int =
        compareValuesBy(this, other, NativeHistoryCursor::receivedAt, NativeHistoryCursor::id)

    override fun toString() = "NativeHistoryCursor([redacted])"
}

internal class NativeHistoryEvent(
    val cursor: NativeHistoryCursor,
    val author: Id?,
    val device: Id,
    val personal: Boolean,
    val editedAt: Instant?,
    val fields: NativeHistoryFields,
)

internal class NativeHistoryPage(
    val events: List<NativeHistoryEvent>,
    val next: NativeHistoryCursor?,
)

/** Header metadata only. No entry, payload, or link to a past value is opened. */
internal class NativeItemHistory(private val reads: NativeItemReads) {
    private val ids = ItemIds(reads.primitives)

    /** A change in another item can invalidate a table, but does not change this item's source. */
    fun observe(item: NativeHistoryItem): Flow<NativeHistorySource> = reads.observe(
        accountId = item.accountId,
        failed = NativeHistorySource.Failed,
        restricted = NativeHistorySource.Restricted,
        tables = { listOf(it.nativeAskQueries.hasAsks(item.accountId)) },
    ) { database, store -> source(database, store, item) }

    private fun source(
        database: Database,
        store: NativeAccountStore,
        item: NativeHistoryItem,
    ): NativeHistorySource.Current {
        val selected = NativeReviewItems(database, store, reads.primitives).selected(item.cipherId)
        val target = selected?.target
        if (target == null || target.collectionId != item.collectionId || target.reprompt != item.reprompt) {
            throw NativeItemChangedException()
        }
        val collection = Id.parseHex(target.collectionId)
        val id = checkNotNull(ItemIds.item(target.id))
        val keys = buildList {
            add(ItemKey(collection, id))
            val giver = store.giverState()
            if (giver.keys.privatePart == store.person) {
                val view = ItemKey(store.person, ids.view(collection, id))
                if (view !in giver.state.purged) add(view)
            }
        }
        val partial = keys.any { key ->
            val kinds = database.nativeAskQueries.kindsByItem(
                item.accountId,
                key.collection?.toByteArray(),
                key.item.toByteArray(),
            )
            NativeAskKind.HEADER in kinds.executeAsList()
        }
        return NativeHistorySource.Current(target.revision, selected.title, selected.collection, keys, partial)
    }

    /** A newer source supersedes an in-flight page. Never append across permission or revision changes. */
    suspend fun page(
        item: NativeHistoryItem,
        expected: NativeHistorySource.Current,
        before: NativeHistoryCursor? = null,
    ): NativeHistoryPage? = reads.locked(item.accountId) { database, store ->
        val current = source(database, store, item)
        if (current != expected) return@locked null
        // One ordered index seek per key. Even a very long history needs at most two short runs.
        val headers = current.keys.flatMap { key ->
            database.nativeEntryQueries.getItemHistory(
                accountId = item.accountId,
                collection = key.collection?.toByteArray(),
                item = key.item.toByteArray(),
                beforeTime = before?.receivedAt ?: Long.MAX_VALUE,
                beforeId = before?.id?.toByteArray() ?: byteArrayOf(),
                pageSize = PAGE_SIZE + 1L,
            ).executeAsList().map { Header(it, key.collection == store.person) }
        }.sortedByDescending { it.cursor }
        val events = headers.take(PAGE_SIZE).map { header ->
            store.checkActive()
            header.event(store)
        }
        val next = if (headers.size > PAGE_SIZE) events.last().cursor else null
        NativeHistoryPage(events, next)
    }

    private class Header(
        val row: GetItemHistory,
        val personal: Boolean,
    ) {
        val cursor = NativeHistoryCursor(row.receivedAt, Id.of(row.entryId))

        fun event(store: NativeAccountStore): NativeHistoryEvent {
            val statements = store.statements()
            val device = Id.of(row.dev)
            val writer = statements.statements[device] ?: statements.keptBeside[device]
            val what = Json.decodeFromString(StoredWhat.serializer(), row.what)
            return NativeHistoryEvent(
                cursor = cursor,
                author = writer?.by,
                device = device,
                personal = personal,
                editedAt = row.time.takeIf { it >= 0L }?.let(Instant::fromEpochMilliseconds),
                fields = NativeHistoryFields.of(what, personal),
            )
        }
    }

    private companion object {
        const val PAGE_SIZE = 30
    }
}
