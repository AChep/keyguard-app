package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.util.flow.debounceAfterFirst
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.nativeaccount.WaitingItems
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.answerItem
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.save.NativeItemReads
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAskKind
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import com.artemchep.keyguard.provider.nativeaccount.store.within
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlin.time.Duration.Companion.milliseconds

internal data class NativeWaitingItem(
    val id: String,
    val collectionId: String,
    val name: String?,
    val collection: String?,
    val type: DSecret.Type,
    val missingValues: Boolean,
) {
    override fun toString() = "NativeWaitingItem([redacted])"
}

internal data class NativeWaitingList(
    val summary: DItemWaits,
    val items: List<NativeWaitingItem> = emptyList(),
    val restricted: Boolean = false,
)

internal data class NativeWaitingDetail(
    val missing: Set<String>,
    val unavailable: Set<String>,
    val earlier: Boolean,
    val withheld: Boolean = false,
    val privateChanges: Boolean = false,
) {
    override fun toString() = "NativeWaitingDetail([redacted])"
}

/** A vault-local, read-only view of the last pass. Never starts a link or opens a payload. */
class NativeItemWaits(
    private val db: VaultDatabaseManager,
    crypto: NativeAccountCrypto,
    private val snapshots: NativeStatementSnapshots? = null,
) {
    private val primitives = Primitives(crypto)
    private val ids = ItemIds(primitives)
    private val reads = NativeItemReads(db, primitives, snapshots)
    private val retries =
        MutableSharedFlow<String>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    fun summary(accountId: String): Flow<DItemWaits> = observe(accountId, DItemWaits.Unavailable) { reader ->
        reader?.list(includeItems = false)?.summary ?: DItemWaits.None
    }

    internal fun items(accountId: String): Flow<NativeWaitingList> = observe(
        accountId,
        failed = NativeWaitingList(DItemWaits.Unavailable),
        retrying = NativeWaitingList(DItemWaits.Checking),
        requireAccess = true,
    ) { reader ->
        reader?.list(includeItems = true) ?: NativeWaitingList(DItemWaits.None, restricted = true)
    }

    /** A selected row can stay open after its last ask clears, but never after losing access. */
    internal fun canOpen(
        accountId: String,
        cipherId: String,
        collectionId: String,
    ): Flow<Boolean> = observe(accountId, false, requireAccess = true) { reader ->
        reader?.canOpen(cipherId, collectionId) == true
    }

    internal fun detail(
        accountId: String,
        cipherId: String,
        collectionId: String,
        showFields: Boolean = true,
        revision: Long? = null,
    ): Flow<NativeWaitingDetail?> = observe(accountId, null, watchPayloads = true) { reader ->
        reader?.detail(cipherId, collectionId, showFields, revision)
    }

    internal fun retry(accountId: String) {
        retries.tryEmit(accountId)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> observe(
        accountId: String,
        failed: T,
        retrying: T? = null,
        requireAccess: Boolean = false,
        watchPayloads: Boolean = false,
        read: (NativeWaitReader?) -> T,
    ): Flow<T> = retries.filter { it == accountId }
        .map { true }
        .onStart { emit(false) }
        .flatMapLatest { retry ->
            flow {
                if (retry && retrying != null) emit(retrying)
                val changes = reads.changes(accountId) { database ->
                    listOfNotNull(
                        database.nativeAskQueries.waitingItems(null, accountId),
                        database.collectionQueries.getByAccountId(accountId),
                        database.folderQueries.getIdsByAccountId(accountId),
                        database.cipherQueries.getCipherSnapshots(),
                        if (watchPayloads) database.nativePayloadQueries.getHeldSize(accountId) else null,
                    )
                }
                // Keep a selection responsive to a revocation even during a continuous exchange.
                val signals = if (requireAccess || watchPayloads) changes else changes.debounceAfterFirst(READ_PAUSE)
                emitAll(
                    signals.map {
                        runCatchingUnlessCancelled {
                            locked(accountId, requireAccess, read)
                        }.getOrElse { failed }
                    },
                )
            }.catch { emit(failed) }
        }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()

    private suspend fun <T> locked(
        accountId: String,
        requireAccess: Boolean,
        read: (NativeWaitReader?) -> T,
    ): T = db.mutate("NativeItemWaits") { database ->
        val context = currentCoroutineContext()
        database.transactionWithResult {
            // The common case for a status indicator or item costs one indexed existence check.
            if (!requireAccess && !database.nativeAskQueries.hasAsks(accountId).executeAsOne()) {
                return@transactionWithResult read(null)
            }
            val token = database.nativeAccountToken(accountId) ?: return@transactionWithResult read(null)
            val store = NativeAccountStore(
                database,
                token,
                primitives,
                checkActive = { context.ensureActive() },
                shared = snapshots?.within(this),
            )
            if (!store.canReadItems()) return@transactionWithResult read(null)
            read(NativeWaitReader(database, store, ids))
        }
    }.bind()

    private companion object {
        val READ_PAUSE = 200.milliseconds
    }
}

/** All decisions here refer to one vault transaction, including the current projection and access. */
private class NativeWaitReader(
    private val database: Database,
    private val store: NativeAccountStore,
    private val ids: ItemIds,
) {
    private val accountId = store.accountId
    private val shareable = store.account.type == AccountType.Shareable
    private val state = store.giverState().state
    private val hasPrivatePart get() = store.giverState().keys.privatePart == store.person
    private val folders by lazy { database.folderQueries.getIdsByAccountId(accountId).executeAsList().toSet() }
    private val collections by lazy {
        database.collectionQueries.getByAccountId(accountId).executeAsList()
            .map { it.data_ }
            .filter { !it.service.deleted && it.deletedDate == null }
            .associateBy { it.collectionId }
    }

    private fun readable(key: ItemKey): Boolean = key !in state.purged &&
        state.accessOf(store.person, key.collection) != null && key.collection.toString() in collections

    private fun BitwardenCipher.matches(key: ItemKey): Boolean = this.accountId == store.accountId &&
        cipherId == ItemIds.text(key.item) && collectionIds.singleOrNull() == key.collection.toString() &&
        deletedDate == null && !service.deleted

    /** Only the owner asks for their private values. Private history is never requested from another person. */
    private fun WaitingItems.target(): ItemKey? {
        val source = ItemKey(collection?.let(Id::of), Id.of(item))
        val target = viewCollection?.let(Id::of)
        val targetItem = viewItem?.let(Id::of)
        return when {
            source in state.purged -> null

            source.collection != store.person -> source.takeIf(::readable)

            kind != NativeAskKind.PAYLOAD || !hasPrivatePart -> null

            target != null && targetItem != null -> ItemKey(target, targetItem)
                .takeIf { readable(it) && ids.view(target, targetItem) == source.item }

            // An unmapped view can belong to a purged or revoked item. Only count known metadata.
            source.item == ItemIds.CollectionItem || isFolder(source) -> source

            else -> null
        }
    }

    private fun isFolder(source: ItemKey): Boolean {
        if (ItemIds.text(source.item) in folders) return true
        // The folder projection needs a name. An unmapped favorite has no such field.
        return answerItem(store, source).fields[FieldPath("/name")]?.shown is Shown.NotReceived
    }

    fun list(includeItems: Boolean): NativeWaitingList {
        val result = WaitingResult()
        val changes = mutableMapOf<ItemKey, RequestedChanges>()
        val rows = database.nativeAskQueries.waitingItems(store.person.toByteArray(), accountId).executeAsList()
        for (row in rows) {
            store.checkActive()
            val key = row.target() ?: continue
            val privatePart = row.collection?.let(Id::of) == store.person
            if (key.collection == store.person || key.item == ItemIds.CollectionItem) {
                result.other(privatePart)
            } else {
                val change = changes.getOrPut(key) { RequestedChanges() }
                if (privatePart) change.privateChanges = true
                if (row.kind == NativeAskKind.PAYLOAD) change.missingValues = true
            }
        }
        for (batch in changes.entries.chunked(BATCH_SIZE)) {
            store.checkActive()
            val ciphers = database.cipherQueries.getCipherSnapshotsByIds(batch.map { ItemIds.text(it.key.item) })
                .executeAsList().associateBy { it.cipherId }
            for ((key, change) in batch) {
                val row = ciphers[ItemIds.text(key.item)]
                when {
                    // The type itself may still be in transit. Never fabricate a vault row.
                    row == null -> result.other(change.privateChanges)

                    row.keptRowId == null && row.data_.matches(key) -> {
                        result.visible(change)
                        if (includeItems) result.items += row.data_.toWaitingItem(change.missingValues)
                    }
                }
            }
        }
        return result.build()
    }

    private fun BitwardenCipher.toWaitingItem(missing: Boolean): NativeWaitingItem {
        val collectionId = collectionIds.single()
        return NativeWaitingItem(
            id = cipherId,
            collectionId = collectionId,
            name = name,
            collection = collections[collectionId]?.name?.takeIf { shareable && it.isNotBlank() },
            type = type.toDomain(),
            missingValues = missing,
        )
    }

    fun canOpen(
        cipherId: String,
        collectionId: String,
    ): Boolean = openKey(cipherId, collectionId, revision = null) != null

    private fun openKey(
        cipherId: String,
        collectionId: String,
        revision: Long?,
    ): ItemKey? {
        val item = ItemIds.item(cipherId) ?: return null
        val key = ItemKey(Id.parseHex(collectionId), item)
        val row = database.cipherQueries.getCipherSnapshotsByIds(listOf(cipherId)).executeAsOneOrNull()
        return when {
            row == null || row.keptRowId != null -> null
            revision != null && row.dataRevCounter != revision -> null
            row.data_.matches(key) && readable(key) -> key
            else -> null
        }
    }

    fun detail(
        cipherId: String,
        collectionId: String,
        showFields: Boolean,
        revision: Long?,
    ): NativeWaitingDetail? {
        val key = openKey(cipherId, collectionId, revision) ?: return null
        val mayShowFields = showFields && collections[collectionId]?.hidePasswords == false
        val view = ItemKey(store.person, ids.view(checkNotNull(key.collection), key.item))
        val itemKinds = kinds(key)
        val earlier = NativeAskKind.HEADER in itemKinds
        val itemValues = NativeAskKind.PAYLOAD in itemKinds
        val privateValues = NativeAskKind.PAYLOAD in kinds(view)
        val missing = mutableSetOf<String>()
        val unavailable = mutableSetOf<String>()
        if (mayShowFields) {
            if (itemValues) readFields(key, missing, unavailable)
            if (privateValues) readFields(view, missing, unavailable)
        }
        val withheld = !mayShowFields && (itemValues || privateValues)
        return NativeWaitingDetail(
            missing = missing,
            unavailable = unavailable,
            earlier = earlier,
            withheld = withheld,
            privateChanges = mayShowFields && privateValues,
        ).takeIf { earlier || withheld || missing.isNotEmpty() || unavailable.isNotEmpty() }
    }

    private fun kinds(key: ItemKey): List<String> = if (key in state.purged ||
        (key.collection == store.person && !hasPrivatePart)
    ) {
        emptyList()
    } else {
        database.nativeAskQueries.kindsByItem(accountId, key.collection?.toByteArray(), key.item.toByteArray())
            .executeAsList()
    }

    private fun readFields(
        part: ItemKey,
        missing: MutableSet<String>,
        unavailable: MutableSet<String>,
    ) {
        val absent = mutableMapOf<Id, Boolean>()
        for ((path, answer) in answerItem(store, part).fields) {
            val entry = (answer.shown as? Shown.NotReceived)?.entry ?: continue
            // The protocol also treats unreadable bytes as absent. Only call the value
            // unreceived when there is no record at all, including an erasure marker.
            val neverReceived = absent.getOrPut(entry) {
                database.nativePayloadQueries.getStateByEntryId(accountId, entry.toByteArray())
                    .executeAsOneOrNull() == null
            }
            if (neverReceived) missing += path.value else unavailable += path.value
        }
    }

    private companion object {
        const val BATCH_SIZE = 256
    }
}

private class RequestedChanges {
    var privateChanges = false
    var missingValues = false
}

private class WaitingResult {
    val items = mutableListOf<NativeWaitingItem>()
    private var count = 0
    private var other = false
    private var missingValues = false
    private var privateChanges = false

    fun other(privatePart: Boolean) {
        other = true
        if (privatePart) privateChanges = true
    }

    fun visible(change: RequestedChanges) {
        count++
        if (change.privateChanges) privateChanges = true
        if (change.missingValues) missingValues = true
    }

    fun build(): NativeWaitingList {
        val summary = if (count == 0 && !other) {
            DItemWaits.None
        } else {
            DItemWaits.Waiting(count, other, missingValues, privateChanges)
        }
        return NativeWaitingList(summary, items)
    }
}
