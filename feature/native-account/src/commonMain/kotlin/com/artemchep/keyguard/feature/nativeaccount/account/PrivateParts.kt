package com.artemchep.keyguard.feature.nativeaccount.account

import com.artemchep.keyguard.feature.nativeaccount.model.Genesis
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd

/**
 * The person whose private part [collection] is, or null for a collection: a private part is
 * named by the statement that made its person, `genesis` or `personAdd`, and the device must
 * hold that statement to tell.
 */
fun Holdings.privatePartOf(collection: Id?): Id? = collection
    ?.let(::statement)
    ?.takeIf { it is Genesis || it is PersonAdd }
    ?.id

/**
 * `true` if the device's person may read [collection]: a
 * collection by its access, a private part once the device holds its key, which only that
 * person's devices do.
 */
fun mayRead(
    collection: Id?,
    holdings: Holdings,
    state: AccountState,
    keys: KeyState,
): Boolean = if (holdings.privatePartOf(collection) != null) {
    collection == keys.privatePart
} else {
    state.accessOf(holdings.person, collection) != null
}
