package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.DeviceAnswers
import com.artemchep.keyguard.feature.nativeaccount.account.privatePartOf
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOfAuth
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.TEST_ENDS_PRIMITIVES
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.HeaderFacts
import com.artemchep.keyguard.feature.nativeaccount.pass.HeldHeader
import com.artemchep.keyguard.feature.nativeaccount.pass.MemoryQuestions
import com.artemchep.keyguard.feature.nativeaccount.pass.Questions
import com.artemchep.keyguard.feature.nativeaccount.pass.rebuild

/**
 * The giving side's questions over whole [holdings], with the [facts] an app keeps, each with
 * an index as the app's tables have: what a test hands `give` in place of the store. What the
 * store keeps of the item rows ([lacking], [notReceived]) is worked out here by a rebuild. Its
 * ends are made with [primitives], the fake hash by default.
 */
class MemoryGiveQuestions(
    private val holdings: Holdings,
    private val facts: Map<Id, HeaderFacts>,
    private val questions: MemoryQuestions = MemoryQuestions(holdings, facts),
    private val primitives: Primitives = TEST_ENDS_PRIMITIVES,
) : GiveQuestions,
    Questions by questions {
    private val giver by lazy { GiverState.of(questions.statements(), primitives) }

    private val headers = holdings.headers.values
    private val byChain = headers.groupBy { it.chain }
    private val byDevice = headers.groupBy { it.device }
    private val items by lazy { rebuild(holdings).items }

    override fun giverState(): GiverState = giver

    override fun links(chain: ChainId): Map<Id, Id?>? = null

    override fun namedInPrivatePart(): Map<ItemKey, Set<Id>> {
        val statements = statements()
        val holdings = statements.asHoldings
        val out = LinkedHashMap<ItemKey, MutableSet<Id>>()
        chains()
            .filter { holdings.privatePartOf(holdings.collectionOfAuth(it.auth)) != null }
            .flatMap(::chain)
            .forEach { held ->
                naming(held.header.id)
                    .filter { it.facts?.readable == true && holdings.privatePartOfHeader(it.header) == null }
                    .forEach { out.getOrPut(statements.itemOf(it.header)) { LinkedHashSet() } += held.header.id }
            }
        return out
    }

    override fun chains(): List<ChainId> = byChain.keys.toList()

    override fun countingEnds(chain: ChainId): List<Id> {
        val counting = byChain[chain].orEmpty().filter { facts[it.id]?.verdict == EntryVerdict.Counts }
        val named = counting.mapNotNullTo(HashSet()) { it.prev }
        return counting.mapNotNull { it.id.takeUnless(named::contains) }
    }

    override fun anyHeaderOf(device: Id): HeldHeader? =
        byDevice[device]?.firstOrNull()?.let { HeldHeader(it, facts[it.id]) }

    override fun lacking(): Map<ItemKey, Set<Id>> =
        items.mapValues { it.value.lacking }.filterValues { it.isNotEmpty() }

    override fun notReceived(): List<Id> = items.values
        .flatMap { it.fields.values }
        .mapNotNull { (it.shown as? Shown.NotReceived)?.entry }
        .distinct()

    override fun listing(
        blob: Id,
        size: ULong?,
    ): List<HeldHeader> = emptyList()

    companion object {
        /** The questions of [holdings], with the facts a rebuild gives, from [answers] where given. */
        fun of(
            holdings: Holdings,
            answers: DeviceAnswers = DeviceAnswers.of(holdings),
        ): MemoryGiveQuestions = MemoryGiveQuestions(holdings, factsOf(holdings, answers))

        /** The facts of every header [holdings] holds, by [answers]. */
        fun factsOf(
            holdings: Holdings,
            answers: DeviceAnswers,
        ): Map<Id, HeaderFacts> = holdings.headers.keys.associateWith { id ->
            answers.headers.verdicts[id]
                ?.let { HeaderFacts(readable = true, whole = id in answers.headers.whole, verdict = it) }
                ?: HeaderFacts.Unread
        }
    }
}
