package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.account.AccessLevel
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.body.Utf8Order
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.item.Field
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.pass.Questions
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.pass.resolveFields

/** Where a change is written. */
sealed interface WritePlace {
    /**
     * A collection, named by its `create`. A host's device writes under the `create`, a
     * guest's under a live grant of edit to its person: [grant], where the caller names one,
     * else the one with the smallest id. Each grant starts its own chain.
     */
    data class Collection(
        val collection: Id,
        val grant: Id? = null,
    ) : WritePlace

    /** The private part of the device's own person. */
    data object PrivatePart : WritePlace
}

/**
 * A change a user saved to one item at one place: the paths it sets and the paths it
 * deletes, each once, and its writer's clock.
 */
data class ChangeRequest(
    val place: WritePlace,
    val item: Id,
    val time: ULong,
    val set: List<FieldPath>,
    val deleted: List<FieldPath>,
)

/** Why a device writes nothing. */
enum class WriteRefusal {
    /** It holds no `deviceAdd` of its own yet. */
    NotEnrolled,

    /** It has stopped: it is not an active device by its own state. */
    Stopped,

    /**
     * The account's minimum version is above what this build implements:
     * it writes nothing, and shows what it holds read-only. The app shows "update the app".
     */
    BelowMinimum,

    /**
     * Of a collection: it does not exist by the device's state, or its person has no edit
     * there, or the grant named is not a live grant of edit to them. Of a private part: the
     * device is not one of that person's.
     */
    NoEdit,

    /**
     * It holds no key of the collection that is open by its own state: the collection shows
     * read-only, and nothing is queued. A private part's key is held by every active device
     * of its person.
     */
    NoKey,

    /** The change sets and deletes nothing. */
    Empty,

    /** A path is named twice: given twice, or both set and deleted. */
    PathTwice,

    /** This item may have a different winner when all cut pages arrive. */
    PendingCut,
}

/**
 * One path of a planned change, and what a change to it names.
 *
 * @property deletes the change deletes the path; otherwise it sets it.
 * @property names the entries it names in `replaces` for this path: the winner first, then the
 * others by id. Splitting names the winner first.
 */
data class PlannedPath(
    val path: FieldPath,
    val deletes: Boolean,
    val names: List<Id>,
)

/**
 * A change as the device will write it, before bytes.
 *
 * @property account the account, `acct`.
 * @property device the writing device, `dev`.
 * @property deviceSignKey its public signing key, from its `deviceAdd`: finishing checks the
 * signature of every entry against it. Null where that `deviceAdd` was not read from bytes.
 * @property auth what lets it write: the `create`, a `grant` of edit, or for a private part
 * the statement that made its person.
 * @property collection the item's collection: the `create`, or the person for a private part.
 * @property key the key it writes under.
 * @property keyAfter that key's `after`, for a key of a collection: its id is worked out from
 * it, which finishing checks the secret it is handed against. Empty for a private part.
 * @property prev the last entry this device wrote of the chain, as the device recorded it.
 * @property paths every path it sets or deletes, sorted by its text as UTF-8, so that the
 * paths of `set` and the values of the payload have one order whatever order the caller gave.
 */
data class PlannedChange(
    val account: Id,
    val device: Id,
    val deviceSignKey: PublicBytes?,
    val auth: Id,
    val collection: Id,
    val key: KeyRef,
    val keyAfter: Set<Id>,
    val prev: Id?,
    val item: Id,
    val time: ULong,
    val paths: List<PlannedPath>,
) {
    /** The chain it is written in. */
    val chain: ChainId get() = ChainId(device, auth)

    /** Everything it names in `replaces`, for all its paths. */
    val replaces: Set<Id> get() = paths.flatMapTo(mutableSetOf()) { it.names }
}

/** What the plan of a change gives: the change as it will be written, or why nothing is. */
sealed interface WritePlan {
    data class Planned(val change: PlannedChange) : WritePlan

    data class Refused(val reason: WriteRefusal) : WritePlan
}

/**
 * Plans [request] on a device whose statements and headers [questions] answer, inside the
 * caller's transaction, reading the item through [resolveFields]. [lastWritten] gives the last
 * entry this device wrote of a chain: a fact the device recorded, which is never read off the
 * chain. See the other [planChange] for the rules.
 */
fun planChange(
    questions: Questions,
    request: ChangeRequest,
    lastWritten: (ChainId) -> Id?,
): WritePlan = planChange(
    statements = questions.statements(),
    request = request,
    fieldsOf = { item -> resolveFields(questions, item) },
    lastWritten = lastWritten,
)

/**
 * Plans [request] by what a device holds: [statements], and [fieldsOf], the fields of an item
 * as the device answers them by the field rule:
 *
 * - a device that has stopped writes nothing, nor one whose build is below the
 *   account's minimum version;
 * - in a collection it writes under the `create` if its person is the host, else under a live
 *   grant of edit to its person, if the collection exists and its person has edit there, by
 *   its own state; under the key with the smallest id of the collection's keys it holds that
 *   are open by its own state;
 * - in its person's private part it writes if it is an active device of that person, which
 *   holds the statement that made the person and so the part's one key;
 * - for each path it names in `replaces` what a change to that path names: the winner, what
 *   is also there, and of the entries it cannot tell yet those no other entry for the path
 *   has seen;
 * - `prev` is what [lastWritten] gives for the chain.
 *
 * A refusal is a value: [WritePlan.Refused] with its reason.
 */
