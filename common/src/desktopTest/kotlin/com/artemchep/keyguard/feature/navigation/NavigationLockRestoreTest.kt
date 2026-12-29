package com.artemchep.keyguard.feature.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import com.artemchep.keyguard.common.model.MasterKdfVersion
import com.artemchep.keyguard.common.model.MasterKey
import com.artemchep.keyguard.common.model.NavAnimation
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.clipboard.ClipboardEventBus
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.service.keyboard.KeyboardShortcutsServiceHost
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.common.usecase.GetNavAnimation
import com.artemchep.keyguard.common.usecase.GetScreenState
import com.artemchep.keyguard.common.usecase.PutScreenState
import com.artemchep.keyguard.common.usecase.ShowMessage
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.di.KoinVaultSessionFactory
import com.artemchep.keyguard.feature.keyguard.VaultNavigationContent
import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.feature.navigation.state.ScreenAppearance
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.platform.WindowId
import java.lang.reflect.InvocationTargetException
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.Json
import org.koin.compose.KoinContext
import org.koin.core.Koin
import org.koin.dsl.module

/**
 * Locks and unlocks through the same [VaultNavigationContent] as the main screen.
 * Closes and opens a window the way the desktop app does: the whole
 * composition goes, and the next one has the same store.
 */
@OptIn(ExperimentalComposeUiApi::class)
class NavigationLockRestoreTest {
    @Test
    fun `unlock restores the active stack with the same ids and routes`() = withHarness {
        start(routerHost("outer", screen("list")))
        router("outer").controller.queue(NavigationIntent.NavigateToRoute(screen("details")))
        frame()
        val before = router("outer").entries
        assertEquals("outer", before.first().id)
        assertEquals(2, before.size)

        lock(inputBeforeFrame = true)
        assertTrue(before.all { it.isDestroyed })
        unlock()

        val after = router("outer").entries
        assertEquals(before.map { it.id }, after.map { it.id })
        assertEquals(before.map { it.route }, after.map { it.route })
        before.zip(after).forEach { (old, new) -> assertNotSame(old, new) }
        assertFalse(after.any { it.isDestroyed })
    }

    @Test
    fun `unlock restores only the last stack of a router`() = withHarness {
        start(routerHost("outer", screen("list")))
        val initialStackId = router("outer").stackIds.single()
        val otherStackId = NavigationStack.createId(prefix = "outer", suffix = "other")
        val intent = NavigationIntent.NavigateToStack("other", screen("other"))
        router("outer").controller.queue(intent)
        frame()
        assertEquals(listOf(initialStackId, otherStackId), router("outer").stackIds)
        val before = router("outer").entries

        lock()
        unlock()

        assertEquals(listOf(otherStackId), router("outer").stackIds)
        assertEquals(before.map { it.id }, router("outer").entries.map { it.id })
    }

    @Test
    fun `a nested router is restored when it composes again`() = withHarness {
        start(routerHost("outer", routerHost("nested", screen("nested list"))))
        router("nested").controller.queue(NavigationIntent.NavigateToRoute(screen("nested details")))
        frame()
        val before = router("nested").entries
        assertEquals("nested", before.first().id)
        assertEquals(2, before.size)
        // Cover the nested router, so it stays out of the
        // composition after unlock.
        router("outer").controller.queue(NavigationIntent.NavigateToRoute(screen("outer details")))
        frame()

        lock()
        unlock()
        assertNull(routerOrNull("nested"))
        router("outer").controller.queue(NavigationIntent.Pop)
        frame()

        val after = router("nested").entries
        assertEquals(before.map { it.id }, after.map { it.id })
        assertEquals(before.map { it.route }, after.map { it.route })
        before.zip(after).forEach { (old, new) -> assertNotSame(old, new) }
        assertTrue(before.all { it.isDestroyed })
        assertFalse(after.any { it.isDestroyed })
    }

