package com.artemchep.keyguard.feature.home.vault.search.engine

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DefaultSearchExecutorTest {
    private val executor = DefaultSearchExecutor()

    @Test
    fun `maps large inputs preserving deterministic order`() = runTest {
        // Enough values for all the workers, with a last chunk that is not full.
        val values = (0 until 20_001).toList()
        val out = executor.map(values) { it + 1 }
        assertEquals((1..20_001).toList(), out)
    }
}
