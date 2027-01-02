package com.artemchep.keyguard.feature.auth.nativeaccount.history

import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistoryCursor
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistoryEvent
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistoryPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** The oldest explicitly requested row is the anchor when this item receives a new edit. */
internal class NativeHistoryPager {
    private class Anchor(
        val cursor: NativeHistoryCursor,
        val pages: Int,
    ) {
        // A receipt can push a visible row onto the next page. Allow one additional
        // seek, so reopening a long-offline item cannot request its entire history.
        fun needsNext(
            next: NativeHistoryCursor?,
            loaded: Int,
        ): Boolean = next != null && next > cursor && loaded <= pages
    }

    private var anchor: Anchor? = null

    class Entries(
        val events: List<NativeHistoryEvent>,
        val more: NativeHistoryState.More?,
    )

    /** A new revision cancels this flow and invalidates its callbacks. */
    fun pages(read: suspend (NativeHistoryCursor?) -> NativeHistoryPage?): Flow<Entries> = flow {
        val events = mutableListOf<NativeHistoryEvent>()
        var restore = anchor
        var before: NativeHistoryCursor? = null
        var loaded = 0
        while (true) {
            val result = runCatchingUnlessCancelled { read(before) }
            val error = result.exceptionOrNull()
            if (error == null) {
                // The observer will start a fresh read if the revision changed under this one.
                val page = result.getOrNull() ?: return@flow
                events += page.events
                before = page.next
                loaded++
                if (restore?.needsNext(before, loaded) == true) continue
                if (restore == null) anchor = events.lastOrNull()?.let { Anchor(it.cursor, loaded) }
                if (before == null) {
                    emit(Entries(events, null))
                    return@flow
                }
            } else if (events.isEmpty() || error is NativeItemChangedException) {
                throw error
            }

            val request = CompletableDeferred<Unit>()
            val more = if (error == null) {
                NativeHistoryState.More.Ready { request.complete(Unit) }
            } else {
                NativeHistoryState.More.Failed { request.complete(Unit) }
            }
            val shown = events.toList()
            emit(Entries(shown, more))
            request.await()
            emit(Entries(shown, NativeHistoryState.More.Loading))
            restore = null
        }
    }
}
