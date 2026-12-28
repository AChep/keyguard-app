package com.artemchep.keyguard.common.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.fail

class CauseChainTest {
    @Test
    fun `deeply wrapped cause is retained`() {
        val leaf = IllegalStateException("leaf")
        var root: Throwable = leaf
        repeat(32) { index ->
            root = IllegalStateException("wrapper-$index", root)
        }

        val causes = root.causeChain()

        assertEquals(33, causes.size)
        assertSame(root, causes.first())
        assertSame(leaf, causes.last())
    }

    @Test
    fun `cause that points back into the chain ends it`() {
        val first = LinkedException()
        val second = LinkedException()
        first.next = second
        second.next = first

        val causes = first.causeChain()

        assertEquals(listOf<Throwable>(first, second), causes)
    }

    private class LinkedException : Exception() {
        var next: Throwable? = null
        private var reads = 0

        override val cause: Throwable?
            get() {
                // A chain without the guard never ends; fail before it takes all the memory.
                if (++reads > 10) fail("The cause chain does not end.")
                return next
            }
    }
}
