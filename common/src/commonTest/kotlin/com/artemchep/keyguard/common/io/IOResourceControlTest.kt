package com.artemchep.keyguard.common.io

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.ContinuationInterceptor
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class IOResourceControlTest {
    @Test
    fun `dispatchOn executes IO and preserves value`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var interceptor: ContinuationInterceptor? = null
        val value = ioEffect {
            interceptor = currentCoroutineContext()[ContinuationInterceptor]
            50
        }.dispatchOn(dispatcher).bind()
        assertEquals(50, value)
        assertSame<ContinuationInterceptor?>(dispatcher, interceptor)
    }

    @Test
    fun `mutex serializes concurrent mutations`() = runTest {
        val mutex = Mutex()
        var active = 0
        var maxActive = 0
        var counter = 0

        val tasks = List(20) {
            async {
                ioEffect {
                    active += 1
                    maxActive = max(maxActive, active)

                    val before = counter
                    delay(1L)
                    counter = before + 1

                    active -= 1
                }.mutex(mutex).bind()
            }
        }
        tasks.awaitAll()

        assertEquals(20, counter)
        assertEquals(1, maxActive)
    }
}
