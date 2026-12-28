package com.artemchep.keyguard.provider.nativeaccount.rows

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.KeyState
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.give.GiverState
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.ItemAnswer
import com.artemchep.keyguard.feature.nativeaccount.pass.Outcome
import com.artemchep.keyguard.provider.nativeaccount.store.NativeRebuild

/**
 * The same ordered item keys, backed by a complete outcome or by the prepared
 * chain scan. Only the latter still needs to persist asks and erasure timers.
 */
internal class NativeRebuildItems private constructor(
    val holdings: Holdings,
    private val items: Set<ItemKey>,
    val timeOf: (Id) -> ULong?,
    val batch: NativeRebuild?,
    private val answer: (ItemKey, Boolean) -> ItemAnswer?,
    val state: AccountState,
    val keys: KeyState,
) {
    /** [giver] is of the statements [holdings] holds: its state and keys are theirs. */
    constructor(holdings: Holdings, outcome: Outcome, giver: GiverState) : this(
        holdings,
        outcome.items.keys,
        { holdings.headers[it]?.change?.time },
        null,
        { key, _ -> outcome.items[key] },
        giver.state,
        giver.keys,
    )

    constructor(holdings: Holdings, items: Set<ItemKey>, pass: NativeRebuild) : this(
        holdings,
        items,
        pass::timeOf,
        pass,
        pass::answer,
        pass.rules.state,
        pass.rules.keys,
    )

    class Layout(
        val folders: List<ItemKey>,
        val ciphers: List<ItemKey>,
        val copies: Set<Id>,
    )

    /**
     * Discover all view ids before deciding which private items are folders. Every
     * readable collection participates, even if its cipher loses ownership of an id.
     * Keep the original order within each collection for revision assignment.
     */
    fun prepare(
        ids: ItemIds,
        collections: Set<Id>,
        copies: Set<Id>,
    ): Layout {
        val views = mutableSetOf<Id>()
        val ciphers = mutableListOf<ItemKey>()
        for (key in items) {
            val collection = key.collection ?: continue
            if (collection in collections) {
                views += ids.view(collection, key.item)
                if (key.item != ItemIds.CollectionItem) ciphers += key
            }
        }
        val folders = mutableListOf<ItemKey>()
        val unshown = mutableListOf<ItemKey>()
        // The profile row shows it.
        val account = ItemKey(holdings.person, ItemIds.CollectionItem)
        for (key in items) {
            if (key.collection in collections || key == account) continue
            if (key.collection == holdings.person && key.item !in views) {
                folders += key
            } else if (batch != null) {
                unshown += key
            }
        }
        batch?.batches?.unshown(unshown) { it.collection in copies && it.item != ItemIds.CollectionItem }
        ciphers.sortBy { it.collection }
        return Layout(folders, ciphers, copies)
    }

    fun name(item: ItemKey): ItemAnswer? = if (item in items) answer(item, true) else null

    /** A view is already covered by the pass over items without their own rows. */
    fun view(item: ItemKey): ItemAnswer? = if (item in items) answer(item, false) else null

    fun folders(
        keys: List<ItemKey>,
        write: (ItemKey, ItemAnswer) -> Unit,
    ) {
        if (batch == null) {
            for (key in keys) write(key, checkNotNull(answer(key, false)))
        } else {
            batch.batches.forEach(keys) { key, item, _ -> write(key, item) }
        }
    }

    /**
     * Both readers visit collections in ascending order. Within a collection the
     * batch may read in disk order, so reserve slots in the caller's order and
     * close any gaps left by invisible rows before publishing the revisions.
     */
    fun ciphers(
        database: Database,
        accountId: String,
        keys: List<ItemKey>,
        write: (ItemKey, ItemAnswer, Long?) -> String?,
    ): Set<String> {
        if (batch == null) {
            return keys.mapNotNullTo(mutableSetOf()) { key -> write(key, checkNotNull(answer(key, false)), null) }
        }
        val first = database.nativeAccountStateQueries.getByAccountId(accountId).executeAsOne().revision
        val slots = arrayOfNulls<String>(keys.size)
        batch.batches.forEach(keys, byPosition = true) { key, item, slot ->
            slots[slot] = write(key, item, first + slot + 1)
        }
        return database.finishRevisions(accountId, first, slots, batch.ensureActive)
    }
}