fun planChange(
    statements: StatementsHeld,
    request: ChangeRequest,
    fieldsOf: (ItemKey) -> Map<FieldPath, Field>,
    lastWritten: (ChainId) -> Id?,
): WritePlan {
    val state = statements.state
    val device = statements.device
    val paths = request.set + request.deleted
    val target = when {
        device == null -> Target.Refused(WriteRefusal.NotEnrolled)

        !state.isActive(device) -> Target.Refused(WriteRefusal.Stopped)

        state.belowMinimum -> Target.Refused(WriteRefusal.BelowMinimum)

        paths.isEmpty() -> Target.Refused(WriteRefusal.Empty)

        paths.toSet().size != paths.size -> Target.Refused(WriteRefusal.PathTwice)

        else -> when (val place = request.place) {
            is WritePlace.Collection -> collectionTarget(statements, state, device, place)
            WritePlace.PrivatePart -> privatePartTarget(statements, state, device)
        }
    }
    return when (target) {
        is Target.Refused -> WritePlan.Refused(target.reason)

        is Target.Place -> {
            val fields = fieldsOf(ItemKey(target.collection, request.item))
            if (fields.values.any { it.pendingCut }) {
                WritePlan.Refused(WriteRefusal.PendingCut)
            } else {
                WritePlan.Planned(target.change(statements, request, fields, lastWritten))
            }
        }
    }
}

/** What [field] names: the winner first, then the others it names by id. */
private fun namesOf(field: Field): List<Id> {
    val winner = field.winner
    return listOfNotNull(winner) + (field.names - setOfNotNull(winner)).sorted()
}

/** Where a change goes, or why it goes nowhere. */
private sealed interface Target {
    class Place(
        val device: Id,
        val auth: Id,
        val collection: Id,
        val key: KeyRef,
        val keyAfter: Set<Id>,
    ) : Target {
        /** [request] written here: its paths sorted, each with what a change to it names in [fields]. */
        fun change(
            statements: StatementsHeld,
            request: ChangeRequest,
            fields: Map<FieldPath, Field>,
            lastWritten: (ChainId) -> Id?,
        ): PlannedChange {
            val deleted = request.deleted.toSet()
            val paths = (request.set + request.deleted).sortedWith(compareBy(Utf8Order) { it.value })
            return PlannedChange(
                account = statements.account.host,
                device = device,
                deviceSignKey = (statements.statements[device] as? DeviceAdd)?.signKey,
                auth = auth,
                collection = collection,
                key = key,
                keyAfter = keyAfter,
                prev = lastWritten(ChainId(device, auth)),
                item = request.item,
                time = request.time,
                paths = paths.map { path ->
                    PlannedPath(path, deletes = path in deleted, names = fields[path]?.let(::namesOf).orEmpty())
                },
            )
        }
    }

    class Refused(val reason: WriteRefusal) : Target
}

private fun collectionTarget(
    statements: StatementsHeld,
    state: AccountState,
    device: Id,
    place: WritePlace.Collection,
): Target {
    val person = statements.person
    val collection = place.collection
    val access = state.accessOf(person, collection)
    val auth = when {
        access == null || access < AccessLevel.Edit -> null

        person == statements.account.host -> collection.takeIf { place.grant == null }

        else -> liveEditGrants(state, person, collection).let { grants ->
            if (place.grant == null) grants.minOrNull() else place.grant.takeIf { it in grants }
        }
    }
    val keys = statements.keys
    val key = keys.held
        .filter { it.collection == collection && it !in keys.closed }
        .minByOrNull { it.key }
    return when {
        auth == null -> Target.Refused(WriteRefusal.NoEdit)
        key == null -> Target.Refused(WriteRefusal.NoKey)
        else -> Target.Place(device, auth, collection, KeyRef.OfCollection(key.key), keys.after[key].orEmpty())
    }
}

/** The grants of edit of [collection] to [person] that count and that no `revoke` names. */
private fun liveEditGrants(
    state: AccountState,
    person: Id,
    collection: Id,
): Set<Id> = state.countingOf<Grant>()
    .filter { it.person == person && it.collection == collection && it.level == GrantLevel.Edit }
    .filter { it.id !in state.revoked }
    .mapTo(mutableSetOf()) { it.id }

private fun privatePartTarget(
    statements: StatementsHeld,
    state: AccountState,
    device: Id,
): Target {
    val person = statements.person
    return if (state.isActiveDeviceOf(device, person)) {
        Target.Place(device, person, person, KeyRef.OfPrivatePart(person), emptySet())
    } else {
        Target.Refused(WriteRefusal.NoEdit)
    }
}
