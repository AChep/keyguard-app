package com.artemchep.keyguard.feature.nativeaccount.pair

/**
 * Each ID selects a complete native protocol. [history] is append-only, weakest first,
 * including retired profiles. [preference] orders just the profiles we can negotiate.
 */
class SessionProfiles(
    preference: List<Int>,
    history: List<Int>,
) {
    val allowed = preference.toList()
    private val strength = history.withIndex().associate { it.value to it.index }

    init {
        require(valid(allowed) && strength.keys.containsAll(allowed))
        require(history.size == strength.size && history.all { it in 1..MAX_ID })
    }

    /** A peer with no recorded offer can bootstrap only at the baseline or a proven floor. */
    fun select(
        offer: List<Int>?,
        floor: Int?,
    ): Int? {
        val candidates = offer ?: listOf(floor ?: SESSION_SUITE)
        return allowed.firstOrNull { it in candidates && accepts(it, floor) }
    }

    /** The responder checks local policy, independent of whether the previous Hello was cached. */
    fun accepts(
        profile: Int,
        floor: Int?,
    ): Boolean {
        val minimum = if (floor == null) 0 else strength[floor] ?: return false
        return profile in allowed && strength.getValue(profile) >= minimum
    }

    companion object {
        const val MAX_PROFILES = 8
        const val MAX_ID = 255
        val Current = SessionProfiles(preference = listOf(SESSION_SUITE), history = listOf(SESSION_SUITE))

        fun valid(ids: List<Int>): Boolean = ids.size in 1..MAX_PROFILES &&
            ids.all { it in 1..MAX_ID } && ids.distinct().size == ids.size
    }
}
