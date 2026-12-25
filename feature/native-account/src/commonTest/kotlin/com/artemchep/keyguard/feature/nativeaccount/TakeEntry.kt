package com.artemchep.keyguard.feature.nativeaccount

import com.artemchep.keyguard.feature.nativeaccount.account.mayRead
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryAnswer
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOf
import com.artemchep.keyguard.feature.nativeaccount.chain.judgeEntry
import com.artemchep.keyguard.feature.nativeaccount.chain.judgeHeaderById
import com.artemchep.keyguard.feature.nativeaccount.keep.takesErasedPayloadAgain
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Taken

/**
 * Offers an entry to a device that holds [holdings] and answers [answers]. A device that has
 * stopped takes nothing. Of a header it holds it takes the payload, for a header whose
 * `deviceAdd` it holds and of a collection it reads; one it erased only if the entry wins a field
 * or is also there. Of a header it lacks it takes what [judgeEntry] or [judgeHeaderById] lets in,
 * with its payload; a header by id comes without one.
 */
fun takeEntry(
    holdings: Holdings,
    answers: DeviceAnswers,
    offer: EntryOffer,
): Taken<EntryAnswer> = when {
    !answers.state.isActive(holdings.device) -> Taken(EntryAnswer.Stopped, holdings)
    offer.header.id in holdings.headers -> takePayload(holdings, answers, offer)
    else -> takeHeader(holdings, answers, offer)
}

private fun takePayload(
    holdings: Holdings,
    answers: DeviceAnswers,
    offer: EntryOffer,
): Taken<EntryAnswer> {
    val header = holdings.headers.getValue(offer.header.id)
    val id = header.id
    val wanted = offer.withPayload && header.change.set.isNotEmpty() && id !in holdings.payloads &&
        (id !in holdings.erased || takesErasedPayloadAgain(header, holdings, answers.fields)) &&
        holdings.holdsStatement(header.device)
    val collection = holdings.collectionOf(header)
    return when {
        !wanted -> Taken(EntryAnswer.Have, holdings)

        !mayRead(collection, holdings, answers.state, answers.keys) -> Taken(EntryAnswer.Stopped, holdings)

        id in holdings.erased -> Taken(
            answer = EntryAnswer.Refetch,
            holdings = holdings.copy(payloads = holdings.payloads + id, erased = holdings.erased - id),
        )

        else -> Taken(EntryAnswer.Payload, holdings.copy(payloads = holdings.payloads + id))
    }
}

private fun takeHeader(
    holdings: Holdings,
    answers: DeviceAnswers,
    offer: EntryOffer,
): Taken<EntryAnswer> {
    val header = offer.header
    val answer = if (offer.byId) {
        judgeHeaderById(header, holdings, answers.state, answers.keys)
    } else {
        judgeEntry(
            header,
            holdings,
            answers.state,
            answers.keys,
            answers.headers.cutOffs,
            holdings.headers::get,
        ) { answers.headers.verdicts[it] == EntryVerdict.Counts }
    }
    if (answer != EntryAnswer.Take) return Taken(answer, holdings)
    val withPayload = offer.withPayload && !offer.byId && header.change.set.isNotEmpty()
    return Taken(
        answer = answer,
        holdings = holdings.copy(
            headers = holdings.headers + (header.id to header),
            payloads = if (withPayload) holdings.payloads + header.id else holdings.payloads,
        ),
    )
}
