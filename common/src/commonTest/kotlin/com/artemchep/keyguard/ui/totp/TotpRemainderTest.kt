package com.artemchep.keyguard.ui.totp

import kotlinx.collections.immutable.persistentListOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TotpRemainderTest {
    @Test
    fun `a time-based code has its progress`() {
        val state = success(TotpCodeState.Success.TimeBasedCounter(time = "15", progress = 0.5f))

        assertEquals(0.5f, state.timeProgressOrNull())
    }

    @Test
    fun `the progress stays within 0 and 1`() {
        val over = success(TotpCodeState.Success.TimeBasedCounter(time = "30", progress = 1.2f))
        val under = success(TotpCodeState.Success.TimeBasedCounter(time = "0", progress = -0.1f))

        assertEquals(1f, over.timeProgressOrNull())
        assertEquals(0f, under.timeProgressOrNull())
    }

    @Test
    fun `a counter-based code has no progress`() {
        val state = success(TotpCodeState.Success.IncrementBasedCounter(counter = "7"))

        assertNull(state.timeProgressOrNull())
    }

    @Test
    fun `a code that is not ready has no progress`() {
        assertNull(TotpCodeState.Loading.timeProgressOrNull())
        assertNull(TotpCodeState.Error.timeProgressOrNull())
    }

    private fun success(counter: TotpCodeState.Success.Counter) = TotpCodeState.Success(
        codes = persistentListOf(),
        codeRaw = "123456",
        counter = counter,
    )
}
