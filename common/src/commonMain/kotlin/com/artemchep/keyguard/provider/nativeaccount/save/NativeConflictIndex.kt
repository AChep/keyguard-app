package com.artemchep.keyguard.provider.nativeaccount.save

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCollection
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.bitwarden.GetCipherSnapshotsByIds
import com.artemchep.keyguard.data.nativeaccount.NativeItemConflict
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.usecase.util.canEdit
import com.artemchep.keyguard.provider.nativeaccount.NATIVE_ACCOUNT_ROWS_MODEL
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore

/** A route can identify an item, but cannot confer permission to read or change it. */
internal data class NativeReviewTarget(
    val id: String,
    val collectionId: String,
    val revision: Long,
    val reprompt: Boolean,
    val canEdit: Boolean,
)

internal data class NativeConflictItem(
    val target: NativeReviewTarget,
    val count: Int,
    val type: DSecret.Type,
    val name: String?,
    val collection: String?,
) {
    override fun toString() = "NativeConflictItem([redacted])"
}

internal sealed interface NativeConflictIndex {
    data object Checking : NativeConflictIndex
    data object Restricted : NativeConflictIndex
    data object Failed : NativeConflictIndex
    data class Ready(val items: Map<String, NativeConflictItem>) : NativeConflictIndex
}

/** One transaction. Only projected rows with a conflict are read. No history or payloads. */
internal class NativeReviewItems(
    private val database: Database,
    private val store: NativeAccountStore,
    primitives: Primitives,
) {
    private val accountId = store.accountId
    private val rows by lazy { NativeAccountRows(database, store, primitives) }
    private val editable = mutableMapOf<Id, Boolean>()

    fun index(
        includeNames: Boolean,
        cipherId: String?,
    ): NativeConflictIndex {
        if (store.rowsModel() != NATIVE_ACCOUNT_ROWS_MODEL) return NativeConflictIndex.Checking
        val queries = database.nativeItemConflictQueries
        val counts = if (cipherId == null) {
            queries.getByAccountId(accountId).executeAsList()
        } else {
            queries.getByCipherId(accountId, cipherId).executeAsList()
        }
        return when {
            counts.isEmpty() && !includeNames && cipherId == null -> NativeConflictIndex.Ready(emptyMap())
            !store.canReadItems() -> NativeConflictIndex.Restricted
            else -> NativeConflictIndex.Ready(visibleItems(counts, includeNames))
        }
    }

    private fun visibleItems(
        counts: List<NativeItemConflict>,
        includeNames: Boolean,
    ): Map<String, NativeConflictItem> {
        val byId = counts.associateBy { it.cipherId }
        val items = mutableMapOf<String, NativeConflictItem>()
        forEachVisibleItem(byId.keys) { item ->
            val id = item.target.id
            val count = byId.getValue(id)
            // A count for another collection is stale.
            if (item.target.collectionId != count.collectionId) return@forEachVisibleItem
            items[id] = NativeConflictItem(
                target = item.target,
                count = count.fieldCount.toInt(),
                type = item.type,
                name = item.title.takeIf { includeNames },
                collection = item.collection.takeIf { includeNames },
            )
        }
        return items
    }

    /** Independent of the index, so that the item menu works while older rows are being upgraded. */
    fun selected(cipherId: String): Selected? = selectedItems(listOf(cipherId))[cipherId]

    /** Resolve only the requested items, with the same checks as a single item shortcut. */
    fun selectedItems(ids: Collection<String>): Map<String, Selected> = buildMap {
        if (ids.isEmpty() || !store.canReadItems()) return@buildMap
        forEachVisibleItem(ids) { put(it.target.id, it) }
    }

    /** The caller checked account access. Keep item names within each batch when reading badges. */
    private fun forEachVisibleItem(
        ids: Collection<String>,
        accept: (Selected) -> Unit,
    ) {
        val showCollection = store.account.type == AccountType.Shareable
        for (batch in ids.chunked(BATCH_SIZE)) {
            store.checkActive()
            val rows = database.cipherQueries.getCipherSnapshotsByIds(batch).executeAsList()
            val collections =
                readableCollections(rows.mapNotNullTo(mutableSetOf()) { it.data_.collectionIds.singleOrNull() })
            for (row in rows) {
                val collection = collections[row.data_.collectionIds.singleOrNull()]
                val target = collection?.let { target(row, it) } ?: continue
                val name = collection.name.takeIf { showCollection && it.isNotBlank() }
                accept(Selected(target, row.data_.name, name, row.data_.type.toDomain()))
            }
        }
    }

    class Selected(
        val target: NativeReviewTarget,
        val title: String?,
        val collection: String?,
        val type: DSecret.Type,
    )

    private fun readableCollections(ids: Set<String>): Map<String, BitwardenCollection> = ids
        .asSequence()
        .chunked(BATCH_SIZE)
        .flatMap { batch ->
            store.checkActive()
            database.collectionQueries.getByCollectionIds(accountId, batch).executeAsList()
        }
        .map { it.data_ }
        .filter { it.accountId == accountId && !it.hidePasswords && !it.service.deleted && it.deletedDate == null }
        .associateBy { it.collectionId }

    private fun target(
        row: GetCipherSnapshotsByIds,
        collection: BitwardenCollection,
    ): NativeReviewTarget? {
        val cipher = row.data_
        val item = ItemIds.item(row.cipherId)?.takeUnless { it == ItemIds.CollectionItem }
        val live = row.keptRowId == null && !cipher.service.deleted && cipher.deletedDate == null
        val owned = live && cipher.accountId == accountId && cipher.cipherId == row.cipherId
        if (!owned || item == null || cipher.collectionIds.singleOrNull() != collection.collectionId) return null

        val key = Id.parseHex(collection.collectionId)
        val giver = store.giverState()
        val visible = giver.state.accessOf(store.person, key) != null && ItemKey(key, item) !in giver.state.purged
        return if (visible) {
            val canEdit = editable.getOrPut(key) {
                !collection.readOnly && !rows.readOnly(key, giver.state, giver.keys)
            }
            NativeReviewTarget(
                id = row.cipherId,
                collectionId = collection.collectionId,
                revision = row.dataRevCounter,
                reprompt = cipher.reprompt == BitwardenCipher.RepromptType.Password,
                canEdit = canEdit && cipher.service.canEdit(),
            )
        } else {
            null
        }
    }

    private companion object {
        const val BATCH_SIZE = 256
    }
}
