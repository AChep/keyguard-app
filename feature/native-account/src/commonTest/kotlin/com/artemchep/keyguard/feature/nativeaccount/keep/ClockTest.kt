package com.artemchep.keyguard.feature.nativeaccount.keep

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Erasing by the clock: 30 days, and due on two days in a row. */
class ClockTest {
    private val start = Instant.parse("2026-01-01T12:00:00Z")

    @Test
    fun `a day is a day of UTC counted from the epoch`() {
        assertEquals(UtcDay(0), UtcDay.of(Instant.parse("1970-01-01T23:59:59Z")))
        assertEquals(UtcDay(1), UtcDay.of(Instant.parse("1970-01-02T00:00:00Z")))
        assertEquals(UtcDay(-1), UtcDay.of(Instant.parse("1969-12-31T23:59:59Z")))
    }

    @Test
    fun `it is erased once 30 days have passed to the second`() {
        val due = start + ERASING_DELAY
        val yesterday = UtcDay.of(due).previous()

        assertEquals(ClockDecision.RecordToday, decideByClock(due - 1.seconds, start, yesterday))
        assertEquals(ClockDecision.Erase, decideByClock(due, start, yesterday))
    }

    @Test
    fun `it is erased only if it was found due yesterday too`() {
        val now = start + 40.days
        val today = UtcDay.of(now)

        assertEquals(ClockDecision.RecordToday, decideByClock(now, start, lastFoundDue = null))
        assertEquals(ClockDecision.RecordToday, decideByClock(now, start, today.previous().previous()))
        assertEquals(ClockDecision.NoChange, decideByClock(now, start, today))
        assertEquals(ClockDecision.Erase, decideByClock(now, start, today.previous()))
    }

    @Test
    fun `found due on two days with a gap between does not erase`() {
        val payload = RecordedPayload(dueSince = start)
        payload.check(start + 31.days)

        assertEquals(ClockDecision.RecordToday, payload.check(start + 33.days))
        assertEquals(ClockDecision.Erase, payload.check(start + 34.days))
    }

    @Test
    fun `a clock that jumps a year ahead for one day erases nothing`() {
        val payload = RecordedPayload(dueSince = start)
        val decisions = (1..29).map { day ->
            val jump = if (day == 10) 365.days else Duration.ZERO
            payload.check(start + day.days + jump)
        }

        assertEquals(emptyList(), decisions.filter { it == ClockDecision.Erase })
        assertEquals(ClockDecision.Erase, payload.check(start + 30.days))
    }

    @Test
    fun `a payload that stops being due and is due again counts from the second time`() {
        val payload = RecordedPayload(dueSince = start)
        (1..20).forEach { payload.check(start + it.days) }
        payload.judged(due = false, now = start + 20.days + 1.hours)
        val again = start + 25.days
        payload.judged(due = true, now = again)
        val beforeThirty = (26..54).map { payload.check(start + it.days) }

        assertEquals(emptyList(), beforeThirty.filter { it == ClockDecision.Erase })
        assertEquals(ClockDecision.Erase, payload.check(again + 30.days))
    }

    /** One payload's recorded times, kept as [decideByClock] says the app keeps them. */
    private class RecordedPayload(
        var dueSince: Instant?,
        var lastFoundDue: UtcDay? = null,
    ) {
        /** A pass or a rebuild listed it as [due] or not, at [now]. */
        fun judged(
            due: Boolean,
            now: Instant,
        ) {
            if (!due) {
                dueSince = null
                lastFoundDue = null
            } else if (dueSince == null) {
                dueSince = now
            }
        }

        /** The daily check at [now]. */
        fun check(now: Instant): ClockDecision {
            val decision = decideByClock(now, checkNotNull(dueSince), lastFoundDue)
            if (decision == ClockDecision.RecordToday) lastFoundDue = UtcDay.of(now)
            return decision
        }
    }
}
