package com.artemchep.keyguard.common.model

/** What this device still needs to receive. No item identifiers or titles leave the account. */
sealed interface DItemWaits {
    data object Checking : DItemWaits

    data object Unavailable : DItemWaits

    data object None : DItemWaits

    /** [count] counts visible items once. [other] covers authorized changes without a visible item. */
    data class Waiting(
        val count: Int,
        val other: Boolean,
        val missingValues: Boolean,
        val privateChanges: Boolean,
    ) : DItemWaits
}
