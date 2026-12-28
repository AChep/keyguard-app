package com.artemchep.keyguard.feature.nativeaccount.item

import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.chain.HeaderVerdicts
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOf
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey

/**
 * One item as a device holds it: what its answer and erasing read.
 *
 * @property key the item.
 * @property headers every header of the item the device holds, whether it reads it or not.
 * @property verdicts the verdict on each of those headers the device reads.
 * @property fields the item by the field rule.
 * @property payloads the entries of the item whose payload the device holds.
 */
class HeldItem(
    val key: ItemKey,
    val headers: Map<Id, EntryHeader>,
    val verdicts: Map<Id, EntryVerdict>,
    val fields: ItemFields,
    val payloads: Set<Id>,
)

/** Every item of a header [holdings] holds, with its [verdicts] and [fields]. */
fun heldItems(
    holdings: Holdings,
    verdicts: HeaderVerdicts,
    fields: Fields,
): Map<ItemKey, HeldItem> = holdings.headers.values
    .groupBy { ItemKey(holdings.collectionOf(it), it.change.item) }
    .mapValues { (key, headers) ->
        HeldItem(
            key = key,
            headers = headers.associateBy { it.id },
            verdicts = headers.mapNotNull { header -> verdicts.verdicts[header.id]?.let { header.id to it } }.toMap(),
            fields = fields.items[key] ?: ItemFields.None,
            payloads = headers.map { it.id }.filterTo(mutableSetOf(), holdings.payloads::contains),
        )
    }
