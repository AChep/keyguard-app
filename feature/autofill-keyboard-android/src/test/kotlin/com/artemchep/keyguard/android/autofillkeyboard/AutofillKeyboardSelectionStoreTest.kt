package com.artemchep.keyguard.android.autofillkeyboard

import com.artemchep.keyguard.feature.autofillkeyboard.ContextKey
import com.artemchep.keyguard.feature.autofillkeyboard.ItemRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

private val TTL_MS = AutofillKeyboardSelectionStore.TTL.inWholeMilliseconds

private val github = ContextKey(packageName = "com.android.chrome", webDomain = "github.com")

private val gitlab = ContextKey(packageName = "com.android.chrome", webDomain = "gitlab.com")

private fun ref(id: String) = ItemRef(
    accountId = "account",
    cipherId = id,
)

@OptIn(ExperimentalCoroutinesApi::class)
class AutofillKeyboardSelectionStoreTest {
    private var nowMs = 1_000_000L

    private val store = AutofillKeyboardSelectionStore(now = { nowMs })

    @Test
    fun `selection is kept per context`() {
        store.select(github, ref("a"), forceAddUri = true)
        store.select(gitlab, ref("b"), forceAddUri = false)

        val entries = store.snapshot()
        assertEquals(
            AutofillKeyboardSelectionStore.Selection(ref("a"), forceAddUri = true, atMs = nowMs),
            entries.selection(github),
        )
        assertEquals(ref("b"), entries.selection(gitlab)?.ref)
        assertNull(entries.selection(ContextKey(packageName = "com.example.app", webDomain = null)))
    }

    @Test
    fun `newer selection replaces the older one`() {
        store.select(github, ref("a"), forceAddUri = true)
        nowMs += 1_000L
        store.select(github, ref("b"), forceAddUri = false)

        assertEquals(
            AutofillKeyboardSelectionStore.Selection(ref("b"), forceAddUri = false, atMs = nowMs),
            store.snapshot().selection(github),
        )
    }

    @Test
    fun `reselecting the same item keeps its save uri choice`() {
        store.select(github, ref("a"), forceAddUri = true)
        nowMs += 1_000L
        store.select(github, ref("a"))
        assertTrue(store.forceAddUri(github, ref("a")))
        // Another item starts without it, and so does the first one again.
        store.select(github, ref("b"))
        assertFalse(store.forceAddUri(github, ref("b")))
        store.select(github, ref("a"))
        assertFalse(store.forceAddUri(github, ref("a")))
        // Only for the chosen item.
        store.select(github, ref("a"), forceAddUri = true)
        assertFalse(store.forceAddUri(github, ref("b")))
        assertFalse(store.forceAddUri(gitlab, ref("a")))
    }

    @Test
    fun `selection expires after the time to live`() {
        store.select(github, ref("a"), forceAddUri = false)

        nowMs += TTL_MS - 1L
        assertEquals(ref("a"), store.snapshot().selection(github)?.ref)
        nowMs += 1L
        assertNull(store.snapshot().selection(github))
    }

    @Test
    fun `grants are kept per context and item`() {
        store.grant(github, ref("a"))

        assertEquals(setOf(ref("a")), store.snapshot().grants(github))
        // Another context, or another item, has no grant.
        assertEquals(emptySet(), store.snapshot().grants(gitlab))
        store.grant(github, ref("b"))
        assertEquals(setOf(ref("a"), ref("b")), store.snapshot().grants(github))
    }

    @Test
    fun `grant expires after the time to live`() {
        store.grant(github, ref("a"))
        nowMs += TTL_MS / 2
        store.grant(github, ref("b"))

        nowMs += TTL_MS / 2
        assertEquals(setOf(ref("b")), store.snapshot().grants(github))
        nowMs += TTL_MS / 2
        assertEquals(emptySet(), store.snapshot().grants(github))
    }

    @Test
    fun `first fill is reported once per context and item`() {
        assertTrue(store.markFilled(github, ref("a")))
        assertFalse(store.markFilled(github, ref("a")))
        // Another item, or the same item in another context, is a first fill.
        assertTrue(store.markFilled(github, ref("b")))
        assertTrue(store.markFilled(gitlab, ref("a")))
    }

    @Test
    fun `first fill is reported again once the last one expired`() {
        assertTrue(store.markFilled(github, ref("a")))
        nowMs += TTL_MS - 1L
        assertFalse(store.markFilled(github, ref("a")))
        // A later fill doesn't extend the first one.
        nowMs += 1L
        assertTrue(store.markFilled(github, ref("a")))
    }

    @Test
    fun `entries emit on every change and when an entry expires`() = runTest {
        val clock = testScheduler
        val store = AutofillKeyboardSelectionStore(now = { clock.currentTime })
        val emissions = mutableListOf<AutofillKeyboardSelectionStore.Entries>()
        val job = launch {
            store.entries.toList(emissions)
        }
        runCurrent()
        assertEquals(listOf(AutofillKeyboardSelectionStore.Entries()), emissions)

        store.select(github, ref("a"), forceAddUri = false)
        runCurrent()
        assertEquals(ref("a"), emissions.last().selection(github)?.ref)
        advanceTimeBy(TTL_MS / 2)
        store.grant(github, ref("a"))
        runCurrent()
        assertEquals(setOf(ref("a")), emissions.last().grants(github))
        assertEquals(3, emissions.size)

        // The selection expires first, then the grant.
        advanceTimeBy(TTL_MS / 2 + 1L)
        assertNull(emissions.last().selection(github))
        assertEquals(setOf(ref("a")), emissions.last().grants(github))
        advanceTimeBy(TTL_MS / 2)
        assertEquals(AutofillKeyboardSelectionStore.Entries(), emissions.last())
        assertEquals(5, emissions.size)

        job.cancel()
    }
}
