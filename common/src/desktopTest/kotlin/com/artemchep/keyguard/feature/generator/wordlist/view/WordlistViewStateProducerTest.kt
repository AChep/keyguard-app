package com.artemchep.keyguard.feature.generator.wordlist.view

import arrow.core.Either
import com.artemchep.keyguard.common.model.DGeneratorWordlist
import com.artemchep.keyguard.common.usecase.GetWordlistPrimitive
import com.artemchep.keyguard.common.usecase.GetWordlists
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.home.vault.apple.RecordingNavigationController
import com.artemchep.keyguard.feature.home.vault.screen.content.unusedService
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.search.list.SearchListTestScreen
import com.artemchep.keyguard.feature.search.list.newSearchListTestScope
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant

class WordlistViewStateProducerTest {
    @Test
    fun `rows keep the order of the words`() = runTest {
        val rows = open("pear", "apple", "pear").settled().rows()
        assertEquals(listOf("pear", "apple", "pear#1"), rows.map { it.key })
        assertEquals(listOf("pear", "apple", "pear"), rows.map { it.word })
        assertEquals(rows.map { it.word }, rows.map { it.name.text })
    }

    @Test
    fun `search filters the words`() = runTest {
        val screen = open("pear", "apple")
        val initial = screen.settled()
        assertNotNull(initial.filter.query.onChange).invoke("appl")

        val found = screen.settled(query = "appl")
        val row = found.rows().single()
        assertEquals("apple", row.word)
        assertTrue(row.name.spanStyles.isNotEmpty())
        // The rows remember their actions by this instance.
        assertSame(initial.state.wordActions, found.state.wordActions)

        assertNotNull(initial.filter.query.onChange).invoke("zzzz")
        assertEquals(emptyList(), screen.settled(query = "zzzz").rows())
    }

    @Test
    fun `a failure to load is shown as an error`() = runTest {
        val snapshot = open(words = flow { error("broken") }).snapshots.first()
        assertEquals("broken", assertIs<Either.Left<Throwable>>(snapshot.content).value.message)
    }

    @Test
    fun `the toolbar and the words have their actions`() = runTest {
        val state = open("pear").settled().state
        val header = assertNotNull(state.wordlist.value)
        assertEquals("Fruits", header.wordlist.name)
        assertEquals(listOf("wordlist.edit", "wordlist.delete"), header.actions.ids())
        assertEquals(listOf("wordlist.word.edit", "wordlist.word.delete"), state.wordActions("pear").ids())
    }

    @Test
    fun `the screen closes once the wordlist is gone`() = runTest {
        val wordlists = MutableStateFlow(listOf(wordlist))
        val screen = open(words = flowOf(listOf("pear")), wordlists = wordlists)
        val state = screen.settled().state
        runCurrent()
        assertEquals(emptyList(), screen.navigation.intents.toList())

        wordlists.value = emptyList()
        runCurrent()
        assertEquals(null, state.wordlist.value)
        assertEquals(
            listOf<NavigationIntent>(NavigationIntent.PopById(SCREEN, exclusive = false)),
            screen.navigation.intents,
        )
    }

    private suspend fun TestScope.open(vararg words: String) = open(words = flowOf(words.asList()))

    private suspend fun TestScope.open(
        words: Flow<List<String>>,
        wordlists: Flow<List<DGeneratorWordlist>> = MutableStateFlow(listOf(wordlist)),
    ): SearchListTestScreen<WordlistViewState, WordlistViewState.Item> {
        val navigation = RecordingNavigationController(backgroundScope)
        val flow = newSearchListTestScope(SCREEN, backgroundScope, navigation)
            .wordlistViewStateProducer(
                args = WordlistViewRoute.Args(wordlistId = wordlist.idRaw),
                editWordlist = unusedService(),
                editWordlistWords = unusedService(),
                removeWordlistById = unusedService(),
                getWordlists = object : GetWordlists {
                    override fun invoke() = wordlists
                },
                getWordlistPrimitive = object : GetWordlistPrimitive {
                    override fun invoke(id: Long) = words.also { assertEquals(wordlist.idRaw, id) }
                },
                confirmationRouteFactory = ConfirmationRouteFactoryDefault,
            )
        return SearchListTestScreen(
            navigation = navigation,
            flow = flow,
        )
    }

    private companion object {
        const val SCREEN = "wordlist_view"

        val wordlist = DGeneratorWordlist(
            idRaw = 7L,
            name = "Fruits",
            wordCount = 2L,
            createdDate = Instant.fromEpochSeconds(0L),
        )
    }
}

private fun List<ContextItem>.ids() = filterIsInstance<FlatItemAction>().map { it.id }
