package com.artemchep.keyguard.feature.detail

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DetailLookupTest {
    @Test
    fun firstReaderStartsOneSharedLookupAndTheResultSurvivesRecollection() = runTest {
        var calls = 0
        val result = CompletableDeferred<String>()
        val lookup = backgroundScope.detailLookup {
            calls++
            result.await()
        }
        runCurrent()
        assertEquals(0, calls)
        val readers = List(2) { async { lookup.filterNotNull().first() } }
        runCurrent()
        assertNull(lookup.value)
        assertEquals(1, calls)
        result.complete("ready")
        readers.forEach { assertEquals("ready", it.await()) }
        assertEquals("ready", lookup.first())
        assertEquals(1, calls)
    }

    @Test
    fun retiringTheOwnerCancelsPendingWork() = runTest {
        val owner = CoroutineScope(coroutineContext + Job(coroutineContext.job))
        var cancelled = false
        val lookup = owner.detailLookup<String> {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        assertNull(lookup.first())
        runCurrent()
        owner.cancel()
        runCurrent()
        assertTrue(cancelled)
    }
}
