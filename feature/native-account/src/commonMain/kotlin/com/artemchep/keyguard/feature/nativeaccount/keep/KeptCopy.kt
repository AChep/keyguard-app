package com.artemchep.keyguard.feature.nativeaccount.keep

import com.artemchep.keyguard.feature.nativeaccount.DeviceAnswers
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOf
import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldKey
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

/**
 * A kept copy: what one device held of [collection] when it stopped reading
 * it, as it was fixed then. It never changes: it keeps its own copy of every map and set it is
 * handed, so nothing the caller changes afterwards reaches it. The app stores it by the ids of
 * its maps and sets (`nativeCopy`), and hands it back with the objects those
 * ids name.
 *
 * @property account the account it came from.
 * @property person the device's person.
 * @property device the device that fixed it: its own `deviceAdd`.
 * @property collection the collection the device stopped reading.
 * @property statements every statement the device held then, the one that stopped it included.
 * @property keptBeside the void `deviceAdd` statements it kept beside a header then.
 * @property headers the headers of the collection it held then; and, of other chains, each
 * header a cut-off of [statements] names that it held then: what the copy needs to tell, as the
 * device could, whether that cut-off is complete. No payload of those.
 * @property payloads the payloads of the collection's headers it held then, but for those of an
 * item a `purge` it held then deleted for good: those are erased when the copy is fixed.
 * @property blobs the blobs those payloads list that the device held then. Each stays until the
 * copy is discarded.
 */
class KeptCopy(
    val account: Account,
    val person: Id,
    val device: Id?,
    val collection: Id,
    statements: Map<Id, Statement>,
    keptBeside: Map<Id, Statement>,
    headers: Map<Id, EntryHeader>,
    payloads: Set<Id>,
    blobs: Set<Id>,
) {
    val statements: Map<Id, Statement> = statements.toMap()

    val keptBeside: Map<Id, Statement> = keptBeside.toMap()

    val headers: Map<Id, EntryHeader> = headers.toMap()

    val payloads: Set<Id> = payloads.toSet()

    val blobs: Set<Id> = blobs.toSet()

    /** The copy as holdings, for the rules that read them: nothing erased, nothing found void. */
    internal fun asHoldings(): Holdings = Holdings(
        account = account,
        person = person,
        device = device,
        statements = statements,
        keptBeside = keptBeside,
        headers = headers,
        payloads = payloads,
        erased = emptySet(),
        foundVoid = emptySet(),
    )

    private val parts: List<Any?> get() =
        listOf(account, person, device, collection, statements, keptBeside, headers, payloads, blobs)

    override fun equals(other: Any?): Boolean = other is KeptCopy && parts == other.parts

    override fun hashCode(): Int = parts.hashCode()

    override fun toString(): String = "KeptCopy(collection=$collection, device=$device, " +
        "${statements.size} statements, ${headers.size} headers, ${payloads.size} payloads, ${blobs.size} blobs)"
}

/**
 * A copy just fixed, see [fixCopy].
 *
 * @property copy the kept copy.
 * @property erased the payloads of items deleted for good before the device stopped, which it
 * held and which are not in [copy]: erased for it. [ErasedBytes.bytesKept]
 * are those whose bytes stay, for a copy the device fixed of the collection before, or for the
 * collection as the device reads it again by now; the bytes of [ErasedBytes.bytesGone] go.
 */
data class FixedCopy(
    val copy: KeptCopy,
    val erased: ErasedBytes,
)

/**
 * A loss: the statement [statement], which a device took, stopped it reading
 * [collections]. Each is a copy to fix, as in [fixCopy], from what the device held when it took
 * that statement: [statements], and the headers, payloads and blobs it held then.
 *
 * @property statements what the device held of the statement kind just after it took
 * [statement]: the copy's statements.
 */
data class Loss(
    val statement: Id,
    val collections: Set<Id>,
    val statements: StatementsHeld,
)

/**
 * The loss, if any, by [statement], which took a device from the statements [before] to those
 * [after]. Whatever takes statements asks this of each one it takes, where
 * it takes it: `give.takeStatements` answers its losses in order this way
 * (`StatementsTaken.losses`), and a caller that takes a single statement asks it itself. A
 * device reads a collection while it is an active device by its own state and its person has
 * access to it.
 *
 * - A guest's device stops reading a collection when the person's last counting grant on it is
 *   revoked, when the person is removed, and when the collection is deleted.
 * - A device stops reading every collection it read once it holds its own `deviceRemove` or
 *   `deviceCut`, in a private account too, a device of the host's included.
 * - An active device of the host fixes no copy: the only thing that takes a collection from
 *   the host is a `collectionDelete`, whose payloads are erased there after 30 days.
 */
fun lossBy(
    before: StatementsHeld,
    statement: Statement,
    after: StatementsHeld,
): Loss? = lossBy(
    before = before.asHoldings,
    beforeState = before.state,
    statement = statement.id,
    after = after,
)

/** [lossBy], reusing the state before the statement was taken. */
internal fun lossBy(
    before: Holdings,
    beforeState: AccountState,
    statement: Id,
    after: StatementsHeld,
): Loss? {
    val afterState = after.state
    val held = after.asHoldings
    val hostActive = held.person == held.host && afterState.isActive(held.device)
    if (hostActive) return null
    val stopped = beforeState.access.keys
        .filter { it.person == held.person }
        .map { it.collection }
        .filterTo(mutableSetOf()) { reads(beforeState, before, it) && !reads(afterState, held, it) }
    return if (stopped.isEmpty()) null else Loss(statement, stopped, after)
}

/** `true` if the device that holds [holdings], under [state], reads [collection]. */
internal fun reads(
    state: AccountState,
    holdings: Holdings,
    collection: Id,
): Boolean = state.isActive(holdings.device) && state.accessOf(holdings.person, collection) != null

