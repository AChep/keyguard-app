package com.artemchep.keyguard.android.autofill

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// AutofillId can not be created in host tests, so the contexts
// here have no fields and are told apart by their app.
class AutofillFillContextStoreTest {
    private var now = 10_000_000L

    private val store = AutofillFillContextStore(now = { now })

    @Test
    fun `starts empty`() {
        assertTrue(store.contexts.value.isEmpty())
    }

    @Test
    fun `keeps the newest context first`() {
        store.record(context("a"))
        store.record(context("b"))
        store.record(context("c"))

        assertEquals(listOf("c", "b", "a"), appIds())
    }

    @Test
    fun `keeps at most the max count of contexts`() {
        repeat(AutofillFillContextStore.MAX_COUNT + 3) { i ->
            store.record(context("app$i"))
        }

        val expected = (AutofillFillContextStore.MAX_COUNT + 2 downTo 3)
            .map { i -> "app$i" }
        assertEquals(expected, appIds())
    }

    @Test
    fun `drops the contexts older than the max age`() {
        val maxAgeMs = AutofillFillContextStore.MAX_AGE.inWholeMilliseconds
        store.record(context("old"))
        now += 1_000L
        store.record(context("recent"))

        // The first context is now just over the max age old.
        now += maxAgeMs - 999L
        store.record(context("new"))

        assertEquals(listOf("new", "recent"), appIds())
    }

    @Test
    fun `keeps a context of exactly the max age`() {
        val maxAgeMs = AutofillFillContextStore.MAX_AGE.inWholeMilliseconds
        store.record(context("old"))
        now += maxAgeMs
        store.record(context("new"))

        assertEquals(listOf("new", "old"), appIds())
    }

    private fun appIds() = store.contexts.value.map { it.applicationId }

    private fun context(applicationId: String) = AutofillFillContext(
        applicationId = applicationId,
        webDomain = null,
        webScheme = null,
        webView = null,
        focusedId = null,
        fieldIds = emptySet(),
        receivedAtElapsedMs = now,
    )
}
