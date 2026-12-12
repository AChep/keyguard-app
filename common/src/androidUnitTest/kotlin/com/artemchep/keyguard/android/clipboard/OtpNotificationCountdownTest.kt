package com.artemchep.keyguard.android.clipboard

import com.artemchep.keyguard.common.R
import com.artemchep.keyguard.common.model.TotpCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class OtpNotificationCountdownTest {
    private val expiration = Instant.fromEpochSeconds(1_700_000_000)

    @Test
    fun progressColorFollowsTheDisplayedSeconds() {
        fun color(remaining: Duration) = counter().notificationCountdownAt(expiration - remaining)?.progressColorRes

        assertEquals(R.color.green, color(10_001.milliseconds))
        assertEquals(R.color.otp_progress_warning, color(10.seconds))
        assertEquals(R.color.otp_progress_warning, color(5.seconds))
        assertEquals(R.color.otp_progress_warning, color(4_500.milliseconds))
        assertEquals(R.color.otp_progress_critical, color(4.seconds))
        assertEquals(R.color.otp_progress_critical, color(1.milliseconds))
    }

    @Test
    fun progressUsesTheFullPeriodEvenWhenAutofillStartsMidway() {
        for (period in listOf(10.seconds, 30.seconds, 60.seconds)) {
            val now = expiration - period / 2
            val tick = counter(period).notificationCountdownAt(now)
            assertEquals(50, tick?.progress)
            assertEquals(period.inWholeSeconds / 2, tick?.seconds)
            assertEquals(now + 1.seconds, tick?.nextUpdate)
        }
    }

    @Test
    fun lateUpdateAlignsWithTheNextSecondOfTheCode() {
        val tick = counter().notificationCountdownAt(expiration - 12_300.milliseconds)
        assertEquals(13L, tick?.seconds)
        assertEquals(41, tick?.progress)
        assertEquals(expiration - 12.seconds, tick?.nextUpdate)
    }

    @Test
    fun lastFractionalSecondEndsAtExpiration() {
        val now = expiration - 250.milliseconds
        val tick = counter().notificationCountdownAt(now)
        assertEquals(1L, tick?.seconds)
        assertEquals(expiration, tick?.nextUpdate)
        val base = counter().chronometerBaseMillis
        assertEquals(1L, (base - now.toEpochMilliseconds()).milliseconds.inWholeSeconds)
        assertEquals(0L, (base - expiration.toEpochMilliseconds()).milliseconds.inWholeSeconds)
        assertNull(counter().notificationCountdownAt(expiration))
        assertNull(counter().notificationCountdownAt(expiration + 1.seconds))
    }

    private fun counter(period: Duration = 30.seconds) = TotpCode.TimeBasedCounter(
        timestamp = expiration - period,
        expiration = expiration,
        duration = period,
    )
}
