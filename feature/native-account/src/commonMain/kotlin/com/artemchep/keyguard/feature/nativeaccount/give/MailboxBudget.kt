package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.MAILBOX_SIGNED_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.MailboxItems
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT

/** A ceiling on a single sealed v1 item. Slot occupancy is known only by the relay. */
class MailboxBudget(
    itemBytes: Int,
    slotBytes: Int,
    learnedBytes: Int = OBJECT_LIMIT,
) {
    val wireLimit = minOf(OBJECT_LIMIT, itemBytes, slotBytes, learnedBytes)

    /** Greatest signed size in a padding bucket that fits, or -1 if even an empty input cannot fit. */
    val signedLimit: Int = run {
        var lower = -1
        var upper = MAILBOX_SIGNED_LIMIT + 1
        while (lower + 1 < upper) {
            val middle = (lower + upper) / 2
            if (MailboxItems.sealedSize(middle) <= wireLimit) lower = middle else upper = middle
        }
        lower
    }

    companion object {
        val Full = MailboxBudget(OBJECT_LIMIT, OBJECT_LIMIT)
    }
}
