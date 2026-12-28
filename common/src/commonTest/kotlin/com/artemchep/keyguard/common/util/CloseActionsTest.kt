package com.artemchep.keyguard.common.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class CloseActionsTest {
    @Test
    fun `runs every action once`() {
        val ran = mutableListOf<String>()
        val actions = CloseActions()
        actions.add { ran += "first" }
        actions.add { ran += "second" }
        assertEquals(emptyList(), ran)

        actions.close()
        actions.close()
        assertEquals(listOf("first", "second"), ran)
    }

    @Test
    fun `an action added after the close runs at once`() {
        var runs = 0
        val actions = CloseActions()
        actions.close()
        actions.add { runs++ }
        assertEquals(1, runs)
    }

    @Test
    fun `a failure does not skip the other actions`() {
        var runs = 0
        val first = IllegalStateException("first")
        val second = IllegalStateException("second")
        val actions = CloseActions()
        actions.add { throw first }
        actions.add { runs++ }
        actions.add { throw second }

        val failure = assertFailsWith<IllegalStateException> { actions.close() }
        assertSame(first, failure)
        assertEquals(listOf<Throwable>(second), failure.suppressedExceptions)
        assertEquals(1, runs)
    }
}
