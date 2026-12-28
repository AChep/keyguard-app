package com.artemchep.keyguard.feature.nativeaccount.keep

import kotlin.jvm.JvmInline
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** How long a payload is due before it is erased. */
val ERASING_DELAY: Duration = 30.days

/**
 * A day of UTC, counted from the epoch: 1970-01-01 is day 0. "Two days in a
 * row" are two days of UTC whose numbers follow each other.
 */
@JvmInline
value class UtcDay(val number: Long) {
    /** The day before this one. */
    fun previous(): UtcDay = UtcDay(number - 1)

    companion object {
        private const val SECONDS_PER_DAY = 86_400L

        /** The day of UTC [instant] falls on. */
        fun of(instant: Instant): UtcDay = UtcDay(instant.epochSeconds.floorDiv(SECONDS_PER_DAY))
    }
}

/** What the clock decides for a payload that is due. */
enum class ClockDecision {
    /** Erase it. */
    Erase,

    /** Record today as the last day it was found due. */
    RecordToday,

    /** Nothing: it was found due today already. */
    NoChange,
}

/**
 * What a device does, at [now], with a payload that is due (one of [ErasingRules]'s rows
 * holds), that turned due at [dueSince] and was last found due on [lastFoundDue]: it erases
 * it only once [ERASING_DELAY] has passed since [dueSince] and it was found due yesterday too,
 * so that one wrong date does not erase everything at once ("A clock that jumps"). Otherwise
 * it records today, unless it did already.
 *
 * Both times are what the app recorded, never worked out again: a
 * rebuild does not move them. The app keeps them by this contract:
 *
 * - When the outcome of a pass or a rebuild lists a held payload as due and the payload has no
 *   "due since", the app sets it to the time of that pass. When the outcome lists it as not
 *   due, the app clears "due since" and the last day it was found due: a cut-off can bring a
 *   value back, and a payload due again counts from then.
 * - At least once a day while the vault is unlocked, and when it is unlocked, it asks this
 *   function for each payload that has a "due since", and does what it answers. An erased
 *   payload is a change a pass handles: its item is judged again.
 */
fun decideByClock(
    now: Instant,
    dueSince: Instant,
    lastFoundDue: UtcDay?,
): ClockDecision {
    val today = UtcDay.of(now)
    return when {
        now - dueSince >= ERASING_DELAY && lastFoundDue == today.previous() -> ClockDecision.Erase
        lastFoundDue == today -> ClockDecision.NoChange
        else -> ClockDecision.RecordToday
    }
}
