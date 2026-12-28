package com.artemchep.keyguard.common.io

import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class IOFactoryBindTest {
    @Test
    fun `ioEffect context runs block and returns value`() = runTest {
        val context = CoroutineName("io-effect-test")
        var blockContext: CoroutineName? = null
        val value = ioEffect(context = context) {
            blockContext = currentCoroutineContext()[CoroutineName]
            5
        }.bind()
        assertEquals(5, value)
        assertEquals(context, blockContext)
    }

    @Test
    fun `List bind executes all and preserves ordering`() = runTest {
        val values = listOf(
            ioEffect {
                delay(30L)
                1
            },
            ioEffect {
                delay(10L)
                2
            },
            ioEffect {
                delay(20L)
                3
            },
        ).bind()

        assertEquals(listOf(1, 2, 3), values)
        // The longest delay, not the sum: the IOs run at the same time.
        assertEquals(30L, testScheduler.currentTime)
    }
}
