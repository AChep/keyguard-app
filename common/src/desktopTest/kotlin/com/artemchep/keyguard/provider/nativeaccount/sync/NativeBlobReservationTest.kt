package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.give.BlobIntake
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class NativeBlobReservationTest {
    private var now = Instant.parse("2026-12-12T23:59:59Z")
    private val fetches = NativeBlobFetches(object : Clock {
        override fun now(): Instant = now
    })
    private val blob = Id.of(ByteArray(32))

    @Test
    fun `shrinking cannot reduce the paid maximum and only successful charges raise it`() {
        val attempts = mutableListOf<Pair<Long, Long>>()
        fun reserve(
            size: Long,
            answer: BlobIntake = BlobIntake.Fetch,
            exempt: Boolean = false,
        ) {
            val actual = fetches.reserve("account", blob, size) { _, paid ->
                attempts += size to paid
                answer to (answer == BlobIntake.Fetch && !exempt)
            }
            assertEquals(answer, actual)
        }
        reserve(80, exempt = true)
        reserve(64)
        reserve(32)
        reserve(64)
        reserve(96, exempt = true)
        reserve(96, BlobIntake.Deferred)
        reserve(96)
        reserve(128)
        assertEquals(listOf(80L to 0L, 64L to 0L, 96L to 64L, 96L to 64L, 96L to 64L, 128L to 96L), attempts)
        fetches.reserve("another account", blob, 64) { _, paid ->
            assertEquals(0L, paid)
            BlobIntake.Fetch to true
        }
    }

    @Test
    fun `a charge or deferral crossing midnight belongs only to the day sampled before the write`() {
        val day = intakeDay(now)
        fetches.reserve("account", blob, 64) { sampled, _ ->
            assertEquals(day, sampled)
            now += 1.seconds
            BlobIntake.Fetch to true
        }
        val result = fetches.reserve("account", blob, 64) { sampled, paid ->
            assertEquals(day + 1, sampled)
            assertEquals(0L, paid)
            now += 86_400.seconds
            BlobIntake.Deferred to false
        }
        assertEquals(BlobIntake.Deferred, result)
        assertFalse(fetches.isLeftForToday("account", blob))
    }
}
