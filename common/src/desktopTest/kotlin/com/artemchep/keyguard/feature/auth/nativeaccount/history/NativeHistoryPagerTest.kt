package com.artemchep.keyguard.feature.auth.nativeaccount.history

import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistoryCursor
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistoryEvent
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistoryFields
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistoryPage
import com.artemchep.keyguard.provider.nativeaccount.store.StoredWhat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class NativeHistoryPagerTest {
    @Test
    fun retryUsesTheSameCursorAndRepeatedClicksCannotAppendDuplicates() = runBlocking {
        withTimeout(5.seconds) {
            val calls = mutableListOf<NativeHistoryCursor?>()
            val result = NativeHistoryPager().pages { before ->
                calls += before
                when (calls.size) {
                    1 -> page(6, 5)
                    2 -> error("Transient")
                    3 -> page(4, 3)
                    else -> page(2, 1, last = true)
                }
            }.produceIn(this)
            val first = result.receive()
            val more = assertIs<NativeHistoryState.More.Ready>(first.more)
            more.load()
            more.load()
            assertIs<NativeHistoryState.More.Loading>(result.receive().more)
            val failed = result.receive()
            assertEquals(first.events, failed.events)
            assertIs<NativeHistoryState.More.Failed>(failed.more).retry()
            assertIs<NativeHistoryState.More.Loading>(result.receive().more)
            val second = result.receive()
            assertEquals(4, second.events.size)
            more.load()
            assertIs<NativeHistoryState.More.Ready>(second.more).load()
            assertIs<NativeHistoryState.More.Loading>(result.receive().more)
            val last = result.receive()
            assertNull(last.more)
            assertEquals(listOf(null, 5L, 5L, 3L), calls.map { it?.receivedAt })
            assertEquals((6L downTo 1L).toList(), last.events.map { it.cursor.receivedAt })
        }
    }

    @Test
    fun aNewArrivalKeepsTheOldBoundaryWithoutChasingAnUnlimitedNumberOfPages() = runBlocking {
        val pager = NativeHistoryPager()
        val first = pager.pages { page(6, 5) }.first()
        val calls = mutableListOf<NativeHistoryCursor?>()
        val after = pager.pages { before ->
            calls += before
            if (before == null) page(7, 6) else page(5, 4)
        }.first()
        assertEquals(listOf(null, 6L), calls.map { it?.receivedAt })
        assertEquals(first.events.map { it.cursor }, after.events.drop(1).take(2).map { it.cursor })
        val large = pager.pages { before -> if (before == null) page(98, 97) else page(96, 95) }.first()
        assertEquals(4, large.events.size)
        assertIs<NativeHistoryState.More.Ready>(large.more)
        Unit
    }

    private fun page(
        first: Int,
        second: Int,
        last: Boolean = false,
    ): NativeHistoryPage {
        val fields = NativeHistoryFields.of(StoredWhat(listOf("/name"), emptyList(), emptyList()), personal = false)
        val events = listOf(first, second).map {
            val id = Id.of(byteArrayOf(it.toByte()))
            NativeHistoryEvent(NativeHistoryCursor(it.toLong(), id), id, id, false, null, fields)
        }
        return NativeHistoryPage(events, events.last().cursor.takeUnless { last })
    }
}
