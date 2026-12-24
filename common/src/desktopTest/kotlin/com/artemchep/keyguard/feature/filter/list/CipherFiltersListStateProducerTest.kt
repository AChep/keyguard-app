package com.artemchep.keyguard.feature.filter.list

import arrow.core.Either
import com.artemchep.keyguard.common.model.DCipherFilter
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.service.filter.GetCipherFilters
import com.artemchep.keyguard.common.service.filter.RemoveCipherFilterById
import com.artemchep.keyguard.common.service.filter.RenameCipherFilter
import com.artemchep.keyguard.common.service.filter.model.RenameCipherFilterRequest
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.filter.CipherFiltersRoute
import com.artemchep.keyguard.feature.filter.view.CipherFilterViewDialogRoute
import com.artemchep.keyguard.feature.filter.view.CipherFilterViewFullRoute
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.home.vault.apple.RecordingNavigationController
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.model.short
import com.artemchep.keyguard.feature.home.vault.screen.content.unusedService
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.ScreenAppearance
import com.artemchep.keyguard.feature.search.list.SearchListTestScreen
import com.artemchep.keyguard.feature.search.list.newSearchListTestScope
import com.artemchep.keyguard.feature.search.search.searchDebounceMillis
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.job
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class CipherFiltersListStateProducerTest {
    @Test
    fun `rows keep the order of the filters`() = runTest {
        val filters = listOf(filter(2L, "Work"), filter(1L, "Banks"))
        val rows = open(filters).settled().rows()
        assertEquals(listOf("2", "1"), rows.map { it.key })
        assertEquals(listOf("Work", "Banks"), rows.map { it.name.text })
        assertEquals(filters, rows.map { it.data })
        assertEquals(VaultItemIcon.TextIcon.short("Work"), rows.first().icon)
    }

    @Test
    fun `search filters the list`() = runTest {
        val screen = open(listOf(filter(2L, "Work"), filter(1L, "Banks")))
        val initial = screen.settled()

        assertNotNull(initial.filter.query.onChange).invoke("bank")
        val row = screen.settled(query = "bank").rows().single()
        assertEquals("1", row.key)
        assertTrue(row.name.spanStyles.isNotEmpty())

        assertNotNull(initial.filter.query.onChange).invoke("zzzz")
        assertEquals(emptyList(), screen.settled(query = "zzzz").rows())
    }

    @Test
    fun `a failure after the first load is shown as an error`() = runTest {
        val filters = flow {
            emit(listOf(filter(1L, "Banks")))
            delay(1000L)
            error("broken")
        }
        // The selection collects the filters too and fails in the scope of the screen.
        val screenScope = backgroundScope +
            SupervisorJob(backgroundScope.coroutineContext.job) +
            CoroutineExceptionHandler { _, _ -> }
        val snapshot = open(filters, screenScope).snapshots.first { it.content.isLeft() }
        assertEquals("broken", assertIs<Either.Left<Throwable>>(snapshot.content).value.message)
    }

    @Test
    fun `a click replaces the detail pane`() = runTest {
        val banks = filter(1L, "Banks")
        val screen = open(listOf(filter(2L, "Work"), banks))
        screen.settled().rows().last().onClick()

        val route = CipherFilterViewFullRoute(args = CipherFilterViewDialogRoute.Args(model = banks))
        assertEquals(
            listOf<NavigationIntent>(
                NavigationIntent.Composite(
                    listOf(
                        NavigationIntent.PopById(CipherFiltersRoute.ROUTER_NAME),
                        NavigationIntent.NavigateToRoute(route),
                    ),
                ),
            ),
            screen.navigation.intents,
        )
    }

    @Test
    fun searchKeepsTheSelectionStateOfTheRows() = runTest {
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

        fun rows() = assertNotNull(state.content.getOrNull()).items

        fun search(query: String) {
            assertNotNull(state.filter.value.query.onChange).invoke(query)
            advanceTimeBy(searchDebounceMillis(query))
            runCurrent()
        }

        // The rows do not follow the selection on their own.
        assertEquals(baseline, subscriptions.value)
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
        assertFalse(original.value.selected)

        collection.cancelAndJoin()
        assertEquals(baseline, subscriptions.value)
    }

    private suspend fun TestScope.open(filters: List<DCipherFilter>) = open(flowOf(filters))

    private suspend fun TestScope.open(
        filters: Flow<List<DCipherFilter>>,
        screenScope: CoroutineScope = backgroundScope,
    ): SearchListTestScreen<CipherFiltersListState, CipherFiltersListState.Item> {
        val navigation = RecordingNavigationController(backgroundScope)
        val flow = newSearchListTestScope("cipher_filter_list", screenScope, navigation)
            .cipherFiltersListStateProducer(
                getCipherFilters = object : GetCipherFilters {
                    override fun invoke() = filters
                },
                removeCipherFilterById = unusedService(),
                renameCipherFilter = unusedService(),
                confirmationRouteFactory = ConfirmationRouteFactoryDefault,
            )
        return SearchListTestScreen(
            navigation = navigation,
            flow = flow,
        )
    }
}

private fun filter(
    id: Long,
    name: String,
) = DCipherFilter(
    idRaw = id,
    icon = null,
    name = name,
    filter = emptyMap(),
    updatedDate = Instant.fromEpochSeconds(0L),
    createdDate = Instant.fromEpochSeconds(0L),
)
