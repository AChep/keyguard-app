package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.KeyState
import com.artemchep.keyguard.feature.nativeaccount.account.revokesByCollection
import com.artemchep.keyguard.feature.nativeaccount.codec.KEY_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.KeyRecord
import com.artemchep.keyguard.feature.nativeaccount.codec.KeyboxFields
import com.artemchep.keyguard.feature.nativeaccount.codec.KeysFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SEAL_OVERHEAD
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.model.StatementBase
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

// The keys a host statement declares and seals, worked out from what the
// signing device holds, before any secret is drawn or asked for. The model's honest device does
// the same in `gen.Sim.keyparts` and `keycare`.

/** A key a host statement seals, as planned: one it declares now, or one the device holds already. */
sealed interface PlannedKey {
    /** The new key the statement declares for [collection]: its id is known once its secret is drawn. */
    data class New(val collection: Id) : PlannedKey

    /** A key the device holds, of its collection. */
    data class Held(val key: CollectionKey) : PlannedKey
}

internal val PlannedKey.collectionId: Id
    get() = when (this) {
        is PlannedKey.New -> collection
        is PlannedKey.Held -> key.collection
    }

/**
 * A new key, as planned: its [collection], and the removals of that
 * collection its record names in its own `after`, the host's `revoke` statements that declare
 * a key for it. The statement's `after` ([KeysPlan.after]) holds the rest.
 */
data class NewKeyPlan(
    val collection: Id,
    val after: List<Id>,
)

/** A keybox, as planned: the [keys] it seals to [person]. */
data class KeyboxPlan(
    val person: Id,
    val keys: List<PlannedKey>,
)

/**
 * The keys part of a host statement, as planned, with
 * no secret in it.
 *
 * @property after the statement's `after`: every host `personRemove` the device holds, each
 * once, sorted; empty where the statement declares no key.
 * @property newKeys the keys it declares, one per collection, sorted by collection.
 * @property boxes the keyboxes, one per person, sorted by person.
 */
data class KeysPlan(
    val after: List<Id>,
    val newKeys: List<NewKeyPlan>,
    val boxes: List<KeyboxPlan>,
) {
    /** `true` if it declares and seals nothing: the keys part is left out of the statement. */
    val isEmpty: Boolean get() = newKeys.isEmpty() && boxes.isEmpty()

    /** Every removal the new key of [collection] follows: the statement's `after` and its record's own. */
    fun afterOf(collection: Id): Set<Id> = after.toSet() + newKeys.single { it.collection == collection }.after

    companion object {
        val None = KeysPlan(emptyList(), emptyList(), emptyList())
    }
}

/**
 * The sealing rule: the keys of [collection] that the device of
 * [statements] may seal to [person] now. Every key of the collection that it holds, closed or
 * open, whose every `after` removal it holds, and that no statement it holds seals to that
 * person yet; sorted by key. Whether the person has access once the statement counts is the
 * caller's to ask.
 */
fun sealableKeys(
    statements: StatementsHeld,
    keys: KeyState,
    collection: Id,
    person: Id,
): List<CollectionKey> = keys.held
    .filter { it.collection == collection }
    .filter { key -> keys.after[key].orEmpty().all { it in statements.statements } }
    .filter { person !in keys.sealedTo[it.key].orEmpty() }
    .sortedBy { it.key }

/**
 * What a `rekey` of the device of [statements] would carry, with nothing left out for size,
 * where the caller has the secrets of [withSecret] and of no other key: the device holds a
 * key only where it has its secret. So: a new key for each collection that exists and of
 * which it holds no open key, sealed to the host and everyone with access; and, to each
 * person with access, every key of the collection that it may seal to them by [sealableKeys]
 * and whose secret it has. Empty where there is nothing to do. No secret is asked for here.
 */
fun planRekey(
    statements: StatementsHeld,
    withSecret: Set<CollectionKey>,
): KeysPlan {
    val state = statements.state
    val keys = statements.keys
    val host = statements.account.host
    val fresh = mutableListOf<Id>()
    val boxes = mutableMapOf<Id, MutableList<PlannedKey>>()
    for (collection in state.collections.sorted()) {
        val held = keys.held.filter { it.collection == collection && it in withSecret }
        val readers = readersOf(state, collection)
        if (held.all { it in keys.closed }) {
            fresh += collection
            (readers + host).distinct().forEach { boxes.getOrPut(it) { mutableListOf() } += PlannedKey.New(collection) }
        }
        for (reader in readers) {
            val missing = sealableKeys(statements, keys, collection, reader).filter { it in withSecret }
            if (missing.isNotEmpty()) boxes.getOrPut(reader) { mutableListOf() } += missing.map(PlannedKey::Held)
        }
    }
    return keysPlan(statements, fresh, boxes)
}

