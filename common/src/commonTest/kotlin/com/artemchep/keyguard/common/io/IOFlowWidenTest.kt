package com.artemchep.keyguard.common.io

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class IOFlowWidenTest {
    @Test
    fun `toIO returns first emitted value`() = runTest {
        val value = flowOf(1, 2, 3).toIO().bind()
        assertEquals(1, value)
    }
}
