package com.artemchep.keyguard.feature.filter.list

import com.artemchep.keyguard.common.model.DCipherFilter
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.service.filter.GetCipherFilters
import com.artemchep.keyguard.common.service.filter.RemoveCipherFilterById
import com.artemchep.keyguard.common.service.filter.RenameCipherFilter
import com.artemchep.keyguard.common.service.filter.model.RenameCipherFilterRequest
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.ScreenAppearance
import com.artemchep.keyguard.feature.search.search.searchDebounceMillis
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
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class CipherFiltersListStateProducerTest {
    @Test
    fun searchKeepsSelectionCollectorsUntilTheFiltersChange() = runTest {
        val screen = object : RememberStateFlowScope by AddStateTestScope(backgroundScope) {
            override val appearance = MutableStateFlow(ScreenAppearance.Light)

            override fun interceptBackPress(interceptorFlow: Flow<(() -> Unit)?>): () -> Unit = {}

            override fun interceptKeyEvent(interceptorFlow: Flow<((KeyPress) -> Boolean)?>): () -> Unit = {}
        }
        val filter = DCipherFilter(
            idRaw = 1L,
            icon = null,
            name = "Work",
            filter = emptyMap(),
            createdDate = Instant.fromEpochMilliseconds(0),
            updatedDate = Instant.fromEpochMilliseconds(0),
        )
        val filters = MutableStateFlow(listOf(filter))
        val states = screen.cipherFiltersListStateProducer(
            getCipherFilters = object : GetCipherFilters {
                override fun invoke() = filters
            },
            removeCipherFilterById = object : RemoveCipherFilterById {
                override fun invoke(ids: Set<Long>) = error("Unexpected removal")
            },
            renameCipherFilter = object : RenameCipherFilter {
                override fun invoke(request: RenameCipherFilterRequest) = error("Unexpected rename")
            },
            confirmationRouteFactory = ConfirmationRouteFactoryDefault,
        )
        runCurrent()
        val subscriptions = screen.mutablePersistedFlow("selection") { emptySet<String>() }.subscriptionCount
        val baseline = subscriptions.value
        lateinit var state: CipherFiltersListState
        val collection = states.onEach { state = assertNotNull(it.getOrNull()) }.launchIn(backgroundScope)
        runCurrent()

        fun rows() = assertNotNull(state.content.getOrNull()?.getOrNull()).items

        fun search(query: String) {
            assertNotNull(state.filter.value.query.onChange).invoke(query)
            advanceTimeBy(searchDebounceMillis(query))
            runCurrent()
        }

        val original = rows().single().selectableState
        assertNotNull(original.value.onLongClick).invoke()
        search("Home")
        assertTrue(rows().isEmpty())
        assertEquals(1, state.selection.value?.count)

        search("Work")
        assertSame(original, rows().single().selectableState)
        assertTrue(original.value.selected)

        filters.value = listOf(filter.copy(name = "Office"))
        runCurrent()
        assertTrue(rows().isEmpty())
        search("")
        val replacement = rows().single().selectableState
        assertTrue(replacement.value.selected)
        assertNotNull(replacement.value.onClick).invoke()
        runCurrent()
        assertFalse(replacement.value.selected)
        assertTrue(original.value.selected)

        collection.cancelAndJoin()
        assertEquals(baseline, subscriptions.value)
    }
}
