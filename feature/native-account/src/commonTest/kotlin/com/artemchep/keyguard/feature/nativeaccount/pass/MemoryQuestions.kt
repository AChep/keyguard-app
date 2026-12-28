package com.artemchep.keyguard.feature.nativeaccount.pass

import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey

/**
 * The questions over whole [holdings], with the [facts] an app keeps for its headers, and an
 * index for each question as the app's tables have. A header [facts] has none of is one the
 * change names. It counts the headers it hands back.
 */
class MemoryQuestions(
    private val holdings: Holdings,
    private val facts: Map<Id, HeaderFacts>,
) : Questions {
    private val statements = StatementsHeld.of(holdings)
    private val headers = holdings.headers.values
    private val byPrev = headers.filter { it.prev != null }.groupBy { it.prev }
    private val byReplaces = headers
        .flatMap { header -> header.change.replaces.map { it to header } }
        .groupBy({ it.first }, { it.second })
    private val byChain = headers.groupBy { it.chain }
    private val byItem = headers.groupBy(statements::itemOf)

    /** How many headers the questions handed back. */
    var headersRead = 0
        private set

    override fun statements(): StatementsHeld = statements

    override fun header(id: Id): HeldHeader? = holdings.headers[id]?.let { hand(listOf(it)).single() }

    override fun following(id: Id): List<HeldHeader> = hand(byPrev[id].orEmpty())

    override fun naming(id: Id): List<HeldHeader> = hand(byReplaces[id].orEmpty())

    override fun chain(chain: ChainId): List<HeldHeader> = hand(byChain[chain].orEmpty())

    override fun item(item: ItemKey): List<HeldHeader> = hand(byItem[item].orEmpty())

    override fun payload(entry: Id): PayloadState = when (entry) {
        in holdings.payloads -> PayloadState.Held
        in holdings.erased -> PayloadState.Erased
        else -> PayloadState.Absent
    }

    private fun hand(headers: List<EntryHeader>): List<HeldHeader> {
        headersRead += headers.size
        return headers.map { HeldHeader(it, facts[it.id]) }
    }
}
