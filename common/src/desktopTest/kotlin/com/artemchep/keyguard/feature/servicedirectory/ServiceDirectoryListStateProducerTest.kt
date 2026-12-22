package com.artemchep.keyguard.feature.servicedirectory

import arrow.core.Either
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.justdeleteme.JustDeleteMeService
import com.artemchep.keyguard.common.service.justdeleteme.JustDeleteMeServiceInfo
import com.artemchep.keyguard.common.service.justgetmydata.JustGetMyDataService
import com.artemchep.keyguard.common.service.justgetmydata.JustGetMyDataServiceInfo
import com.artemchep.keyguard.common.service.passkey.PassKeyServiceInfo
import com.artemchep.keyguard.common.service.twofa.TwoFaServiceInfo
import com.artemchep.keyguard.common.usecase.GetPasskeys
import com.artemchep.keyguard.common.usecase.GetTwoFa
import com.artemchep.keyguard.feature.favicon.FaviconUrl
import com.artemchep.keyguard.feature.home.vault.apple.RecordingNavigationController
import com.artemchep.keyguard.feature.home.vault.util.AlphabeticalSortMinItemsSize
import com.artemchep.keyguard.feature.justdeleteme.directory.JustDeleteMeServiceViewDialogRoute
import com.artemchep.keyguard.feature.justdeleteme.directory.JustDeleteMeServiceViewFullRoute
import com.artemchep.keyguard.feature.justdeleteme.directory.JustDeleteMeServicesRoute
import com.artemchep.keyguard.feature.justdeleteme.directory.justDeleteMeServiceListStateProducer
import com.artemchep.keyguard.feature.justgetdata.directory.JustGetMyDataServicesRoute
import com.artemchep.keyguard.feature.justgetdata.directory.JustGetMyDataViewDialogRoute
import com.artemchep.keyguard.feature.justgetdata.directory.JustGetMyDataViewFullRoute
import com.artemchep.keyguard.feature.justgetdata.directory.justGetMyDataListStateProducer
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.passkeys.directory.PasskeysServiceViewDialogRoute
import com.artemchep.keyguard.feature.passkeys.directory.PasskeysServiceViewFullRoute
import com.artemchep.keyguard.feature.passkeys.directory.PasskeysServicesRoute
import com.artemchep.keyguard.feature.passkeys.directory.passkeysServiceListStateProducer
import com.artemchep.keyguard.feature.search.list.SearchListTestScreen
import com.artemchep.keyguard.feature.search.list.newSearchListTestScope
import com.artemchep.keyguard.feature.tfa.directory.TwoFaServiceViewDialogRoute
import com.artemchep.keyguard.feature.tfa.directory.TwoFaServiceViewFullRoute
import com.artemchep.keyguard.feature.tfa.directory.TwoFaServicesRoute
import com.artemchep.keyguard.feature.tfa.directory.twoFaServiceListStateProducer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Every test runs against each of the directories that share the producer. */
class ServiceDirectoryListStateProducerTest {
    @Test
    fun `a short list is sorted and has no sections`() = forEachDirectory { directory ->
        val screen = open(directory, services("beta", "Alpha", "gamma"))
        val rows = screen.settled().rows()
        assertEquals(listOf("Alpha", "beta", "gamma"), rows.map { it.title })
        assertEquals(emptyList(), rows.sections())
    }

    @Test
    fun `sections start at the minimum number of items`() = forEachDirectory { directory ->
        val names = List(AlphabeticalSortMinItemsSize) { index ->
            val letter = if (index % 2 == 0) "A" else "B"
            letter + index.toString().padStart(2, '0')
        }

        val shortRows = open(directory, services(names.dropLast(1))).settled().rows()
        assertEquals(emptyList(), shortRows.sections())

        val rows = open(directory, services(names)).settled().rows()
        assertEquals(listOf("A", "B"), rows.sections().map { it.title })
        assertEquals(names.sorted(), rows.contents().map { it.title })
        // A section goes before the first of its rows.
        assertEquals(listOf("A", "A00"), rows.take(2).map { it.title })
        assertEquals(rows.size, rows.map { it.key }.toSet().size)
    }

