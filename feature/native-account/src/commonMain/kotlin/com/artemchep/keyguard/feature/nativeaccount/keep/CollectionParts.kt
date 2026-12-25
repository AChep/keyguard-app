package com.artemchep.keyguard.feature.nativeaccount.keep

import com.artemchep.keyguard.feature.nativeaccount.account.privatePartOf
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOfAuth
import com.artemchep.keyguard.feature.nativeaccount.model.CarriesCutOffs
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

/**
 * Headers, payloads and blobs, by their ids.
 *
 * @property headers the headers.
 * @property payloads the payloads, of those headers.
 * @property blobs the blobs, that those payloads list.
 */
data class CollectionParts(
    val headers: Set<Id>,
    val payloads: Set<Id>,
    val blobs: Set<Id>,
) {
    companion object {
        val None = CollectionParts(emptySet(), emptySet(), emptySet())
    }
}

/**
 * What discarding [copies], every kept copy a device fixed of one collection, frees: the
 * headers, payloads and blobs of the copies that nothing else of the device uses. The statements
 * stay. Nothing is freed that
 *
 * - the device uses as it reads now ([holdings]): of a collection it reads, this one or another,
 *   of a private part, or of no collection it can tell; with the blobs [blobsOf] says those
 *   payloads list;
 * - a statement the device holds names, in a cut-off: a header whose id a cut-off names stays,
 *   whatever it is of, for the cut-off to be told complete;
 * - one of [others], every other kept copy the device keeps, holds.
 *
 * @param holdings what the device holds now.
 * @param blobsOf the blobs a payload the device holds lists and that the device holds too.
 */
fun discard(
    copies: Collection<KeptCopy>,
    holdings: Holdings,
    others: Collection<KeptCopy>,
    blobsOf: (payload: Id) -> Set<Id>,
): CollectionParts {
    require(copies.map { it.collection }.distinct().size <= 1) { "The copies discarded are of one collection." }
    val discarded = copies.toSet()
    val kept = others.filter { it !in discarded }
    val inUse = inUse(holdings, blobsOf)
    return CollectionParts(
        headers = copies.flatMapTo(mutableSetOf()) { it.headers.keys } - inUse.headers -
            kept.flatMapTo(mutableSetOf()) { it.headers.keys },
        payloads = copies.flatMapTo(mutableSetOf()) { it.payloads } - inUse.payloads -
            kept.flatMapTo(mutableSetOf()) { it.payloads },
        blobs = blobsKept(copies) - inUse.blobs - blobsKept(kept),
    )
}

/**
 * What the device that holds [holdings] uses now, apart from its kept copies: every header it
 * holds but those of a collection it does not read, which are its copies', with the payloads of
 * them it holds and the blobs they list ([blobsOf]); and every header a cut-off of a statement it
 * holds names, without its payload.
 */
private fun inUse(
    holdings: Holdings,
    blobsOf: (payload: Id) -> Set<Id>,
): CollectionParts {
    val rules = CopyRules(StatementsHeld.of(holdings))
    val read = holdings.headers.values
        .filter { rules.inUse(it.auth) }
        .mapTo(mutableSetOf()) { it.id }
    val payloads = holdings.payloads.filterTo(mutableSetOf()) { it in read }
    return CollectionParts(read + rules.named, payloads, payloads.flatMapTo(mutableSetOf(), blobsOf))
}

/** Placement and retention from one snapshot of statements, independent of cached entry facts. */
class CopyRules(statements: StatementsHeld) {
    private val holdings = statements.asHoldings
    private val state = statements.state
    val named: Set<Id> = state.countingOf<CarriesCutOffs>()
        .flatMapTo(mutableSetOf()) { removal -> removal.cuts.values.flatten().flatten() }

    fun collection(auth: Id): Id? = holdings.collectionOfAuth(auth)

    fun reads(collection: Id): Boolean = reads(state, holdings, collection)

    fun purged(
        collection: Id,
        item: Id,
    ): Boolean = ItemKey(collection, item) in state.purged

    fun inUse(auth: Id): Boolean {
        val collection = collection(auth)
        return collection == null || holdings.privatePartOf(collection) != null || reads(collection)
    }
}