    @Test
    fun `a window that closes hands its navigation to the window that opens next`() = withHarness {
        savesRoutersOnDispose = true
        start(routerHost("outer", screen("list")))
        router("outer").controller.queue(NavigationIntent.NavigateToRoute(screen("details")))
        frame()
        val before = router("outer").entries
        assertEquals(2, before.size)
        before.last().query().value = "saved"

        closeWindow()
        assertTrue(before.all { it.isDestroyed })
        openWindow()

        val after = router("outer").entries
        assertEquals(before.map { it.id }, after.map { it.id })
        assertEquals(before.map { it.route }, after.map { it.route })
        before.zip(after).forEach { (old, new) -> assertNotSame(old, new) }
        assertFalse(after.any { it.isDestroyed })
        assertEquals("saved", after.last().query().value)
    }

    @Test
    fun `a window that closes without saving its routers starts over`() = withHarness {
        start(routerHost("outer", screen("list")))
        router("outer").controller.queue(NavigationIntent.NavigateToRoute(screen("details")))
        frame()
        assertEquals(2, router("outer").entries.size)

        closeWindow()
        openWindow()

        assertEquals(1, router("outer").entries.size)
    }

    @Test
    fun `a root node whose route changes under the same id gets a new entry`() = withHarness {
        val first = screen("first")
        val second = screen("second")
        start(first)
        val firstEntry = rendered("first")
        assertEquals(MAIN_ID, firstEntry.id)

        mainRoute = second
        frame()

        val secondEntry = rendered("second")
        assertEquals(MAIN_ID, secondEntry.id)
        assertSame(second, secondEntry.route)
        assertNotSame(firstEntry, secondEntry)
        assertTrue(firstEntry.isDestroyed)
        assertFalse(secondEntry.isDestroyed)
    }

    private fun withHarness(block: Harness.() -> Unit) {
        try {
            SwingUtilities.invokeAndWait {
                val harness = Harness()
                try {
                    harness.block()
                } finally {
                    harness.close()
                }
            }
        } catch (error: InvocationTargetException) {
            throw error.targetException
        }
    }

    private class RouterProbe(
        private val host: NavigationEntry,
        val controller: NavigationController,
        val entries: List<NavigationEntry>,
    ) {
        /** The stack ids of the router, in order. The active stack is the last one. */
        val stackIds: List<String>
            get() = host.subStacks.values.single().value.map { it.id }
    }

    // One function per step the scenarios drive.
    @Suppress("TooManyFunctions")
    private class Harness {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        private val koin = Koin().apply {
            loadModules(listOf(TestModule(scope).module))
        }
        private val store = NavigationStore()

        // One per window, as each window makes its own.
        private var navigationHost = NavigationHost()
        private val rootCanPop = flowOf(false)
        private val rootHandle: (NavigationIntent) -> NavigationIntent? = { it }

        private val factory = KoinVaultSessionFactory(koin)
        private val masterKey = MasterKey(MasterKdfVersion.V1, byteArrayOf(1))
        private var session by mutableStateOf(factory.create(masterKey))
        var mainRoute by mutableStateOf<Route?>(null)

        /** `true` if the window saves its routers when it closes. Set it before [start]. */
        var savesRoutersOnDispose = false

        // Filled by the composition.
        private val routers = mutableMapOf<String, RouterProbe>()
        private val rendered = mutableMapOf<String, NavigationEntry>()

        private var scene: ImageComposeScene? = null
        private var frameTime = 0L

        fun start(route: Route) {
            mainRoute = route
            openWindow()
        }

        /** A window that opens: a composition and a host of its own, and the store of the app. */
        fun openWindow() {
            navigationHost = NavigationHost()
            scene = ImageComposeScene(
                width = 320,
                height = 480,
                density = Density(1f),
            ) {
                Content()
            }
            frame()
        }