    @Test
    fun `repeated services get unique keys`() = forEachDirectory { directory ->
        val service = Service(id = "id-same", name = "Same")
        val rows = open(directory, listOf(service, service)).settled().rows()
        val key = directory.keyOf(service)
        assertEquals(listOf(key, "$key#1"), rows.map { it.key })
    }

    @Test
    fun `rows show the icon of the service`() = forEachDirectory { directory ->
        val service = Service(id = "id-alpha", name = "Alpha")
        val row = open(directory, listOf(service)).settled().rows().contents().single()
        assertEquals(FaviconUrl(url = directory.faviconUrlOf(service)), row.favicon)
    }

    @Test
    fun `search filters the list and highlights the match`() = forEachDirectory { directory ->
        val screen = open(directory, services("Alpha", "Beta", "Alphabet"))
        val initial = screen.settled()
        assertTrue(initial.rows().contents().all { it.name.spanStyles.isEmpty() })

        assertNotNull(initial.filter.query.onChange).invoke("alph")
        val found = screen.settled(query = "alph")
        assertEquals(setOf("Alpha", "Alphabet"), found.rows().map { it.title }.toSet())
        assertTrue(found.rows().contents().all { it.name.spanStyles.isNotEmpty() })
        assertNotEquals(initial.filter.revision, found.filter.revision)

        assertNotNull(found.filter.query.onChange).invoke("")
        val cleared = screen.settled(query = "")
        assertEquals(3, cleared.rows().size)
        assertEquals(initial.filter.revision, cleared.filter.revision)
    }

    @Test
    fun `search without a match gives an empty list`() = forEachDirectory { directory ->
        val screen = open(directory, services("Alpha"))
        assertNotNull(screen.settled().filter.query.onChange).invoke("zzzz")
        assertEquals(emptyList(), screen.settled(query = "zzzz").rows())
    }

    @Test
    fun `a failure to load is shown as an error`() = forEachDirectory { directory ->
        val cause = IllegalStateException("broken")
        val screen = open(directory) { throw cause }
        val snapshot = screen.snapshots.first()
        assertEquals("broken", assertIs<Either.Left<Throwable>>(snapshot.content).value.message)
    }

    @Test
    fun `a click replaces the detail pane`() = forEachDirectory { directory ->
        val service = Service(id = "id-beta", name = "Beta")
        val screen = open(directory, services("Alpha") + service)
        val row = screen.settled().rows().contents().single { it.title == "Beta" }
        row.onClick()
        assertEquals(
            listOf<NavigationIntent>(
                NavigationIntent.Composite(
                    listOf(
                        NavigationIntent.PopById(directory.routerId),
                        NavigationIntent.NavigateToRoute(directory.detailRoute(service)),
                    ),
                ),
            ),
            screen.navigation.intents,
        )
    }

    private fun forEachDirectory(block: suspend TestScope.(Directory) -> Unit) {
        directories.forEach { directory ->
            runTest {
                try {
                    block(directory)
                } catch (e: AssertionError) {
                    throw AssertionError("${directory.routerId}: ${e.message}", e)
                }
            }
        }
    }

    private suspend fun TestScope.open(
        directory: Directory,
        services: List<Service>,
    ) = open(directory) { services }

    private suspend fun TestScope.open(
        directory: Directory,
        load: IO<List<Service>>,
    ): SearchListTestScreen<ServiceDirectoryListState<*>, ServiceDirectoryItem<*>> {
        val navigation = RecordingNavigationController(backgroundScope)
        val scope = newSearchListTestScope(directory.routerId, backgroundScope, navigation)
        return SearchListTestScreen(
            navigation = navigation,
            flow = directory.produce(scope, load),
        )
    }
}

private data class Service(
    val id: String,
    val name: String,
) {
    val url get() = "https://$id.example.com"

    val documentation get() = "https://docs.$id.example.com"
}

