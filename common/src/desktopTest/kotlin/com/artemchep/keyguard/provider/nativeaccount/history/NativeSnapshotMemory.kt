package com.artemchep.keyguard.provider.nativeaccount.history

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.give.GiverState
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemoveNow
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.takeAsArrival
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import com.artemchep.keyguard.provider.nativeaccount.store.sharedStore
import com.artemchep.keyguard.provider.nativeaccount.store.within
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import kotlinx.coroutines.runBlocking

/**
 * TEST ONLY: a holder of its own with one entry, of [device]'s statements at its state number,
 * published as a store in a transaction publishes it, and no store left: what the vault keeps of
 * the account between transactions. With [forced], every lazy of the entry's giver, of its
 * statements, its state and its keys is worked out first ([forceLazies]): the most a consumer
 * can add to it.
 */
internal fun warmedEntry(
    device: SyncDevice,
    forced: Boolean,
): NativeStatementSnapshots {
    val holder = NativeStatementSnapshots()
    device.locked { database ->
        database.transaction {
            NativeAccountStore(database, device.token, device.primitives, shared = holder.within(this)).statements()
        }
    }
    if (forced) {
        val giver = device.locked { database ->
            database.transactionWithResult {
                val store = NativeAccountStore(database, device.token, device.primitives)
                checkNotNull(holder.take(store, store.stateNumber())) { "The entry was not published." }
            }
        }
        forceLazies(giver)
    }
    check(holder.counts().held == 1)
    return holder
}

/**
 * Works out every `by lazy` of [giver], of its statements, its state and its keys, by their
 * delegates: the private indexes too, which only the protocol module reads.
 */
internal fun forceLazies(giver: GiverState) {
    listOf(giver, giver.statements, giver.state, giver.keys).forEach(::forceLazyFields)
}

private fun forceLazyFields(value: Any) {
    var type: Class<*>? = value.javaClass
    while (type != null && type != Any::class.java) {
        type.declaredFields
            .filter { Lazy::class.java.isAssignableFrom(it.type) }
            .forEach { field ->
                field.isAccessible = true
                (field.get(value) as Lazy<*>).value
            }
        type = type.superclass
    }
}

/**
 * The statements [host] signs to revoke, of each of [count] collections, the one grant that
 * lets [guest]'s person read it: each a loss on [guest]. Each removal's statements, the
 * `rekey` statements after it among them, in the order signed. The host keeps them.
 */
internal fun signRevokes(
    host: SyncDevice,
    guest: SyncDevice,
    count: Int,
): List<List<ByteArray>> {
    val grants = host.locked { host.store().statements().statements.values.filterIsInstance<Grant>() }
    val state = host.locked { AccountState.of(host.store().statementHoldings()) }
    val alone = grants
        .filter { it.person == guest.person && it.id !in state.revoked && it.collection in state.collections }
        .groupBy { it.collection }
        .filterValues { it.size == 1 }
        .values.map { it.single() }
        .sortedBy { it.id }
        .take(count)
    check(alone.size == count) { "The guest reads ${alone.size} collections by one grant alone, not $count." }
    return alone.map { grant ->
        val before = host.locked { host.store().statements().statements.keys }
        runBlocking { host.hostRemoveNow(RemovalTarget.Revoke(grant.id)) }
        host.locked {
            val store = host.store()
            store.statements().statements.values
                .filter { it.id !in before }
                .sortedBy { it.base.n }
                .map { checkNotNull(store.statementBytes(it.id)) }
        }
    }
}

/**
 * [guest] takes [statements] as an arrival takes them, [repeat] times, each in a transaction
 * rolled back: by a plain store, or by one that takes [guest]'s snapshot where [warm], which is
 * published first. The losses of one take.
 */
internal fun takeLosses(
    guest: SyncDevice,
    statements: List<ByteArray>,
    warm: Boolean,
    repeat: Int,
): Int {
    var losses = -1
    repeat(repeat) {
        val taken = guest.locked { database ->
            database.transactionWithResult {
                val store = if (warm) guest.sharedStore(guest.snapshots, this, database) else guest.store()
                rollback(guest.takeAsArrival(store, statements, guest.now).losses.size)
            }
        }
        check(losses < 0 || taken == losses)
        losses = taken
    }
    return losses
}

/** [guest]'s snapshot published at its state number: a transaction read its statements just now. */
internal fun warmSnapshotOf(guest: SyncDevice) {
    guest.locked { database ->
        database.transaction { guest.sharedStore(guest.snapshots, this, database).statements() }
    }
}
