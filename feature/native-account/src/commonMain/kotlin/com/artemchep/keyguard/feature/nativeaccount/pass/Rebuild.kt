package com.artemchep.keyguard.feature.nativeaccount.pass

import com.artemchep.keyguard.feature.nativeaccount.DeviceAnswers
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.chain.HeaderVerdicts
import com.artemchep.keyguard.feature.nativeaccount.item.HeldItem
import com.artemchep.keyguard.feature.nativeaccount.item.ItemFields
import com.artemchep.keyguard.feature.nativeaccount.item.heldItems
import com.artemchep.keyguard.feature.nativeaccount.item.shown
import com.artemchep.keyguard.feature.nativeaccount.keep.ErasingRules
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id

/**
 * The outcome for everything a device holds, judged from nothing by [DeviceAnswers.of]: the
 * facts of every header and the answer of every item (the whole answer is the definition).
 * The caller runs it after any change that [PassChange] cannot say, and after a change to
 * the build's rules or row mapping.
 */
fun rebuild(holdings: Holdings): Outcome {
    val answers = DeviceAnswers.of(holdings)
    val verdicts = answers.headers
    val answering = ItemAnswering(answers.state, ErasingRules(holdings, answers.state, verdicts.cutOffs))
    return Outcome(
        headers = holdings.headers.keys.associateWith { factsOf(it, verdicts) },
        items = heldItems(holdings, verdicts, answers.fields).mapValues { answering.answer(it.value) },
    )
}

private fun factsOf(
    id: Id,
    verdicts: HeaderVerdicts,
): HeaderFacts = verdicts.verdicts[id]
    ?.let { HeaderFacts(readable = true, whole = id in verdicts.whole, verdict = it) }
    ?: HeaderFacts.Unread

/** An item's answer from the item as the device holds it: its fields, what they show, what is due. */
internal class ItemAnswering(
    private val state: AccountState,
    private val erasing: ErasingRules,
) {
    fun answer(item: HeldItem): ItemAnswer {
        val purged = item.key in state.purged
        return ItemAnswer(
            fields = item.fields.answers(purged, item.payloads::contains),
            lacking = item.fields.lacking,
            payloads = erasing.rows(item),
        )
    }
}

internal fun ItemFields.answers(
    purged: Boolean,
    holdsPayload: (Id) -> Boolean,
): Map<FieldPath, FieldAnswer> = fields.mapValues { (path, field) ->
    FieldAnswer(field, shown(path, winningHeader(path), purged, holdsPayload))
}
