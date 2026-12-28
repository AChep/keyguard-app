package com.artemchep.keyguard.common.io

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

class IOApplicativeMonadTest {
    @Test
    fun `effectMap context transforms success value`() = runTest {
        val context = CoroutineName("effect-map-test")
        var blockContext: CoroutineName? = null
        val value = io(4).effectMap(context = context) {
            blockContext = currentCoroutineContext()[CoroutineName]
            it + 7
        }.bind()
        assertEquals(11, value)
        assertEquals(context, blockContext)
    }

    @Test
    fun `fold maps non-fatal failure to ifLeft`() = runTest {
        val e = IllegalStateException("boom")
        val result = ioRaise<Int>(e).fold(
            ifLeft = { 17 },
            ifRight = { -1 },
        )
        assertEquals(17, result)
    }

    @Test
    fun `effectTap keeps original value when tap succeeds`() = runTest {
        var tapCalled = false
        val value = io(18).effectTap {
            tapCalled = true
        }.bind()
        assertTrue(tapCalled)
        assertEquals(18, value)
    }

    @Test
    fun `effectTap suppresses non-fatal tap failure and keeps original value`() = runTest {
        val value = io(19).effectTap {
            throw IllegalStateException("tap failure")
        }.bind()
        assertEquals(19, value)
    }

    @Test
    fun `effectTap rethrows cancellation from tap`() = runTest {
        assertFailsWith<CancellationException> {
            io(20).effectTap {
                throw CancellationException("cancel")
            }.bind()
        }
    }

    @Test
    fun `flatTap keeps original value on tap success`() = runTest {
        var tapped = false
        val value = io(21).flatTap {
            ioEffect {
                tapped = true
                999
            }
        }.bind()
        assertTrue(tapped)
        assertEquals(21, value)
    }

    @Test
    fun `flatTap suppresses non-fatal tap failure`() = runTest {
        val value = io(22).flatTap {
            ioRaise(IllegalStateException("tap failure"))
        }.bind()
        assertEquals(22, value)
    }

    @Test
    fun `biEffectTap executes success branch on success`() = runTest {
        var success = false
        val value = io(23).biEffectTap(
            ifException = { fail("must not call exception branch") },
            ifSuccess = { success = true },
        ).bind()
        assertTrue(success)
        assertEquals(23, value)
    }

    @Test
    fun `biEffectTap executes failure branch on failure`() = runTest {
        var failure = false
        val e = IllegalStateException("boom")
        val thrown = assertFailsWith<IllegalStateException> {
            ioRaise<Int>(e).biEffectTap(
                ifException = {
                    failure = true
                    assertSame(e, it)
                },
                ifSuccess = { fail("must not call success branch") },
            ).bind()
        }
        assertTrue(failure)
        assertSame(e, thrown)
    }

    @Test
    fun `biFlatTap executes failure branch and keeps original failure`() = runTest {
        var failure = false
        val e = IllegalStateException("boom")
        val thrown = assertFailsWith<IllegalStateException> {
            ioRaise<Int>(e).biFlatTap(
                ifException = {
                    failure = true
                    ioRaise(IllegalArgumentException("secondary failure"))
                },
                ifSuccess = { fail("must not call success branch") },
            ).bind()
        }
        assertTrue(failure)
        assertSame(e, thrown)
    }
}
