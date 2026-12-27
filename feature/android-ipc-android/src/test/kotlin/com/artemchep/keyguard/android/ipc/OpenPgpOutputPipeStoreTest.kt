package com.artemchep.keyguard.android.ipc

import kotlinx.coroutines.CancellationException
import java.io.Closeable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OpenPgpOutputPipeStoreTest {
    @Test
    fun `pipes are caller bound single use and closed on terminal paths`() {
        var now = 1_000L
        val store = store { now }
        val first = pipe()
        val read = store.create(1, 10, 1) { first }
        assertNotNull(read)
        assertNull(store.take(1, 11, 1))
        assertNull(store.take(2, 10, 1))
        assertFalse(first.second.closed)

        assertTrue(store.take(1, 10, 1) === first.second)
        assertNull(store.take(1, 10, 1))
        assertFalse(first.second.closed)
        first.second.close()

        val completed = pipe()
        assertNotNull(store.create(1, 10, 2) { completed })
        store.withRequestPipes(1, 10, 2, input = null) { output ->
            assertSame(completed.second, output)
            assertFalse(completed.second.closed)
        }
        assertEquals(1, completed.second.closeCalls)

        val expired = pipe()
        assertNotNull(store.create(1, 10, 3) { expired })
        now += 61L
        assertNull(store.take(1, 10, 3))
        assertTrue(expired.second.closed)

        val destroyed = pipe()
        assertNotNull(store.create(1, 10, 4) { destroyed })
        store.close()
        assertTrue(destroyed.second.closed)
    }

    @Test
    fun `requests without output close the input and leave pending writers alone`() {
        val store = store()
        val pending = pipe()
        assertNotNull(store.create(1, 10, 1) { pending })

        for (pipeId in listOf(0, -1)) {
            val input = FakeDescriptor()
            store.withRequestPipes(1, 10, pipeId, input) { output ->
                assertNull(output)
                assertFalse(input.closed)
            }
            assertEquals(1, input.closeCalls)
        }

        assertFalse(pending.second.closed)
        assertSame(pending.second, store.take(1, 10, 1))
        pending.second.close()
    }

    @Test
    fun `unknown or throwing caller lookup releases only the calling process pipes`() {
        val lookups = listOf<(Int) -> Array<String>?>(
            { null },
            { throw SecurityException("package lookup failed") },
            { arrayOf("client") },
        )
        for (lookup in lookups) {
            val store = store()
            val input = FakeDescriptor()
            val output = pipe()
            val other = pipe()
            assertNotNull(store.create(1, 10, 1) { output })
            assertNotNull(store.create(1, 11, 1) { other })

            val caller = store.withRequestPipes(1, 10, 1, input) {
                resolveAndroidIpcCaller(
                    uid = 1,
                    pid = 10,
                    packagesForUid = lookup,
                    resolvePackage = { error("label lookup failed") },
                )
            }

            assertNull(caller)
            assertEquals(1, input.closeCalls)
            assertEquals(1, output.second.closeCalls)
            assertEquals(0, other.second.closeCalls)
            assertNull(store.take(1, 10, 1))
            store.close()
            assertEquals(1, other.second.closeCalls)
            assertEquals(1, output.second.closeCalls)
        }
    }

    @Test
    fun `a cancelled caller lookup closes the acquired writer without discarding its replacement`() {
        val store = store()
        val input = FakeDescriptor()
        val output = pipe()
        val replacement = pipe()
        assertNotNull(store.create(1, 10, 1) { output })
        val cancelled = CancellationException("cancelled")

        val failure = assertFailsWith<CancellationException> {
            store.withRequestPipes(1, 10, 1, input) { writer ->
                assertSame(output.second, writer)
                assertNotNull(store.create(1, 10, 1) { replacement })
                resolveAndroidIpcCaller(
                    uid = 1,
                    pid = 10,
                    packagesForUid = { throw cancelled },
                    resolvePackage = { error("unreachable") },
                )
            }
        }

        assertSame(cancelled, failure)
        assertEquals(1, input.closeCalls)
        assertEquals(1, output.second.closeCalls)
        assertEquals(0, replacement.second.closeCalls)
        assertSame(replacement.second, store.take(1, 10, 1))
        replacement.second.close()
    }

    @Test
    fun `input is closed even if taking the writer fails`() {
        val store = store { error("clock failed during take") }
        val input = FakeDescriptor()
        assertFailsWith<IllegalStateException> {
            store.withRequestPipes(1, 10, 1, input) {
                throw AssertionError("request must not run")
            }
        }
        assertEquals(1, input.closeCalls)
    }

    @Test
    fun `positive ids and the per uid and global limits are enforced`() {
        val store = store()
        // An id that is not positive names no output, also while there is room.
        assertNull(store.create(1, 10, 0, ::pipe))
        assertNull(store.create(1, 10, -1, ::pipe))
        assertNotNull(store.create(1, 10, 1, ::pipe))
        assertNotNull(store.create(1, 10, 2, ::pipe))
        assertNull(store.create(1, 10, 3, ::pipe))
        assertNull(store.create(1, 10, 2, ::pipe))
        assertNotNull(store.create(2, 20, 1, ::pipe))
        assertNull(store.create(3, 30, 1, ::pipe))
        store.close()
    }

    private fun store(elapsedNow: () -> Long = { 0L }) = OpenPgpOutputPipeStore<FakeDescriptor>(
        maxPerUid = 2,
        maxGlobal = 3,
        lifetimeMs = 60L,
        elapsedNow = elapsedNow,
    )

    private fun pipe(): Pair<FakeDescriptor, FakeDescriptor> =
        FakeDescriptor() to FakeDescriptor()

    private class FakeDescriptor : Closeable {
        var closeCalls = 0
            private set
        val closed: Boolean get() = closeCalls > 0

        override fun close() {
            closeCalls++
        }
    }
}