/**
 * `true` exactly where a `rekey` signed now would carry something: the device of [statements]
 * is an active device of a shareable account's host ([hostKindRefusal]), and the plan of the
 * keys whose secrets the caller has, [withSecret], is not empty ([planRekey]). The question the
 * app asks, with no key, before it asks for the app password.
 */
fun isRekeyNeeded(
    statements: StatementsHeld,
    withSecret: Set<CollectionKey>,
): Boolean = hostKindRefusal(statements, inPrivate = false) == null && !planRekey(statements, withSecret).isEmpty

/** The people with access to [collection] by [state], the host among them, sorted. */
internal fun readersOf(
    state: AccountState,
    collection: Id,
): List<Id> = state.access.keys.filter { it.collection == collection }.map { it.person }.sorted()

/**
 * A keys part that declares a new key for each of [fresh] and seals [boxes]: every new key's
 * `after` is every removal of its collection the device holds, the
 * `personRemove` statements once in the statement's `after` ([createAfter]) and each
 * collection's `revoke` statements in its record. A box with no key is left out.
 */
internal fun keysPlan(
    statements: StatementsHeld,
    fresh: Collection<Id>,
    boxes: Map<Id, List<PlannedKey>>,
): KeysPlan {
    val revokes = if (fresh.isEmpty()) emptyMap() else statements.asHoldings.revokesByCollection()
    val newKeys = fresh.distinct().sorted().map { NewKeyPlan(it, revokes[it].orEmpty().sorted()) }
    return KeysPlan(
        after = if (newKeys.isEmpty()) emptyList() else createAfter(statements),
        newKeys = newKeys,
        boxes = boxes
            .filterValues { it.isNotEmpty() }
            .toList()
            .sortedBy { it.first }
            .map { (person, keys) -> KeyboxPlan(person, keys.distinct().sortedWith(PLANNED_KEY_ORDER)) },
    )
}

/** New keys by collection first, then held keys by collection and key. */
private val PLANNED_KEY_ORDER: Comparator<PlannedKey> = compareBy<PlannedKey>(
    { if (it is PlannedKey.New) 0 else 1 },
    PlannedKey::collectionId,
    { (it as? PlannedKey.Held)?.key?.key },
)

/**
 * The keys part [plan] gives with stand-ins of the real lengths for what is drawn at signing:
 * a commitment and a new key's id are 32 bytes, a sealed box is its secrets and the seal's
 * 1,616 bytes. Its encoding has the length of the real one, so a
 * plan is sized before any secret exists.
 */
internal fun KeysPlan.standIn(): KeysFields {
    if (isEmpty) return KeysFields.None
    return KeysFields(
        after = after,
        new = newKeys.map { KeyRecord(it.collection, PublicBytes(ByteArray(KEY_SIZE)), it.after) },
        boxes = boxes.map { box ->
            KeyboxFields(
                person = box.person,
                holds = box.keys.map { key ->
                    when (key) {
                        is PlannedKey.New -> STAND_IN_KEY_ID
                        is PlannedKey.Held -> key.key.key
                    }
                },
                sealed = PublicBytes(ByteArray(SEAL_OVERHEAD + KEY_SIZE * box.keys.size)),
            )
        },
    )
}

private val STAND_IN_KEY_ID = Id.of(ByteArray(KEY_SIZE))

/**
 * The state the device of [statements] would read once [statement] of the host counts beside
 * what it holds: what "with access once it counts" is read from.
 */
internal fun stateWith(
    statements: StatementsHeld,
    statement: (StatementBase) -> Statement,
): AccountState {
    val host = statements.account.host
    val made = statement(StatementBase(STAND_IN_STATEMENT, host, n = 0uL, prev = emptySet(), personSigned = true))
    return AccountState.of(statements.asHoldings.copy(statements = statements.statements + (made.id to made)))
}

/** An id no statement has: 33 bytes, where every id of the format has 32. */
private val STAND_IN_STATEMENT = Id.of(ByteArray(KEY_SIZE + 1) { -1 })
