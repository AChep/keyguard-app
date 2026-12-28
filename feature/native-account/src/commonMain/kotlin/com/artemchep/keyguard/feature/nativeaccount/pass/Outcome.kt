package com.artemchep.keyguard.feature.nativeaccount.pass

import com.artemchep.keyguard.feature.nativeaccount.item.Field
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.keep.ErasingRow
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey

/**
 * What happened since the facts the app keeps were last right, of the kinds a pass handles.
 *
 * Nothing else that can change an answer is a change a pass handles: a statement taken or
 * dropped, a statement moved to those kept beside a header, a header that went (which only a
 * restore or a modified store does). After any of those the caller runs [rebuild].
 *
 * @property headers the headers that arrived.
 * @property payloads the payloads that arrived, also one taken again after it was erased.
 * @property erased the payloads that were erased.
 */
data class PassChange(
    val headers: Set<Id> = emptySet(),
    val payloads: Set<Id> = emptySet(),
    val erased: Set<Id> = emptySet(),
) {
    companion object {
        val None = PassChange()
    }
}

/**
 * What a pass or a rebuild tells the app to write. A pass gives what a
 * rebuild of the same holdings gives, for what it lists.
 *
 * @property headers the facts of each header whose facts changed; of every header, for a
 * rebuild.
 * @property items the answer of each item whose answer may have changed; of every item of a
 * held header, for a rebuild. An item listed with its answer unchanged is written again.
 */
data class Outcome(
    val headers: Map<Id, HeaderFacts>,
    val items: Map<ItemKey, ItemAnswer>,
)

/** The fields of one item, with their winners, conflicts and what they show. */
sealed interface FieldAnswers {
    val fields: Map<FieldPath, FieldAnswer>
}

/**
 * What a device answers for one item.
 *
 * @property fields every field some header of the item that the device reads sets or deletes,
 * by its path, and none where a `purge` names the item.
 * @property lacking what the item's readable headers name in `replaces` and the device does
 * not read: what it asks for.
 * @property payloads each payload of the item the device holds, to the applicable erasure
 * rules: due when there is one. When it turns due, the app records since when, see
 * [com.artemchep.keyguard.feature.nativeaccount.keep.decideByClock].
 */
data class ItemAnswer(
    override val fields: Map<FieldPath, FieldAnswer>,
    val lacking: Set<Id>,
    val payloads: Map<Id, Set<ErasingRow>>,
) : FieldAnswers

/**
 * One field of an item.
 *
 * @property field its winner, what is also there, and what a change to it names.
 * @property shown what it shows.
 */
data class FieldAnswer(
    val field: Field,
    val shown: Shown,
)
