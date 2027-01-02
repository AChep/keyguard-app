package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.nativeaccount.GetSendingKeys
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.provider.nativeaccount.save.NativeItemReads
import com.artemchep.keyguard.provider.nativeaccount.save.NativeReviewItems
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlin.time.Clock
import kotlin.time.Instant

/** Bind detail reads to the registration that opened the screen. */
internal class NativeTransferPeer(
    val accountId: String,
    val local: Id,
    val device: Id,
)

internal data class NativeDeviceQueue(
    val outgoing: NativeOutgoing,
    val incoming: Map<NativeInboxReason, NativeReceivedChanges>,
    val canShowLimits: Boolean,
    val relayStorage: Boolean = true,
)

internal data class NativeOutgoing(
    val count: Int,
    val oldest: Instant?,
    val statements: Int,
    val deviceRemovals: Int,
    val personRemovals: Int,
    val revocations: Int,
) {
    val includesRemoval: Boolean get() = deviceRemovals > 0 || personRemovals > 0
    val otherStatements: Int get() = statements - deviceRemovals - personRemovals - revocations
}

internal data class NativeSending(
    val outgoing: NativeOutgoing,
    val items: List<Item>,
    val otherChanges: Int,
    val hasMore: Boolean,
) {
    data class Item(
        val id: String,
        val collectionId: String,
        val name: String?,
        val reprompt: Boolean,
        val type: DSecret.Type,
        val collection: String?,
        val count: Int,
    ) {
        override fun toString() = "NativeSending.Item([redacted])"
    }
}

internal data class NativePersonUsage(
    val reset: Instant,
    val amounts: List<Amount>,
) {
    data class Amount(
        val kind: IntakeKind,
        val used: Long,
        val limit: Long,
    )
}

/** Read-only. The summary never selects ciphers, entry headers, payloads or daily usage. */
internal class NativeDeviceTransfers(
    db: VaultDatabaseManager,
    crypto: NativeAccountCrypto,
    snapshots: NativeStatementSnapshots?,
    private val clock: Clock,
    private val limits: IntakeLimits,
) {
    private val reads = NativeItemReads(db, Primitives(crypto), snapshots)

    fun queue(peer: NativeTransferPeer): Flow<NativeDeviceQueue?> {
        val receiver = peer.device.toByteArray()
        val changes = reads.changes(peer.accountId) { db ->
            listOf(
                db.nativeOutboxQueries.getReceiverTotals(peer.accountId, receiver),
                db.nativeInboxQueries.getPeerWaitKinds(peer.accountId, receiver),
            )
        }
        return observe(peer, changes) { db, store, _ ->
            NativeDeviceQueue(
                outgoing = db.outgoing(peer),
                incoming = NativeInboxStore(db, peer.accountId).reasons(peer.device),
                canShowLimits = store.canShowLimits,
                relayStorage = store.relayStorage,
            )
        }
    }

    fun sending(
        peer: NativeTransferPeer,
        limit: Int,
    ): Flow<NativeSending?> {
        require(limit > 0)
        val receiver = peer.device.toByteArray()
        val changes = reads.changes(peer.accountId) { db ->
            listOf(
                db.nativeOutboxQueries.getReceiverTotals(peer.accountId, receiver),
                db.nativeOutboxQueries.getSendingKeys(null, peer.accountId, receiver, 0),
                db.collectionQueries.getByAccountId(peer.accountId),
                db.cipherQueries.getCipherSnapshots(),
            )
        }
        return observe(peer, changes) { db, store, person ->
            val outgoing = db.outgoing(peer)
            val keys = if (outgoing.count > outgoing.statements) {
                db.nativeOutboxQueries.getSendingKeys(
                    store.person.toByteArray(),
                    peer.accountId,
                    receiver,
                    limit.toLong() + 1,
                ).executeAsList()
            } else {
                emptyList()
            }
            val page = keys.take(limit)
            val items = SendingItems(db, store, person, reads.primitives).visible(page)
            val hasMore = keys.size > limit
            // Keep a count even if a whole page has no safe shortcut. Only the last page
            // can also account for entries without a readable header.
            val loaded = if (hasMore) page.sumOf { it.changes.toInt() } else outgoing.count - outgoing.statements
            NativeSending(
                outgoing = outgoing,
                items = items,
                otherChanges = loaded - items.sumOf { it.count },
                hasMore = hasMore,
            )
        }
    }

    fun usage(peer: NativeTransferPeer): Flow<NativePersonUsage?> {
        val changes = reads.changes(peer.accountId) { db ->
            listOf(db.nativeIntakeQueries.countByAccountId(peer.accountId))
        }
        return observe(peer, merge(changes, intakeDayStarts(clock))) { db, store, person ->
            if (!store.canShowLimits) return@observe null
            // Usage belongs to the charged person across their devices, regardless of who
            // delivered the changes. Unknown senders' separate shares are not added here.
            val now = clock.now()
            val used = db.nativeIntakeQueries.getByPerson(peer.accountId, person.toByteArray(), intakeDay(now))
                .executeAsList().associate { NativeIntakeStore.kindOf(it.kind) to it.bytes }
            val amounts = IntakeKind.entries.map { kind ->
                val limit = limits.of(kind, isHost = person == store.account.host)
                NativePersonUsage.Amount(kind, used[kind] ?: 0L, limit)
            }
            NativePersonUsage(nextIntakeDay(now), amounts)
        }
    }

    private val NativeAccountStore.canShowLimits: Boolean
        get() = account.type == AccountType.Shareable && person == account.host

    private fun <T : Any> observe(
        peer: NativeTransferPeer,
        changes: Flow<Unit>,
        read: (Database, NativeAccountStore, Id) -> T?,
    ): Flow<T?> = changes.conflate().map {
        try {
            reads.locked(peer.accountId) { db, store ->
                if (store.device != peer.local || peer.device == peer.local || !store.canReadItems()) return@locked null
                val person = store.giverState().state.activePeerPerson(peer.device) ?: return@locked null
                read(db, store, person)
            }
        } catch (_: NativeItemChangedException) {
            null
        }
    }.flowOn(Dispatchers.Default).distinctUntilChanged()
}

