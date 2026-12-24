package com.artemchep.keyguard.ui.selection

import com.artemchep.keyguard.common.model.DGeneratorHistory
import com.artemchep.keyguard.common.model.DGeneratorWordlist
import com.artemchep.keyguard.common.model.DGlobalUrlBlock
import com.artemchep.keyguard.common.model.DGlobalUrlOverride
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.GetPasswordResult
import com.artemchep.keyguard.common.model.MatchDetection
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.service.backup.FixedDateFormatter
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetGeneratorHistory
import com.artemchep.keyguard.common.usecase.GetUrlBlocks
import com.artemchep.keyguard.common.usecase.GetUrlOverrides
import com.artemchep.keyguard.common.usecase.GetWordlists
import com.artemchep.keyguard.common.usecase.NumberFormatter
import com.artemchep.keyguard.feature.attachments.SelectableItemState
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.generator.history.GeneratorHistoryItem
import com.artemchep.keyguard.feature.generator.history.generatorHistoryStateProducer
import com.artemchep.keyguard.feature.generator.wordlist.list.wordlistListStateProducer
import com.artemchep.keyguard.feature.home.vault.model.VaultPasswordHistoryItem
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewPasswordHistoryState
import com.artemchep.keyguard.feature.home.vault.screen.content.unusedService
import com.artemchep.keyguard.feature.home.vault.screen.vaultViewPasswordHistoryScreenStateProducer
import com.artemchep.keyguard.feature.search.list.newSearchListTestScope
import com.artemchep.keyguard.feature.urlblock.urlBlockListStateProducer
import com.artemchep.keyguard.feature.urloverride.urlOverrideListStateProducer
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.Selection
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class SelectableListsTest {
    @Test
    fun `url blocks report a selected row`() = runTest {
        assertReportsSelectedRow(SelectableLists(this).urlBlocks(SIZE))
    }

    @Test
    fun `url overrides report a selected row`() = runTest {
        assertReportsSelectedRow(SelectableLists(this).urlOverrides(SIZE))
    }

    @Test
    fun `generator history reports a selected row`() = runTest {
        assertReportsSelectedRow(SelectableLists(this).generatorHistory(SIZE))
    }

    /** The Apple bridge reads the rows when the list changes and never subscribes to them. */
    private fun TestScope.assertReportsSelectedRow(lists: Flow<SelectableList>) {
        val screen = SelectableScreen(this, lists)
        assertEquals(SIZE, screen.list.rows.size)
        // Rows used to stop following the selection after a second.
        advanceTimeBy(1_001)

        assertNotNull(screen.list.rows[1]().onLongClick).invoke()
        runCurrent()
        assertEquals(listOf(1), screen.selectedRows, "when the list changed")
        assertEquals(true, screen.list.rows[1]().selected)
        assertEquals(SIZE, screen.list.rows.count { it().selecting })
    }

    @Test
    fun `url overrides have a selection bar`() = runTest {
        val screen = SelectableScreen(this, SelectableLists(this).urlOverrides(3))
        assertSelectionBar(
            screen = screen,
            keys = listOf("0", "1", "2"),
            titles = listOf("Item 0", "Item 1", "Item 2"),
            texts = listOf("command 0 ← regex 0", "command 1 ← regex 1", "command 2 ← regex 2"),
            actions = listOf("urlOverride.selection.delete"),
        )
    }

    @Test
    fun `wordlists have a selection bar`() = runTest {
        val screen = SelectableScreen(this, SelectableLists(this).wordlists(3))
        assertNull(screen.list.selection)
        screen.toggle(0)
        assertEquals(
            listOf("wordlist.selection.edit", "wordlist.selection.delete"),
            screen.selection.actionIds(),
        )
        screen.clear()

        assertSelectionBar(
            screen = screen,
            keys = listOf("0", "1", "2"),
            titles = listOf("Item 0", "Item 1", "Item 2"),
            texts = screen.list.texts,
            actions = listOf("wordlist.selection.delete"),
        )
    }

    @Test
    fun `password history has a selection bar in the order of the list`() = runTest {
        val screen = SelectableScreen(this, SelectableLists(this).passwordHistory(3))
        val keys = List(3) { "Item $it|timestamp=${EPOCH + it.days}" }.reversed()
        assertSelectionBar(
            screen = screen,
            keys = keys,
            titles = listOf("Item 2", "Item 1", "Item 0"),
            texts = List(3) { FixedDateFormatter.formatDateTime(EPOCH) },
            actions = listOf("passwordHistory.selection.remove"),
        )
    }

    /** Expects three rows, all of them not selected. */
    private fun assertSelectionBar(
        screen: SelectableScreen,
        keys: List<String>,
        titles: List<String>,
        texts: List<String>,
        actions: List<String>,
    ) {
        assertNull(screen.list.selection)

        screen.toggle(2)
        screen.toggle(0)
        assertEquals(2, screen.selection.count)
        assertEquals(actions, screen.selection.actionIds())
        val items = assertNotNull(screen.selection.items).invoke()
        assertEquals(listOf(keys[0], keys[2]), items.map { it.key })
        assertEquals(listOf(titles[0], titles[2]), items.map { it.title })
        assertEquals(listOf<String?>(texts[0], texts[2]), items.map { it.text })

        screen.act { assertNotNull(onSelectAll).invoke() }
        assertEquals(3, screen.selection.count)
        assertNull(screen.selection.onSelectAll)
        assertEquals(listOf(0, 1, 2), screen.selectedRows)

        screen.act { assertNotNull(onDeselect).invoke(keys[1]) }
        assertEquals(2, screen.selection.count)
        assertEquals(listOf(0, 2), screen.selectedRows)
        assertNotNull(screen.selection.onSelectAll)

        screen.clear()
        assertNull(screen.list.selection)
        assertEquals(emptyList(), screen.selectedRows)
    }

    private companion object {
        /** Lists used to treat 100 rows and more in a different way. */
        const val SIZE = 100
    }
}

