package com.artemchep.keyguard.common.util.flow

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

/** The first value passes at once; a burst after it passes as its last, once it paused. */
@OptIn(ExperimentalCoroutinesApi::class)
class DebounceAfterFirstTest {
    @Test
    fun `the first value passes at once, and a burst after it as its last once it paused`() = runTest {
        val values = flow {
            emit(1)
            // The rest of the first burst.
            emit(2)
            delay(100)
            emit(3)
            delay(1_000)
            // A burst of three, each within the pause of the one before.
            emit(4)
            delay(200)
            emit(5)
            delay(200)
            emit(6)
        }
        val seen = values
            .debounceAfterFirst(300.milliseconds)
            .map { it to currentTime }
            .toList()
        assertEquals(
            listOf(
                1 to 0L,
                3 to 400L,
                // The last of a flow passes as it ends.
                6 to 1_500L,
            ),
            seen,
        )
    }

    @Test
    fun `values far apart each pass after the pause`() = runTest {
        val values = flow {
            emit(1)
            delay(1_000)
            emit(2)
            delay(1_000)
            emit(3)
            delay(1_000)
        }
        val seen = values
            .debounceAfterFirst(300.milliseconds)
            .map { it to currentTime }
            .toList()
        assertEquals(listOf(1 to 0L, 2 to 1_300L, 3 to 2_300L), seen)
    }
}