/**
 * In-memory reference for fixing the copy of [collection] at [loss]. The paged writer uses the
 * same [CopyRules]. The copy holds every statement the device held then, the one that stopped it
 * included, the void `deviceAdd` statements it kept beside a header, the collection's headers,
 * the headers of other chains its cut-offs name, and the payloads of the collection's headers,
 * with the blobs they list that [blobsOf] says the device holds. The payloads of an item that a
 * `purge` held then deleted for good are not in the copy: they are erased for it
 * ([FixedCopy.erased]).
 *
 * @param holdings what the device holds now. Taking statements changes no header and no payload,
 * so its headers and payloads are those it held at the loss, as long as the app fixes the copy in
 * the transaction that took the statements, before it takes anything else; its statements say
 * whether the device reads the collection again by now (a later statement of the same batch).
 * @param earlier every copy the device fixed of [collection] before, which keeps its bytes.
 * @param blobsOf the blobs a payload the device holds lists and that the device holds too.
 */
fun fixCopy(
    loss: Loss,
    collection: Id,
    holdings: Holdings,
    earlier: Collection<KeptCopy>,
    blobsOf: (payload: Id) -> Set<Id>,
): FixedCopy {
    require(earlier.all { it.collection == collection }) { "The earlier copies are of the same collection." }
    return CopyFixing(loss, holdings).fix(collection, { id -> earlier.any { id in it.payloads } }, blobsOf)
}

/**
 * In-memory reference for fixing every collection [loss] stopped. For each, what
 * [fixCopy] answers for it, with the states of what the device held at the loss and holds now,
 * and its headers by collection, worked out once for all of them. A device that stops fixes a
 * copy of every collection it reads by one loss.
 *
 * @param heldEarlier whether a copy fixed before this loss holds the payload of the given entry.
 * @return each collection of [loss], in order, with its copy.
 */
fun fixCopies(
    loss: Loss,
    holdings: Holdings,
    heldEarlier: (payload: Id) -> Boolean,
    blobsOf: (payload: Id) -> Set<Id>,
): Map<Id, FixedCopy> {
    val fixing = CopyFixing(loss, holdings)
    return loss.collections.sorted().associateWith { collection ->
        fixing.fix(collection, heldEarlier, blobsOf)
    }
}

/** What fixing the copies of [loss] reads, worked out once: see [fixCopy]. */
private class CopyFixing(
    private val loss: Loss,
    private val holdings: Holdings,
) {
    /** Placement and purges are frozen at the loss, even if a later grant restored access. */
    private val rules = CopyRules(loss.statements)

    /** The state of what the device holds now: whether it reads a collection again by now. */
    private val stateNow = AccountState.of(holdings)

    /** The headers held at the loss, by their collection. */
    private val headersOf: Map<Id?, Map<Id, EntryHeader>> = holdings.headers.values
        .groupBy { rules.collection(it.auth) }
        .mapValues { (_, headers) -> headers.associateBy { it.id } }

    /** The headers held at the loss that a cut-off of a statement held then names. */
    private val named: Map<Id, EntryHeader> = rules.named
        .mapNotNull(holdings.headers::get)
        .associateBy { it.id }

    fun fix(
        collection: Id,
        heldEarlier: (payload: Id) -> Boolean,
        blobsOf: (payload: Id) -> Set<Id>,
    ): FixedCopy {
        require(collection in loss.collections) { "A copy is fixed of a collection its loss stopped." }
        val own = headersOf[collection].orEmpty()
        val held = own.keys.filterTo(mutableSetOf()) { it in holdings.payloads }
        val purged = held.filterTo(mutableSetOf()) { id ->
            rules.purged(collection, own.getValue(id).change.item)
        }
        val payloads = held - purged
        val copy = KeptCopy(
            account = holdings.account,
            person = holdings.person,
            device = holdings.device,
            collection = collection,
            statements = loss.statements.statements,
            keptBeside = loss.statements.keptBeside,
            headers = own + named.filterKeys { it !in own },
            payloads = payloads,
            blobs = payloads.flatMapTo(mutableSetOf(), blobsOf),
        )
        val readsNow = reads(stateNow, holdings, collection)
        return FixedCopy(copy, erasedBytes(purged) { readsNow || heldEarlier(it) })
    }
}

/**
 * One kept copy read alone, under the statements it holds and no others.
 *
 * @property items the items of its collection it holds a header of and that no `purge` it holds
 * names.
 * @property purges the `purge` statements that count in it.
 * @property current each field's current entry, of the items it shows: the winner by the field
 * rule.
 * @property verdicts the answer on each header it reads: for the
 * collection's entries, what the device answered when it fixed the copy.
 */
data class CopyReading(
    val items: Set<ItemKey>,
    val purges: Set<Id>,
    val current: Map<FieldKey, Id>,
    val verdicts: Map<Id, EntryVerdict>,
)

/** Reads [copy] in isolation under the statements it holds. */
fun readCopy(copy: KeptCopy): CopyReading {
    val holdings = copy.asHoldings()
    val answers = DeviceAnswers.of(holdings)
    val state = answers.state
    val items = copy.headers.values
        .filter { holdings.collectionOf(it) == copy.collection }
        .mapTo(mutableSetOf()) { ItemKey(copy.collection, it.change.item) }
    val current = answers.fields.fields
        .filterKeys { it.item.collection == copy.collection && it.item !in state.purged }
        .mapNotNull { (key, field) -> field.winner?.let { key to it } }
        .toMap()
    return CopyReading(
        items = items - state.purged,
        purges = state.countingOf<Purge>().mapTo(mutableSetOf()) { it.id },
        current = current,
        verdicts = answers.headers.verdicts,
    )
}