/** The lists of the real producers. */
private class SelectableLists(private val testScope: TestScope) {
    suspend fun urlBlocks(size: Int) = scope("urlblock_list")
        .urlBlockListStateProducer(
            confirmationRouteFactory = ConfirmationRouteFactoryDefault,
            addUrlBlock = unusedService(),
            removeUrlBlockById = unusedService(),
            getUrlBlocks = object : GetUrlBlocks {
                override fun invoke() = flowOf(List(size, ::urlBlock))
            },
        )
        .map { loadable ->
            val content = assertNotNull(loadable.getOrNull()?.content?.getOrNull()?.getOrNull())
            SelectableList(content.selection, content.items.map { row(it.selectableState) })
        }

    suspend fun urlOverrides(size: Int) = scope("urloverride_list")
        .urlOverrideListStateProducer(
            confirmationRouteFactory = ConfirmationRouteFactoryDefault,
            addUrlOverride = unusedService(),
            removeUrlOverrideById = unusedService(),
            getUrlOverrides = object : GetUrlOverrides {
                override fun invoke() = flowOf(List(size, ::urlOverride))
            },
            executeCommand = unusedService(),
        )
        .map { loadable ->
            val content = assertNotNull(loadable.getOrNull()?.content?.getOrNull()?.getOrNull())
            SelectableList(content.selection, content.items.map { row(it.selectableState) })
        }

    suspend fun generatorHistory(size: Int) = scope("generator_history")
        .generatorHistoryStateProducer(
            getGeneratorHistory = object : GetGeneratorHistory {
                override fun invoke() = flowOf(List(size, ::generatorHistoryItem))
            },
            removeGeneratorHistory = unusedService(),
            removeGeneratorHistoryById = unusedService(),
            keyPairExport = unusedService(),
            publicKeyExport = unusedService(),
            privateKeyExport = unusedService(),
            gpgKeyExport = unusedService(),
            gpgPublicKeyExport = unusedService(),
            gpgPrivateKeyExport = unusedService(),
            dateFormatter = FixedDateFormatter,
            clipboardService = unusedService(),
            confirmationRouteFactory = ConfirmationRouteFactoryDefault,
        )
        .map { loadable ->
            val state = assertNotNull(loadable.getOrNull())
            val rows = state.items.filterIsInstance<GeneratorHistoryItem.Value>()
            SelectableList(state.selection, rows.map { row(it.selectableState) })
        }

