package com.artemchep.keyguard.feature.localizationcontributors.directory

import arrow.core.Either
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.localizationcontributors.LocalizationContributor
import com.artemchep.keyguard.common.service.localizationcontributors.LocalizationContributorsService
import com.artemchep.keyguard.feature.favicon.PictureUrl
import com.artemchep.keyguard.feature.home.vault.apple.RecordingNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.search.list.SearchListTestScreen
import com.artemchep.keyguard.feature.search.list.newSearchListTestScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LocalizationContributorsListStateProducerTest {
    @Test
    fun `rows keep the order of the contributors`() = runTest {
        val screen = open(
            contributor("zoe", score = 30),
            contributor("adam", score = 20),
            contributor("zoe", score = 10),
        )
        val rows = screen.settled().rows()
        assertEquals(listOf("zoe", "adam", "zoe#1"), rows.map { it.key })
        assertEquals(listOf("Name zoe", "Name adam", "Name zoe"), rows.map { it.name.text })
        assertEquals(listOf(30, 20, 10), rows.map { it.score })
        assertEquals(listOf(0, 1, 2), rows.map { it.index })
    }

    @Test
    fun `search keeps the rank of a contributor`() = runTest {
        val screen = open(contributor("zoe"), contributor("adam"), contributor("ada"))
        val initial = screen.settled()

        assertNotNull(initial.filter.query.onChange).invoke("adam")
        val row = screen.settled(query = "adam").rows().single()
        assertEquals("adam", row.key)
        assertEquals(1, row.index)
        assertTrue(row.name.spanStyles.isNotEmpty())

        assertNotNull(initial.filter.query.onChange).invoke("")
        assertEquals(initial.rows().map { it.key }, screen.settled().rows().map { it.key })
    }

    @Test
    fun `search without a match gives an empty list`() = runTest {
        val screen = open(contributor("zoe"))
        assertNotNull(screen.settled().filter.query.onChange).invoke("qqqq")
        assertEquals(emptyList(), screen.settled(query = "qqqq").rows())
    }

    @Test
    fun `a failure to load is shown as an error`() = runTest {
        val cause = IllegalStateException("broken")
        val snapshot = open { throw cause }.snapshots.first()
        assertEquals("broken", assertIs<Either.Left<Throwable>>(snapshot.content).value.message)
    }

    @Test
    fun `a click opens the profile of the contributor`() = runTest {
        val screen = open(contributor("zoe"), contributor("adam"))
        assertNotNull(screen.settled().rows().last().onClick).invoke()
        assertEquals(
            listOf<NavigationIntent>(NavigationIntent.NavigateToBrowser("https://crowdin.com/profile/adam")),
            screen.navigation.intents,
        )
    }

    private suspend fun TestScope.open(vararg contributors: LocalizationContributor) = open { contributors.asList() }

    private suspend fun TestScope.open(
        load: IO<List<LocalizationContributor>>,
    ): SearchListTestScreen<LocalizationContributorsListState, LocalizationContributorsListState.Item> {
        val navigation = RecordingNavigationController(backgroundScope)
        val service = object : LocalizationContributorsService {
            override fun get() = load
        }
        val flow = newSearchListTestScope("localization_contributors_list", backgroundScope, navigation)
            .localizationContributorsListStateProducer(service)
        return SearchListTestScreen(
            navigation = navigation,
            flow = flow,
        )
    }
}

private fun contributor(
    username: String,
    score: Int = 0,
) = LocalizationContributor(
    user = LocalizationContributor.User(
        username = username,
        fullName = "Name $username",
        avatarUrl = PictureUrl("https://example.com/$username.png"),
    ),
    translated = score,
    target = 0,
    approved = 0,
    voted = 0,
    positiveVotes = 0,
    negativeVotes = 0,
    winning = 0,
)