/** Both transfer details and diagnostics require an active device belonging to an active person. */
internal fun AccountState.activePeerPerson(device: Id): Id? =
    devices[device]?.takeIf { it.active && people[it.person] == true }?.person

private fun Database.outgoing(peer: NativeTransferPeer): NativeOutgoing {
    val row = nativeOutboxQueries.getReceiverTotals(peer.accountId, peer.device.toByteArray()).executeAsOne()
    return NativeOutgoing(
        count = row.rowCount.toInt(),
        oldest = row.oldest?.let(Instant::fromEpochMilliseconds),
        statements = row.statements.toInt(),
        deviceRemovals = row.devicesRemoved.toInt(),
        personRemovals = row.peopleRemoved.toInt(),
        revocations = row.revoked.toInt(),
    )
}

private class SendingItems(
    database: Database,
    private val store: NativeAccountStore,
    private val recipient: Id,
    primitives: Primitives,
) {
    private val review = NativeReviewItems(database, store, primitives)
    private val ids = ItemIds(primitives)
    private val giver = store.giverState()
    private val state = giver.state

    fun visible(keys: List<GetSendingKeys>): List<NativeSending.Item> {
        val counts = mutableMapOf<ItemKey, Int>()
        for (row in keys) {
            store.checkActive()
            val key = row.target() ?: continue
            counts[key] = (counts[key] ?: 0) + row.changes.toInt()
        }
        val selected = review.selectedItems(counts.keys.map { ItemIds.text(it.item) })
        return counts.mapNotNull { (key, count) ->
            val row = selected[ItemIds.text(key.item)] ?: return@mapNotNull null
            val target = row.target
            if (target.collectionId != key.collection.toString()) return@mapNotNull null
            NativeSending.Item(
                id = target.id,
                collectionId = target.collectionId,
                name = row.title.takeUnless { target.reprompt },
                reprompt = target.reprompt,
                type = row.type,
                collection = row.collection,
                count = count,
            )
        }
    }

    private fun GetSendingKeys.target(): ItemKey? {
        val source = ItemKey(Id.of(collection), Id.of(item))
        val key = when {
            source in state.purged -> null
            source.collection != store.person -> source
            recipient != store.person || giver.keys.privatePart != store.person -> null
            else -> viewKey(source.item)
        }
        return key?.takeIf {
            it.item != ItemIds.CollectionItem && it !in state.purged &&
                state.accessOf(store.person, it.collection) != null && state.accessOf(recipient, it.collection) != null
        }
    }

    private fun GetSendingKeys.viewKey(source: Id): ItemKey? {
        val collection = viewCollection?.let(Id::of)
        val item = viewItem?.let(Id::of)
        return if (collection != null && item != null && ids.view(collection, item) == source) {
            ItemKey(collection, item)
        } else {
            null
        }
    }
}
