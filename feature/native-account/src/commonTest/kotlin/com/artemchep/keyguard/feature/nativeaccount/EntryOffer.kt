package com.artemchep.keyguard.feature.nativeaccount

import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader

/**
 * An entry a device is offered.
 *
 * @property header its header.
 * @property withPayload its payload comes with it.
 * @property byId it is a header handed over with an entry that names it in `replaces`, to be
 * kept by its id alone.
 */
data class EntryOffer(
    val header: EntryHeader,
    val withPayload: Boolean,
    val byId: Boolean,
)
