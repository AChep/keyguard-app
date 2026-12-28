package com.artemchep.keyguard.feature.nativeaccount.account

import com.artemchep.keyguard.feature.nativeaccount.model.CarriesKeys
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.Create
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.model.Keybox
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke

/**
 * The keys of an account, read off the host's statements a device holds.
 *
 * @property declaredBy each key of a collection that a held `create` made, to the statements
 * that declare it.
 * @property after each such key to the removals that do not close it. Two declarations of one
 * key carry one `after`, which the key's id fixes; here it is read from the
 * declaring statement with the highest id, so that it never depends on an order.
 * @property sealedTo each key, by its hash, to the people a keybox seals it to.
 * @property closed the keys that are closed: a removal of their collection that the device
 * holds is neither in their `after` nor a statement that declares them.
 * @property held the keys the device holds: a keybox for its person seals them.
 * @property privatePart the person whose private part's key the device holds: its own
 * person, once it holds the statement that made them.
 */
class KeyState private constructor(
    internal val declaredBy: Map<CollectionKey, Set<Id>>,
    val after: Map<CollectionKey, Set<Id>>,
    val sealedTo: Map<Id, Set<Id>>,
    val closed: Set<CollectionKey>,
    val held: Set<CollectionKey>,
    val privatePart: Id?,
) {
    /** `true` if the device holds the key [key] of [collection]. */
    fun holds(
        collection: Id?,
        key: KeyRef,
    ): Boolean = when (key) {
        is KeyRef.OfCollection -> collection != null && CollectionKey(collection, key.key) in held
        is KeyRef.OfPrivatePart -> key.person == privatePart && collection == privatePart
    }

    companion object {
        /** The keys of the statements [holdings] keeps, for the collections [state] knows. */
        fun of(
            holdings: Holdings,
            state: AccountState,
        ): KeyState {
            val host = holdings.host
            val parts = holdings.statements.values
                .filterIsInstance<CarriesKeys>()
                .filter { it.by == host }
                .sortedBy { it.id }
                .map { it to it.readKeys(host) }
            val declarations = parts.flatMap { (statement, keys) ->
                keys.declarations
                    .filter { it.collection in state.created }
                    .map { Triple(CollectionKey(it.collection, it.key), statement.id, it.after) }
            }
            val declaredBy = declarations.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }
            val after = declarations.associate { it.first to it.third }
            val sealedTo = parts
                .flatMap { (_, keys) -> keys.boxes }
                .flatMap { box -> box.keys.map { it to box.person } }
                .groupBy({ it.first }, { it.second })
                .mapValues { it.value.toSet() }
            val removed = holdings.personRemovalIds()
            val revoked = holdings.revokesByCollection()
            val closed = declaredBy.keys.filterTo(mutableSetOf()) { key ->
                val closes = { id: Id -> id !in after.getValue(key) && id !in declaredBy.getValue(key) }
                removed.any(closes) || revoked[key.collection].orEmpty().any(closes)
            }
            return KeyState(
                declaredBy = declaredBy,
                after = after,
                sealedTo = sealedTo,
                closed = closed,
                held = declaredBy.keys.filterTo(mutableSetOf()) { holdings.person in sealedTo[it.key].orEmpty() },
                privatePart = holdings.person.takeIf { it in holdings.statements },
            )
        }
    }
}

/**
 * The part of a statement's keys that is read: a `create` carries one key record, its own
 * collection's first key, and the host's keybox for it; nothing else in it is read.
 */
private fun CarriesKeys.readKeys(host: Id): KeysPart {
    val first = keys.declarations.firstOrNull { it.collection == id }
    return when {
        this !is Create -> keys

        first == null -> KeysPart.Empty

        else -> KeysPart(
            declarations = listOf(first),
            boxes = keys.boxes
                .filter { it.person == host }
                .map { Keybox(it.person, it.keys intersect setOf(first.key)) },
        )
    }
}

/** The host's person removals apply to every collection. */
internal fun Holdings.personRemovalIds(): List<Id> = statements.values
    .filter { it is PersonRemove && it.by == host }
    .map { it.id }

/** Each host `revoke` applies once to each collection for which it declares a key. */
internal fun Holdings.revokesByCollection(): Map<Id, List<Id>> = buildMap<Id, MutableList<Id>> {
    for (statement in statements.values) {
        if (statement !is Revoke || statement.by != host) continue
        val collections = statement.keys.declarations.mapTo(mutableSetOf()) { it.collection }
        for (collection in collections) {
            getOrPut(collection) { mutableListOf() } += statement.id
        }
    }
}