    suspend fun wordlists(size: Int) = scope("wordlist_list")
        .wordlistListStateProducer(
            addWordlist = unusedService(),
            editWordlist = unusedService(),
            removeWordlistById = unusedService(),
            getWordlists = object : GetWordlists {
                override fun invoke() = flowOf(List(size, ::wordlist))
            },
            numberFormatter = object : NumberFormatter {
                override fun formatNumber(number: Int) = number.toString()

                override suspend fun formatCompactNumber(number: Long) = error("Unexpected")
            },
            confirmationRouteFactory = ConfirmationRouteFactoryDefault,
        )
        .map { loadable ->
            val content = assertNotNull(loadable.getOrNull()?.content?.getOrNull()?.getOrNull())
            SelectableList(
                selection = content.selection,
                rows = content.items.map { row(it.selectableState) },
                texts = content.items.map { it.counter },
            )
        }

    suspend fun passwordHistory(size: Int) = scope("vault_password_history")
        .vaultViewPasswordHistoryScreenStateProducer(
            getCanWrite = object : GetCanWrite {
                override fun invoke() = flowOf(true)
            },
            getAccounts = unusedService(),
            getCiphers = object : GetCiphers {
                override fun invoke() = flowOf(listOf(cipher(size)))
            },
            cipherRemovePasswordHistory = unusedService(),
            cipherRemovePasswordHistoryById = unusedService(),
            clipboardService = unusedService(),
            dateFormatter = FixedDateFormatter,
            confirmationRouteFactory = ConfirmationRouteFactoryDefault,
            itemId = CIPHER_ID,
        )
        .map { state ->
            val content = state.content as VaultViewPasswordHistoryState.Content.Cipher
            SelectableList(
                selection = content.selection,
                rows = content.items.map { item ->
                    item as VaultPasswordHistoryItem.Value
                    {
                        SelectableItemState(
                            selecting = item.selecting,
                            selected = item.selected,
                            onClick = item.onClick,
                            onLongClick = item.onLongClick,
                        )
                    }
                },
            )
        }

    private fun scope(name: String) = newSearchListTestScope(name, testScope.backgroundScope)
}

private class SelectableList(
    val selection: Selection?,
    /** Each reads the current state of a row. */
    val rows: List<() -> SelectableItemState>,
    val texts: List<String> = emptyList(),
)

private fun row(state: StateFlow<SelectableItemState>): () -> SelectableItemState = { state.value }

@OptIn(ExperimentalCoroutinesApi::class)
private class SelectableScreen(
    private val scope: TestScope,
    lists: Flow<SelectableList>,
) {
    lateinit var list: SelectableList

    /** The selected rows, read once per [list] when it arrived. */
    lateinit var selectedRows: List<Int>

    val selection get() = assertNotNull(list.selection)

    init {
        lists
            .onEach { next ->
                list = next
                selectedRows = next.rows.indices.filter { next.rows[it]().selected }
            }
            .launchIn(scope.backgroundScope)
        scope.runCurrent()
    }

    fun toggle(index: Int) {
        val state = list.rows[index]()
        assertNotNull(state.onClick ?: state.onLongClick).invoke()
        scope.runCurrent()
    }

    fun act(block: Selection.() -> Unit) {
        selection.block()
        scope.runCurrent()
    }

    fun clear() = act { assertNotNull(onClear).invoke() }
}

private fun Selection.actionIds() = actions.filterIsInstance<FlatItemAction>().map { it.id }

private const val CIPHER_ID = "cipher"

private val EPOCH = Instant.fromEpochSeconds(0L)

private fun urlBlock(index: Int) = DGlobalUrlBlock(
    id = "$index",
    name = "Item $index",
    description = "",
    uri = "https://$index.example.com",
    mode = MatchDetection.Host,
    createdDate = EPOCH,
    enabled = true,
    exposed = false,
)

private fun urlOverride(index: Int) = DGlobalUrlOverride(
    id = "$index",
    name = "Item $index",
    regex = "regex $index".toRegex(),
    command = "command $index",
    createdDate = EPOCH,
    enabled = true,
)

private fun generatorHistoryItem(index: Int) = DGeneratorHistory(
    id = "$index",
    value = GetPasswordResult.Value("Item $index"),
    createdDate = EPOCH,
    isPassword = true,
    isUsername = false,
    isEmailRelay = false,
    isSshKey = false,
    isGpgKey = false,
)

private fun wordlist(index: Int) = DGeneratorWordlist(
    idRaw = index.toLong(),
    name = "Item $index",
    wordCount = index.toLong(),
    createdDate = EPOCH,
)

private fun cipher(size: Int) = createSecret(
    id = CIPHER_ID,
    passwordHistory = List(size) { index ->
        DSecret.Login.PasswordHistory(
            password = "Item $index",
            lastUsedDate = EPOCH + index.days,
        )
    },
)
