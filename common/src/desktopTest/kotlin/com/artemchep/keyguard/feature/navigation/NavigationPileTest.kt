package com.artemchep.keyguard.feature.navigation

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.clipboard.ClipboardEventBus
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.usecase.GetScreenState
import com.artemchep.keyguard.common.usecase.PutScreenState
import com.artemchep.keyguard.common.usecase.ShowMessage
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.feature.navigation.state.ScreenAppearance
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.platform.WindowId
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The lifecycle of the entries of a [NavigationPile]: what it creates,
 * when it destroys, and what a restored pile starts with.
 */
@OptIn(ExperimentalCoroutinesApi::class)
// One function per scenario.
@Suppress("TooManyFunctions")
class NavigationPileTest {
    private val hostJob = SupervisorJob()
    private val hostScope = CoroutineScope(hostJob + Dispatchers.Unconfined)

    /** The entries of a pile are children of the host job. */
    private val liveChildren: Int
        get() = hostJob.children.count()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @AfterTest
    fun tearDown() {
        hostScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `quitting waits for all committed draft cleanups and disposal cancels the close`() {
        val host = NavigationHost()
        val pending = mutableListOf<() -> Unit>()
        var closed = 0
        repeat(2) { host.exitPrompt.commit { done -> pending += done } }
        host.requestExit { closed++ }
        pending[1]()
        assertEquals(0, closed)
        pending[0]()
        assertEquals(1, closed)

        host.exitPrompt.commit { done -> pending += done }
        host.requestExit { closed++ }
        host.exitPrompt.dispose()
        pending.last()()
        assertEquals(1, closed)
    }

    @Test
    fun `a covered editor only discards after all guards and the final validation agree`() {
        val host = ExitPrompt()
        var valid = true
        var discarded = 0
        var closed = 0
        val first: ExitGuard = { vote ->
            vote.onCommit { done ->
                discarded++
                done()
            }
            vote.present(vote)
        }
        val second: ExitGuard = { it.present(it) }
        fun leave() = listOf(first, second).requestExit(host, { valid }) { closed++ }
        leave()
        val stale = requireNotNull(host.question)
        stale(true)
        stale(true)
        requireNotNull(host.question)(false)
        assertEquals(0, discarded)
        leave()
        requireNotNull(host.question)(true)
        valid = false
        requireNotNull(host.question)(true)
        assertEquals(0, discarded)
        valid = true
        leave()
        repeat(2) { requireNotNull(host.question)(true) }
        assertEquals(1, discarded)
        assertEquals(1, closed)
    }

    @Test
    fun `only actual removal asks and cancelling or answering twice leaves a coherent stack`() {
        val pile = pile()
        pile.dispatch(NavigationIntent.NavigateToRoute(ItemRoute("draft")))
        val draft = pile.value.last().value.last() as NavigationEntryImpl
        val replies = mutableListOf<(Boolean) -> Unit>()
        draft.guardExit { replies += it }
        pile.dispatch(NavigationIntent.NavigateToRoute(ItemRoute("picker")))
        pile.dispatch(NavigationIntent.Pop)
        assertTrue(replies.isEmpty())
        pile.dispatch(NavigationIntent.Pop)
        assertFalse(draft.isDestroyed)
        replies.single()(false)
        replies.single()(true)
        assertFalse(draft.isDestroyed)
        pile.dispatch(NavigationIntent.PopById(draft.id, exclusive = false))
        assertEquals(2, replies.size)
        replies.last()(true)
        assertTrue(draft.isDestroyed)
    }

    @Test
    fun `guarded composite commits all at once and stale approvals cannot overwrite a new stack`() {
        val pile = pile()
        pile.dispatch(NavigationIntent.NavigateToRoute(ItemRoute("draft")))
        val draft = pile.value.last().value.last() as NavigationEntryImpl
        val replies = mutableListOf<(Boolean) -> Unit>()
        draft.guardExit { replies += it }
        val before = pile.value
        val composite = NavigationIntent.Composite(
            listOf(NavigationIntent.Pop, NavigationIntent.NavigateToRoute(ItemRoute("replacement"))),
        )
        pile.dispatch(composite)
        assertSame(before, pile.value)
        pile.dispatch(NavigationIntent.NavigateToRoute(ItemRoute("picker")))
        replies.single()(true)
        assertEquals(3, pile.value.last().value.size)
        pile.dispatch(NavigationIntent.Pop)
        pile.dispatch(composite)
        replies.last()(true)
        assertTrue(draft.isDestroyed)
        assertEquals(2, pile.value.last().value.size)
    }

    @Test
    fun `root replacement consults a nested editor and cancellation keeps both owners`() {
        val pile = pile()
        val root = pile.entry(ROUTER_ID)
        val nested = root.getOrCreate("nested") { pile() }
        val child = nested.entry(ROUTER_ID) as NavigationEntryImpl
        var calls = 0
        val release = child.guardExit { calls++; it(false) }
        pile.dispatch(NavigationIntent.ReplaceRoot(ItemRoute("new")))
        assertEquals(1, calls)
        assertFalse(root.isDestroyed)
        release()
        pile.dispatch(NavigationIntent.ReplaceRoot(ItemRoute("new")))
        assertTrue(root.isDestroyed)
    }

    @Test
    fun `a composite that goes to the parent creates no entry`() {
        val pile = pile()
        val before = liveChildren
        val value = pile.value

        val intent = NavigationIntent.Composite(
            listOf(
                NavigationIntent.NavigateToRoute(ItemRoute("a")),
                NavigationIntent.NavigateToRoute(ItemRoute("b")),
                NavigationIntent.NavigateToBrowser("https://example.com"),
            ),
        )
        assertSame(intent, pile.dispatch(intent))

        assertEquals(before, liveChildren)
        assertSame(value, pile.value)
    }

    @Test
    fun `a reduction that empties the router creates no entry and changes nothing`() {
        val pile = pile()
        val root = pile.entry(ROUTER_ID)
        val before = liveChildren
        val value = pile.value

        // The new entry exists only in the discarded result.
        val intent = NavigationIntent.Composite(
            listOf(
                NavigationIntent.NavigateToRoute(ItemRoute("a")),
                NavigationIntent.PopById(ROUTER_ID, exclusive = false),
            ),
        )
        assertEquals(NavigationIntent.Pop, pile.dispatch(intent))

        assertEquals(before, liveChildren)
        assertSame(value, pile.value)
        assertSame(root, pile.entry(ROUTER_ID))
        assertFalse(root.isDestroyed)
    }

    @Test
    fun `a popped entry leaves nothing behind in the parent job`() {
        val pile = pile()
        val before = liveChildren

        assertNull(pile.dispatch(NavigationIntent.NavigateToRoute(ItemRoute("a"))))
        val entry = pile.value.last().value.last()
        assertEquals(before + 1, liveChildren)

        assertNull(pile.dispatch(NavigationIntent.Pop))

        assertTrue(entry.isDestroyed)
        assertEquals(before, liveChildren)
    }

    @Test
    fun `an entry replaced by a new one with the same id is destroyed`() {
        val pile = pile()
        val oldRoot = pile.entry(ROUTER_ID)
        val before = liveChildren

        assertNull(pile.dispatch(NavigationIntent.ReplaceRoot(ItemRoute("new root"))))

        val newRoot = pile.entry(ROUTER_ID)
        assertNotSame(oldRoot, newRoot)
        assertTrue(oldRoot.isDestroyed)
        assertFalse(newRoot.isDestroyed)
        assertEquals(before, liveChildren)
    }

    @Test
    fun `a root replaced inside a composite gets no entry`() {
        val pile = pile()
        val root = pile.entry(ROUTER_ID)
        val before = liveChildren

        // The root that NavigateToStack creates exists only in the composite.
        val intent = NavigationIntent.Composite(
            listOf(
                NavigationIntent.NavigateToStack("x", ItemRoute("x")),
                NavigationIntent.ReplaceRoot(ItemRoute("y")),
            ),
        )
        assertNull(pile.dispatch(intent))

        assertEquals(before + 1, liveChildren)
        assertEquals(listOf(ItemRoute("y")), pile.value.last().value.map { it.route })
        assertSame(root, pile.value.first().value.single())
        assertFalse(root.isDestroyed)
    }

    @Test
    fun `entries that leave are destroyed after the new stacks are published`() {
        val pile = pile()
        assertNull(pile.dispatch(NavigationIntent.NavigateToRoute(ItemRoute("a"))))
        val a = pile.value.last().value.last()
        var idsOnDestroy: List<String>? = null
        a.scope.coroutineContext[Job]!!.invokeOnCompletion {
            idsOnDestroy = pile.value.last().value.map { it.id }
        }

        assertNull(pile.dispatch(NavigationIntent.Pop))

        assertEquals(listOf(ROUTER_ID), idsOnDestroy)
    }

    @Test
    fun `a restored pile keeps the ids and routes of the last stack only`() {
        val saved = pile()
        assertNull(saved.dispatch(NavigationIntent.NavigateToStack("x", ItemRoute("x"))))
        assertNull(saved.dispatch(NavigationIntent.NavigateToRoute(ItemRoute("y"))))
        assertEquals(2, saved.value.size)
        val savedStack = saved.value.last()

        val newHostJob = SupervisorJob(parent = hostJob)
        val restored = restoreNavigationPile(
            saved = saved,
            id = "restored",
            routerId = ROUTER_ID,
            parentScope = CoroutineScope(newHostJob + Dispatchers.Unconfined),
        )

        assertNotNull(restored)
        assertEquals(listOf(savedStack.id), restored.value.map { it.id })
        val entries = restored.value.single().value
        assertEquals(savedStack.value.map { it.id }, entries.map { it.id })
        assertEquals(savedStack.value.map { it.route }, entries.map { it.route })
        savedStack.value.zip(entries).forEach { (old, new) -> assertNotSame(old, new) }
        // No entry exists for the stacks that did not come back.
        assertEquals(entries.size, newHostJob.children.count())
    }

    @Test
    fun `a restored entry starts with the persisted state the saved entry had at restore time`() {
        val saved = pile()
        val savedRoot = saved.entry(ROUTER_ID)
        savedRoot.query().value = "saved"

        val restored = restoreNavigationPile(
            saved = saved,
            id = "restored",
            routerId = ROUTER_ID,
            parentScope = hostScope,
        )
        savedRoot.query().value = "changed after restore"

        assertNotNull(restored)
        assertEquals("saved", restored.entry(ROUTER_ID).query().value)
    }

    //
    // Back gesture
    //

    @Test
    fun `a Back gesture previews the stack under the top entry with the live entries`() {
        val pile = pile()
        assertNull(pile.dispatch(NavigationIntent.NavigateToRoute(ItemRoute("a"))))
        assertNull(pile.dispatch(NavigationIntent.NavigateToRoute(ItemRoute("b"))))
        val from = pile.value.last()
        val before = liveChildren

        pile.startBack(backEvent(0.25f, NavigationBackEdge.RIGHT))

        val gesture = assertNotNull(pile.backGesture)
        assertSame(from, gesture.from)
        assertEquals(from.id, gesture.to.id)
        assertEquals(2, gesture.to.value.size)
        gesture.to.value.zip(from.value).forEach { (preview, live) -> assertSame(live, preview) }
        assertEquals(NavigationBackEdge.RIGHT, gesture.swipeEdge)
        assertEquals(0.25f, gesture.progress)
        // The pile itself does not change.
        assertSame(from, pile.value.last())
        assertEquals(before, liveChildren)
        from.value.forEach { entry -> assertFalse(entry.isDestroyed) }
    }

    @Test
    fun `a Back gesture on a second stack previews the previous stack`() {
        val pile = pile()
        val root = pile.entry(ROUTER_ID)
        val firstStackId = pile.value.single().id
        assertNull(pile.dispatch(NavigationIntent.NavigateToStack("x", ItemRoute("x"))))
        val from = pile.value.last()

        pile.startBack(backEvent())

        val gesture = assertNotNull(pile.backGesture)
        assertSame(from, gesture.from)
        assertEquals(firstStackId, gesture.to.id)
        assertNotEquals(gesture.from.id, gesture.to.id)
        assertSame(root, gesture.to.value.single())
    }

    @Test
    fun `a Back gesture does not preview a top entry with a Back interceptor`() {
        val pile = pile()
        assertNull(pile.dispatch(NavigationIntent.NavigateToRoute(ItemRoute("a"))))
        pile.value.last().value.last().interceptBackPress {}

        pile.startBack(backEvent())

        assertNull(pile.backGesture)
        assertTrue(pile.endBack())
    }

    @Test
    fun `a Back gesture does not preview a route dialog on top`() {
        val pile = pile()
        assertNull(pile.dispatch(NavigationIntent.NavigateToRoute(DialogItemRoute)))

        pile.startBack(backEvent())

        assertNull(pile.backGesture)
    }

    @Test
    fun `a Back gesture does not preview the root of the router`() {
        val pile = pile()
        val value = pile.value

        pile.startBack(backEvent())

        assertNull(pile.backGesture)
        assertSame(value, pile.value)
    }

    @Test
    fun `the progress of a Back gesture updates its preview`() {
        val pile = pile()
        assertNull(pile.dispatch(NavigationIntent.NavigateToRoute(ItemRoute("a"))))
        pile.startBack(backEvent(0f).copy(touchY = 100f))
        val gesture = assertNotNull(pile.backGesture)

        pile.progressBack(backEvent(0.5f).copy(touchY = 160f))

        assertSame(gesture, pile.backGesture)
        assertEquals(0.5f, gesture.progress)
        assertEquals(60f, gesture.touchDeltaY)
    }

    @Test
    fun `a cancelled Back gesture clears its preview and is forgotten`() {
        val pile = pile()
        assertNull(pile.dispatch(NavigationIntent.NavigateToRoute(ItemRoute("a"))))
        pile.startBack(backEvent())

        pile.cancelBack()

        assertNull(pile.backGesture)
        // A commit after the cancel belongs to no gesture.
        assertNull(pile.dispatch(NavigationIntent.NavigateToRoute(ItemRoute("b"))))
        assertTrue(pile.endBack())
    }

    @Test
    fun `a push during a Back gesture clears the preview and fails its end once`() {
        val pile = pile()
        assertNull(pile.dispatch(NavigationIntent.NavigateToRoute(ItemRoute("a"))))
        pile.startBack(backEvent())

        assertNull(pile.dispatch(NavigationIntent.NavigateToRoute(ItemRoute("b"))))

        assertNull(pile.backGesture)
        pile.progressBack(backEvent(0.5f))
        assertNull(pile.backGesture)
        assertFalse(pile.endBack())
        assertTrue(pile.endBack())
    }

    @Test
    fun `a pop by id during a Back gesture clears the preview and fails its end once`() {
        val pile = pile()
        assertNull(pile.dispatch(NavigationIntent.NavigateToRoute(ItemRoute("a"))))
        assertNull(pile.dispatch(NavigationIntent.NavigateToRoute(ItemRoute("b"))))
        val b = pile.value.last().value.last()
        pile.startBack(backEvent())

        // The toolbar arrow of the top entry.
        assertNull(pile.dispatch(NavigationIntent.PopById(b.id, exclusive = false)))

        assertTrue(b.isDestroyed)
        assertNull(pile.backGesture)
        assertFalse(pile.endBack())
        assertTrue(pile.endBack())
    }

    @Test
    fun `the end of a Back gesture on an unchanged pile clears the preview`() {
        val pile = pile()
        assertNull(pile.dispatch(NavigationIntent.NavigateToRoute(ItemRoute("a"))))
        val value = pile.value
        pile.startBack(backEvent())
        assertNotNull(pile.backGesture)

        assertTrue(pile.endBack())

        assertNull(pile.backGesture)
        assertSame(value, pile.value)
    }

    private fun backEvent(
        progress: Float = 0f,
        swipeEdge: NavigationBackEdge = NavigationBackEdge.LEFT,
    ) = NavigationBackEvent(
        progress = progress,
        swipeEdge = swipeEdge,
        touchX = 0f,
        touchY = 0f,
    )

    private fun pile(): NavigationPile = NavigationPile(
        id = "pile",
        routerId = ROUTER_ID,
        parentScope = hostScope,
        initial = NavigationPileState(
            stacks = persistentListOf(
                NavigationStackState(
                    id = NavigationStack.createId(
                        prefix = ROUTER_ID,
                        suffix = NavigationStack.createIdSuffix(RootRoute),
                    ),
                    entries = persistentListOf(
                        NavigationEntryConfig(
                            id = ROUTER_ID,
                            route = RootRoute,
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun NavigationPile.entry(id: String): NavigationEntry = value
        .flatMap { it.value }
        .single { it.id == id }

    /** A persisted field of the entry's screen state. */
    private fun NavigationEntry.query(): MutableStateFlow<String> = vm.getOrPut(
        key = FIELD_KEY,
        sessionId = null,
        c = object : NavigationController {
            override val scope = hostScope
            override fun queue(intent: NavigationIntent) = Unit
            override fun canPop() = flowOf(false)
        },
        showMessage = object : ShowMessage {
            override fun copy(value: ToastMessage, target: String?) = Unit
        },
        clipboardService = object : ClipboardService {
            override fun setPrimaryClip(value: String, concealed: Boolean) = Unit
            override fun clearPrimaryClip() = Unit
            override fun hasCopyNotification() = false
        },
        clipboardEventBus = ClipboardEventBus(),
        getScreenState = object : GetScreenState {
            override fun invoke(key: String) = flowOf(emptyMap<String, Any?>())
        },
        putScreenState = object : PutScreenState {
            override fun invoke(key: String, state: Map<String, Any?>): Nothing =
                error("This test only uses navigation bundle persistence")
        },
        windowCoroutineScope = object : WindowCoroutineScope {
            override val coroutineContext = hostScope.coroutineContext
        },
        json = Json,
        screen = id,
        screenName = "screen",
        context = LeContext(),
        appearance = MutableStateFlow(ScreenAppearance.Light),
        windowId = { WindowId(1) },
    ) {
        mutablePersistedFlow("query") { "initial" }
    }

    private object RootRoute : Route {
        @Composable
        override fun Content() = Unit
    }

    private data class ItemRoute(val name: String) : Route {
        @Composable
        override fun Content() = Unit
    }

    private object DialogItemRoute : DialogRoute {
        @Composable
        override fun Content() = Unit
    }

    private companion object {
        const val ROUTER_ID = "router"
        const val FIELD_KEY = "navigation-entry:screen"
    }
}
