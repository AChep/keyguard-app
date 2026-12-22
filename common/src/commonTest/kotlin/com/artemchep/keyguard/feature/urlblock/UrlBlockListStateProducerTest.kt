package com.artemchep.keyguard.feature.urlblock

import com.artemchep.keyguard.common.model.DGlobalUrlBlock
import com.artemchep.keyguard.common.model.MatchDetection
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.usecase.AddUrlBlock
import com.artemchep.keyguard.common.usecase.GetUrlBlocks
import com.artemchep.keyguard.common.usecase.RemoveUrlBlockById
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class UrlBlockListStateProducerTest {
    @Test
    fun rowsHoldNoSelectionCollectors() = runTest {
        val screen = object : RememberStateFlowScope by AddStateTestScope(backgroundScope) {
            override fun interceptBackPress(interceptorFlow: Flow<(() -> Unit)?>): () -> Unit = {}
        }
        val blocks = MutableStateFlow(List(99, ::block))
        var rows = emptyList<UrlBlockListState.Item>()
        val states = screen.urlBlockListStateProducer(
            confirmationRouteFactory = ConfirmationRouteFactoryDefault,
            addUrlBlock = object : AddUrlBlock {
                override fun invoke(block: DGlobalUrlBlock) = error("Unexpected add")
            },
            removeUrlBlockById = object : RemoveUrlBlockById {
                override fun invoke(ids: Set<String>) = error("Unexpected removal")
            },
            getUrlBlocks = object : GetUrlBlocks {
                override fun invoke() = blocks
            },
        )
        runCurrent()
        val subscriptions = screen.mutablePersistedFlow("selection") { emptySet<String>() }.subscriptionCount
        val screenSubscriptions = subscriptions.value
        val collection = states.onEach { state ->
            val content = assertNotNull(state.getOrNull()?.content?.getOrNull())
            rows = assertNotNull(content.getOrNull()).items
        }.launchIn(backgroundScope)
        runCurrent()
        val listSubscriptions = subscriptions.value
        // Only the selection bar follows the selection.
        assertEquals(screenSubscriptions + 1, listSubscriptions)
        val oldRow = rows.first().selectableState

        blocks.value = blocks.value + block(99)
        runCurrent()
        assertEquals(100, rows.size)
        assertEquals(listSubscriptions, subscriptions.value)
        val largeListRow = rows.first().selectableState
        // Keep the old UI subscribed even after the next list replaces it.
        val oldUi = largeListRow.launchIn(backgroundScope)
        advanceTimeBy(1_001)
        assertNotNull(largeListRow.value.onLongClick).invoke()
        runCurrent()
        assertTrue(largeListRow.value.selected)
        assertTrue(oldRow.value.selected)

        blocks.value = blocks.value.dropLast(1)
        runCurrent()
        assertEquals(99, rows.size)
        assertEquals(listSubscriptions + 1, subscriptions.value)
        oldUi.cancelAndJoin()
        assertEquals(listSubscriptions, subscriptions.value)
        val currentRow = rows.first().selectableState
        assertTrue(currentRow.value.selected)
        assertNotNull(currentRow.value.onClick).invoke()
        runCurrent()
        assertFalse(currentRow.value.selected)
        assertFalse(largeListRow.value.selected)

        collection.cancelAndJoin()
        assertEquals(screenSubscriptions, subscriptions.value)
    }

    private fun block(index: Int) = DGlobalUrlBlock(
        id = index.toString(),
        name = "Block $index",
        description = "",
        uri = "https://$index.example.com",
        mode = MatchDetection.Host,
        createdDate = Instant.fromEpochMilliseconds(0),
        enabled = true,
        exposed = false,
    )
}