        /** A window that closes: its whole composition goes. */
        fun closeWindow() {
            scene?.close()
            scene = null
            routers.clear()
            rendered.clear()
        }

        fun frame() {
            val scene = checkNotNull(scene)
            repeat(3) {
                scene.render(frameTime).close()
                frameTime += 1_000_000_000L
            }
        }

        fun lock(inputBeforeFrame: Boolean = false) {
            session.close()
            if (inputBeforeFrame) {
                // Leave the window without a frame until unlock.
                val window = checkNotNull(scene)
                window.constraints = Constraints.fixed(300, 480)
                window.sendPointerEvent(PointerEventType.Move, Offset(10f, 10f))
            } else {
                frame()
            }
            routers.clear()
            rendered.clear()
        }

        fun unlock() {
            session = factory.create(masterKey)
            frame()
        }

        fun router(id: String): RouterProbe = assertNotNull(routers[id], "Router $id is not composed")

        fun routerOrNull(id: String): RouterProbe? = routers[id]

        fun rendered(name: String): NavigationEntry = assertNotNull(rendered[name], "Screen $name is not composed")

        fun screen(name: String): Route = Screen(name)

        fun routerHost(routerId: String, initial: Route): Route = RouterHost(routerId, initial)

        /** A persisted field of the entry's screen state. */
        fun NavigationEntry.query(): MutableStateFlow<String> = vm.getOrPut(
            key = FIELD_KEY,
            sessionId = null,
            c = NoOpController(this@Harness.scope),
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
                override val coroutineContext = this@Harness.scope.coroutineContext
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

        fun close() {
            scene?.close()
            session.close()
            scope.cancel()
            koin.close()
        }

        @Composable
        private fun Content() {
            KoinContext(koin) {
                CompositionLocalProvider(
                    LocalNavigationStore provides store,
                ) {
                    NavigationHost(navigationHost) {
                        NavigationController(scope = scope, canPop = rootCanPop, handle = rootHandle) {
                            val route = mainRoute
                            if (route != null) {
                                VaultNavigationContent(session) {
                                    NavigationNode(id = MAIN_ID, route = route)
                                }
                            }
                            if (savesRoutersOnDispose) {
                                NavigationSaveRoutersOnDispose()
                            }
                        }
                    }
                }
            }
        }

        private inner class Screen(private val name: String) : Route {
            @Composable
            override fun Content() {
                val entry = LocalNavigationEntry.current
                SideEffect { rendered[name] = entry }
            }

            override fun toString() = "Screen($name)"
        }

        private inner class RouterHost(
            private val routerId: String,
            private val initial: Route,
        ) : Route {
            @Composable
            override fun Content() {
                val host = LocalNavigationEntry.current
                NavigationRouter(id = routerId, initial = initial) { entries ->
                    val controller = LocalNavigationController.current
                    SideEffect { routers[routerId] = RouterProbe(host, controller, entries) }
                    NavigationNode(entries = entries)
                }
            }

            override fun toString() = "RouterHost($routerId)"
        }
    }

    private class NoOpController(override val scope: CoroutineScope) : NavigationController {
        override fun queue(intent: NavigationIntent) = Unit
        override fun canPop() = flowOf(false)
    }

    private class TestModule(scope: CoroutineScope) {
        val module = module {
            single {
                NavigationRestoreRepository(NavigationStackPersistence(JsonKeyValueStore(), Json), scope)
            }
            single<KeyboardShortcutsServiceHost> {
                object : KeyboardShortcutsServiceHost {
                    override fun register(windowId: WindowId, block: (KeyPress) -> Boolean): () -> Unit = {}
                }
            }
            single<GetNavAnimation> {
                object : GetNavAnimation {
                    override fun invoke() = MutableStateFlow(NavAnimation.DISABLED)
                }
            }
        }
    }

    private companion object {
        const val MAIN_ID = "main"
        const val FIELD_KEY = "navigation-entry:screen"
    }
}
