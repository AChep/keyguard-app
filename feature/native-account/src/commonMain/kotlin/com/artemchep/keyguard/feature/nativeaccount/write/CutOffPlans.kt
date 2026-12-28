package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.privatePartOf
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOfAuth
import com.artemchep.keyguard.feature.nativeaccount.chain.isSignedAndAllowed
import com.artemchep.keyguard.feature.nativeaccount.codec.CutOff
import com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.HeldHeader

// Like `gen.Sim.cuts` in the reference model, select from each chain a
// removal covers, every entry that is signed, allowed and whole on the signing device and that
// no such entry of the same chain names as `prev`, and earlier ones on the way back from each.

/**
 * The distances back from an end at which the app names an earlier entry too (the model's
 * `cuts`: 1, 2, 4, 8, 16 and 32). An end is at distance 0.
 */
internal val EARLIER_DISTANCES: List<Int> = listOf(1, 2, 4, 8, 16, 32)

/** Chains in the order a statement lists their cut-offs: by device, then by `auth`. */
internal val CHAIN_ORDER: Comparator<ChainId> = compareBy<ChainId>({ it.device }, { it.auth })

/**
 * One cut-off, as planned: of [chain], the [ends] it
 * names, and the [earlier] entries it names on the way back from them.
 */
data class CutOffPlan(
    val chain: ChainId,
    val ends: List<Id>,
    val earlier: List<Id>,
) {
    /** Every entry it names, sorted: what the statement carries. */
    val entries: List<Id> get() = (ends + earlier).sorted()

    internal fun toFields(): CutOff = CutOff(chain.device, chain.auth, entries)
}

/**
 * What the default names of one chain: its [ends], and each earlier entry named with them at
 * the smallest of [EARLIER_DISTANCES] it lies back from an end.
 */
internal data class ChainCut(
    val chain: ChainId,
    val ends: List<Id>,
    val earlier: Map<Id, Int>,
)

/**
 * The default cut-offs of a removal.
 *
 * @property cuts one for each covered chain that has an entry to name, by [CHAIN_ORDER].
 * @property empty the covered chains the device holds with no entry to name, by [CHAIN_ORDER]:
 * the statement lists no cut-off for them, so nothing of them is inside once it counts.
 */
internal class DefaultCutOffs(
    val cuts: List<ChainCut>,
    val empty: List<ChainId>,
)

/**
 * The default cut-offs of the chains the device of
 * [questions] holds that [covers] picks. A chain of a private part is never covered. An entry
 * is named only if the device reads it, it is whole there, its `deviceAdd` and `auth` count
 * there and it is signed and allowed by them; an entry of another chain, or one that is not
 * whole, that names it as `prev` changes nothing. A header the store has no facts for yet is
 * not named.
 */
internal fun defaultCutOffs(
    questions: GiveQuestions,
    holdings: Holdings,
    state: AccountState,
    covers: (ChainId) -> Boolean,
): DefaultCutOffs {
    val chains = questions.chains()
        .asSequence()
        .distinct()
        .filter(covers)
        .filter { holdings.privatePartOf(holdings.collectionOfAuth(it.auth)) == null }
        .sortedWith(CHAIN_ORDER)
        .toList()
    val cuts = chains.associateWith { chain -> chainCut(chain, questions, holdings, state) }
    return DefaultCutOffs(
        cuts = cuts.values.filterNotNull(),
        empty = cuts.filterValues { it == null }.keys.toList(),
    )
}

private fun chainCut(
    chain: ChainId,
    questions: GiveQuestions,
    holdings: Holdings,
    state: AccountState,
): ChainCut? {
    // Among signed entries the authority check depends only on the device and auth,
    // which are the same for the entire chain. Check it here, outside the store.
    val ends = questions.wholeEnds(chain)
    if (ends != null && ends.all { isNamed(it, chain, holdings, state) }) {
        return cutFromEnds(chain, ends.map { it.header }) { id ->
            questions.header(id)?.header?.takeIf { it.chain == chain }
        }
    }
    val held = questions.chain(chain)
    val headers = held.map { it.header }.filter { it.chain == chain }.associateBy { it.id }
    val named = held.filter { isNamed(it, chain, holdings, state) }.map { it.header }
    val prevs = named.mapNotNullTo(HashSet()) { it.prev }
    return cutFromEnds(chain, named.filter { it.id !in prevs }, headers::get)
}

private fun cutFromEnds(
    chain: ChainId,
    ends: List<EntryHeader>,
    header: (Id) -> EntryHeader?,
): ChainCut? {
    if (ends.isEmpty()) return null
    val earlier = HashMap<Id, Int>()
    for (end in ends) {
        var distance = 0
        var entry: EntryHeader? = end
        while (entry != null) {
            if (distance in EARLIER_DISTANCES) {
                // `HashMap.merge` is the JVM's: the smaller distance, in common code.
                earlier[entry.id] = minOf(earlier[entry.id] ?: distance, distance)
            }
            if (distance == EARLIER_DISTANCES.last()) break
            distance += 1
            entry = entry.prev?.let(header)
        }
    }
    return ChainCut(chain, ends.map { it.id }.sorted(), earlier)
}

/** Signature, authorization and chain checks on the signing device, by what it holds and the facts its passes kept. */
private fun isNamed(
    held: HeldHeader,
    chain: ChainId,
    holdings: Holdings,
    state: AccountState,
): Boolean {
    val facts = held.facts ?: return false
    val header = held.header
    return header.chain == chain && facts.readable && facts.whole &&
        header.device in state.counting && header.auth in state.counting &&
        isSignedAndAllowed(header, holdings)
}

/** Only redundant ancestors may be dropped. All ends, including forks, remain mandatory. */
internal data class CutLevel(val distance: Int) {
    companion object {
        val all = (listOf(0) + EARLIER_DISTANCES).map(::CutLevel)
        val Default = all.last()
    }
}

internal fun cutOffsAt(
    cuts: List<ChainCut>,
    level: CutLevel,
): Pair<List<CutOffPlan>, CutOffsLeftOut> {
    val dropped = mutableListOf<Id>()
    val plans = cuts.map { cut ->
        val earlier = cut.earlier.filterValues { it <= level.distance }.keys.sorted()
        dropped += cut.earlier.filterValues { it > level.distance }.keys
        CutOffPlan(cut.chain, cut.ends, earlier)
    }
    return plans to CutOffsLeftOut.None.copy(earlier = dropped.sorted())
}

/**
 * What a removal omits relative to the default. A smaller set of ancestor hints affects
 * discovery only. The writer preserves every chain and every end, even across pages.
 *
 * @property chains omitted chains. Always empty in plans the writer produces.
 * @property ends omitted ends. Always empty in plans the writer produces.
 * @property earlier redundant ancestor hints the writer omits to fit the size limit.
 */
data class CutOffsLeftOut(
    val chains: List<ChainId>,
    val ends: List<Id>,
    val earlier: List<Id>,
) {
    val isEmpty: Boolean get() = chains.isEmpty() && ends.isEmpty() && earlier.isEmpty()

    companion object {
        val None = CutOffsLeftOut(emptyList(), emptyList(), emptyList())
    }
}