private fun services(vararg names: String) = services(names.asList())

private fun services(names: List<String>) = names.map { Service(id = "id-$it", name = it) }

private val ServiceDirectoryItem<*>.title
    get() = when (this) {
        is ServiceDirectoryItem.Section -> name
        is ServiceDirectoryItem.Content -> name.text
    }

private fun List<ServiceDirectoryItem<*>>.sections() = filterIsInstance<ServiceDirectoryItem.Section>()

private fun List<ServiceDirectoryItem<*>>.contents() = filterIsInstance<ServiceDirectoryItem.Content<*>>()

private class Directory(
    val routerId: String,
    val keyOf: (Service) -> String,
    val faviconUrlOf: (Service) -> String,
    val detailRoute: (Service) -> Route,
    val produce: suspend RememberStateFlowScope.(IO<List<Service>>) -> Flow<Loadable<ServiceDirectoryListState<*>>>,
)

private fun Service.toJustDeleteMe() = JustDeleteMeServiceInfo(name = name, url = url)

private fun Service.toJustGetMyData() = JustGetMyDataServiceInfo(name = name, url = url)

private fun Service.toPassKey() = PassKeyServiceInfo(
    id = id,
    name = name,
    domain = "$id.example.com",
    setup = url,
    documentation = documentation,
)

private fun Service.toTwoFa() = TwoFaServiceInfo(
    name = name,
    domain = "$id.example.com",
    url = url,
    documentation = documentation,
)

private val directories = listOf(
    Directory(
        routerId = JustDeleteMeServicesRoute.ROUTER_NAME,
        keyOf = Service::name,
        faviconUrlOf = Service::url,
        detailRoute = {
            JustDeleteMeServiceViewFullRoute(
                args = JustDeleteMeServiceViewDialogRoute.Args(justDeleteMe = it.toJustDeleteMe()),
            )
        },
        produce = { load ->
            val service = object : JustDeleteMeService {
                override fun get(): IO<List<JustDeleteMeServiceInfo>> = { load().map { it.toJustDeleteMe() } }
            }
            justDeleteMeServiceListStateProducer(service)
        },
    ),
    Directory(
        routerId = JustGetMyDataServicesRoute.ROUTER_NAME,
        keyOf = Service::name,
        faviconUrlOf = Service::url,
        detailRoute = {
            JustGetMyDataViewFullRoute(
                args = JustGetMyDataViewDialogRoute.Args(model = it.toJustGetMyData()),
            )
        },
        produce = { load ->
            val service = object : JustGetMyDataService {
                override fun get(): IO<List<JustGetMyDataServiceInfo>> = { load().map { it.toJustGetMyData() } }
            }
            justGetMyDataListStateProducer(service)
        },
    ),
    Directory(
        routerId = PasskeysServicesRoute.ROUTER_NAME,
        keyOf = Service::id,
        faviconUrlOf = Service::documentation,
        detailRoute = {
            PasskeysServiceViewFullRoute(
                args = PasskeysServiceViewDialogRoute.Args(model = it.toPassKey()),
            )
        },
        produce = { load ->
            val getPasskeys = object : GetPasskeys {
                override fun invoke(): IO<List<PassKeyServiceInfo>> = { load().map { it.toPassKey() } }
            }
            passkeysServiceListStateProducer(getPasskeys)
        },
    ),
    Directory(
        routerId = TwoFaServicesRoute.ROUTER_NAME,
        keyOf = Service::name,
        faviconUrlOf = Service::documentation,
        detailRoute = {
            TwoFaServiceViewFullRoute(
                args = TwoFaServiceViewDialogRoute.Args(model = it.toTwoFa()),
            )
        },
        produce = { load ->
            val getTwoFa = object : GetTwoFa {
                override fun invoke(): IO<List<TwoFaServiceInfo>> = { load().map { it.toTwoFa() } }
            }
            twoFaServiceListStateProducer(getTwoFa)
        },
    ),
)
