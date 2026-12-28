package com.artemchep.keyguard.provider.nativeaccount.host

import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyDeclaration
import com.artemchep.keyguard.feature.nativeaccount.model.Keybox
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.model.StatementBase
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.HostStatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.PlannedKey
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalPlan
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.nativeaccount.write.statementBasis

/**
 * What a device holds once it takes a statement that is planned and not signed yet.
 *
 * @property id of the statement that stands in for it, an id no statement has.
 * @property held the statements, the one that stands in among them.
 * @property withSecret the keys whose secrets the device stores then, those it declares among them.
 */
internal class NativeStandIn(
    val id: Id,
    val held: StatementsHeld,
    val withSecret: Set<CollectionKey>,
)

/**
 * What the device holds once a removal of [plan] is taken, planned from [held] where it stores
 * the secrets of [withSecret]. The removal's new keys stand in with ids no key has, held and
 * stored as the command stores them; its cut-offs, `last` and keyboxes are the plan's. The ids
 * are of what the plan removes, so that two removals of one collection stand in side by side.
 */
internal fun removalStandIn(
    held: StatementsHeld,
    withSecret: Set<CollectionKey>,
    plan: RemovalPlan,
    crypto: NativeAccountCrypto,
): NativeStandIn {
    val removed = when (val target = plan.target) {
        is RemovalTarget.Revoke -> target.grant
        is RemovalTarget.PersonRemove -> target.person
        is RemovalTarget.DeviceCut -> target.device
    }
    val keyOf = { collection: Id -> standInId(crypto, STAND_IN_KEY, removed, collection) }
    val keys = KeysPart(
        declarations = plan.keys.newKeys.map { record ->
            KeyDeclaration(record.collection, keyOf(record.collection), plan.keys.afterOf(record.collection))
        },
        boxes = plan.keys.boxes.map { box ->
            val ids = box.keys.mapTo(HashSet()) { key ->
                when (key) {
                    is PlannedKey.New -> keyOf(key.collection)
                    is PlannedKey.Held -> key.key.key
                }
            }
            Keybox(box.person, ids)
        },
    )
    // The first page consumes one tip. Each later page and the decision name only its predecessor.
    val base = standInBase(held, standInId(crypto, STAND_IN_REMOVAL, removed), plan.pages.size)
    val cuts = plan.cuts.associate { it.chain to listOf(it.entries.toSet()) }
    val removal: Statement = when (val target = plan.target) {
        is RemovalTarget.Revoke -> Revoke(base, target.grant, cuts, keys)
        is RemovalTarget.PersonRemove -> PersonRemove(base, target.person, plan.last.toSet(), cuts, keys)
        is RemovalTarget.DeviceCut -> DeviceCut(base, target.device, cuts)
    }
    val newKeys = plan.keys.newKeys.map { CollectionKey(it.collection, keyOf(it.collection)) }
    return NativeStandIn(removal.id, held.with(removal), withSecret + newKeys)
}

/**
 * What the device holds once a `grant` of [level] on [collection] to [person] is taken, signed
 * from [held] where it stores the secrets of [withSecret]: with one keybox, of the keys [hosts]
 * seals then ([HostStatementWriter.grantKeys]).
 */
@Suppress("LongParameterList") // Who signs, what is held, and what is granted to whom.
internal fun grantStandIn(
    hosts: HostStatementWriter,
    held: StatementsHeld,
    withSecret: Set<CollectionKey>,
    collection: Id,
    person: Id,
    level: GrantLevel,
    crypto: NativeAccountCrypto,
): NativeStandIn {
    val sealed = hosts.grantKeys(held, collection, person, level, withSecret)
    val boxes = if (sealed.isEmpty()) emptyList() else listOf(Keybox(person, sealed.mapTo(HashSet()) { it.key }))
    val grant = Grant(
        base = standInBase(held, standInId(crypto, STAND_IN_GRANT, collection, person)),
        collection = collection,
        person = person,
        level = level,
        keys = KeysPart(emptyList(), boxes),
    )
    return NativeStandIn(grant.id, held.with(grant), withSecret)
}

/**
 * [held] as it will be once the `deviceRemove` of [device] with `lost` that a lost report signs
 * first is taken: with a statement that stands in for it, signed by the device's person with the
 * basis that statement will have, under an id no statement has. A removal planned from it is
 * planned as it will be once that `deviceRemove` is signed, its number one higher.
 */
internal fun withLostReport(
    held: StatementsHeld,
    device: Id,
    crypto: NativeAccountCrypto,
): StatementsHeld {
    val removal = DeviceRemove(standInBase(held, standInId(crypto, STAND_IN_LOST, device)), device, lost = true)
    return held.with(removal)
}

/** [this] with [statement] beside what is held. */
private fun StatementsHeld.with(statement: Statement): StatementsHeld =
    copy(statements = statements + (statement.id to statement))

/** The fields a statement the person of [held] signs now carries, under [id]. */
private fun standInBase(
    held: StatementsHeld,
    id: Id,
    pages: Int = 0,
): StatementBase {
    val basis = statementBasis(held)
    val prev = if (pages == 0) basis.prev else basis.prev.take(1)
    return StatementBase(id, basis.by, basis.n + pages.toULong(), prev.toSet(), personSigned = true)
}

/** An id of 32 bytes no object has but by a collision of SHA-256: of [label], and of each of [of]. */
private fun standInId(
    crypto: NativeAccountCrypto,
    label: String,
    vararg of: Id,
): Id = Id.of(crypto.sha256(of.fold(label.encodeToByteArray()) { bytes, id -> bytes + id.toByteArray() }))

private const val STAND_IN_KEY = "keyguard: the new key a removal not signed yet declares"
private const val STAND_IN_REMOVAL = "keyguard: a removal not signed yet"
private const val STAND_IN_GRANT = "keyguard: a grant not signed yet"
private const val STAND_IN_LOST = "keyguard: the deviceRemove of a lost report not signed yet"

/** [this] statements as holdings with no header and no payload: what the state is read from. */
internal fun StatementsHeld.holdings() = Holdings(
    account = account,
    person = person,
    device = device,
    statements = statements,
    keptBeside = keptBeside,
    headers = emptyMap(),
    payloads = emptySet(),
    erased = emptySet(),
    foundVoid = foundVoid,
)
