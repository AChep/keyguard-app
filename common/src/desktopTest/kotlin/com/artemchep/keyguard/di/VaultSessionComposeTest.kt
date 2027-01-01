package com.artemchep.keyguard.di

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import com.artemchep.keyguard.common.model.MasterKdfVersion
import com.artemchep.keyguard.common.model.MasterKey
import com.artemchep.keyguard.common.service.vault.VaultSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.koin.compose.KoinContext
import org.koin.compose.koinInject
import org.koin.core.Koin
import org.koin.dsl.module
import org.koin.dsl.onClose

@OptIn(ExperimentalCoroutinesApi::class)
class VaultSessionComposeTest {
    @Test
    fun `disposing one composition leaves its shared session alive and retirement removes content`() = runTest {
        withHarness {
            val session = factory.create(masterKey)
            val trigger = mutableIntStateOf(0)
            var firstActive = false
            var secondActive = false
            var secondReads = 0
            var lastTick = -1
            var firstService: Service? = null
            var secondService: Service? = null
            val first = compose {
                VaultSessionProvider(session) {
                    val service = koinInject<Service>()
                    DisposableEffect(Unit) {
                        firstActive = true
                        onDispose { firstActive = false }
                    }
                    SideEffect { firstService = service }
                }
            }
            compose {
                VaultSessionProvider(session) {
                    val tick = trigger.intValue
                    val service = koinInject<Service>()
                    DisposableEffect(Unit) {
                        secondActive = true
                        onDispose { secondActive = false }
                    }
                    SideEffect {
                        secondService = service
                        secondReads++
                        lastTick = tick
                    }
                }
            }
            frame()
            assertTrue(firstActive)
            assertTrue(secondActive)
            assertNotNull(firstService)
            assertSame(firstService, secondService)

            first.dispose()
            frame()
            assertFalse(firstActive)
            assertTrue(secondActive)
            assertTrue(session.active.value)
            assertSame(secondService, session.resolve { get<Service>() })

            val readsBeforeRetirement = secondReads
            session.retire()
            trigger.intValue++
            frame()

            assertFalse(secondActive)
            assertEquals(readsBeforeRetirement, secondReads)
            assertEquals(0, lastTick)
            assertNull(session.resolve { get<Service>() })
        }
    }

    @Test
    fun `a new session generation recreates remembered content and injected services`() = runTest {
        withHarness {
            val first = factory.create(masterKey)
            val second = factory.create(masterKey)
            val current = mutableStateOf<VaultSession>(first)
            var remembered: Any? = null
            var injected: Service? = null
            compose {
                VaultSessionProvider(current.value) {
                    val token = remember { Any() }
                    val service = koinInject<Service>()
                    SideEffect {
                        remembered = token
                        injected = service
                    }
                }
            }
            frame()
            val firstRemembered = assertNotNull(remembered)
            val firstService = assertNotNull(injected)

            current.value = second
            frame()

            assertNotSame(firstRemembered, remembered)
            assertNotSame(firstService, injected)
            assertSame(injected, second.resolve { get<Service>() })
            assertTrue(first.active.value)
            assertTrue(second.active.value)
        }
    }

    @Test
    fun `a closed session keeps its container until every composition has left it`() = runTest {
        withHarness {
            val session = factory.create(masterKey)
            val first = compose { VaultSessionProvider(session) { koinInject<Service>() } }
            compose { VaultSessionProvider(session) { koinInject<Service>() } }
            frame()
            val work = checkNotNull(session.resolve { getSource<VaultScopeSource>() }).coroutineScope

            session.close()
            assertFalse(session.active.value)
            assertFalse(work.isActive)
            assertNull(session.resolve { get<Service>() })
            assertNull(session.hold())
            assertTrue(isContainerOpen(session))

            first.dispose()
            assertTrue(isContainerOpen(session))
            frame()
            assertFalse(isContainerOpen(session))
            assertEquals(1, closedServices)
        }
    }

    @Test
    fun `services stop when the session closes and not when the UI leaves`() = runTest {
        withHarness {
            val session = factory.create(masterKey)
            compose { VaultSessionProvider(session) { koinInject<Service>() } }
            frame()
            val worker = checkNotNull(session.resolve { get<Worker>() })
            assertEquals(0, worker.stops)

            session.close()
            assertTrue(isContainerOpen(session))
            assertEquals(1, worker.stops)

            frame()
            assertFalse(isContainerOpen(session))
            assertEquals(1, worker.stops)
        }
    }

    @Test
    fun `a service that the UI creates after the session closed stops at once`() = runTest {
        withHarness {
            val session = factory.create(masterKey)
            val container = checkNotNull(session.resolve { this })
            compose { VaultSessionProvider(session) { koinInject<Service>() } }
            frame()

            session.close()
            assertEquals(1, container.get<Worker>().stops)
        }
    }

    @Test
    fun `a service that fails to stop does not lift the limit`() = runTest {
        withHarness {
            val session = factory.create(masterKey)
            compose { VaultSessionProvider(session) { koinInject<Service>() } }
            frame()
            session.resolve { getSource<VaultScopeSource>() }?.onSessionClose { error("Failed to stop") }

            assertFailsWith<IllegalStateException> { session.close() }
            assertTrue(isContainerOpen(session))
            advanceTimeBy(VAULT_SESSION_HOLD_LIMIT)
            runCurrent()
            assertFalse(isContainerOpen(session))
        }
    }

    @Test
    fun `a composition that gets no frames keeps a closed session only until the limit`() = runTest {
        withHarness {
            val session = factory.create(masterKey)
            compose { VaultSessionProvider(session) { koinInject<Service>() } }
            frame()

            session.close()
            advanceTimeBy(VAULT_SESSION_HOLD_LIMIT)
            assertTrue(isContainerOpen(session))
            runCurrent()
            assertFalse(isContainerOpen(session))

            // The content leaves later, which must not close the container again.
            frame()
            assertEquals(1, closedServices)
        }
    }

    private suspend fun TestScope.withHarness(block: suspend Harness.() -> Unit) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val harness = Harness(this)
            try {
                harness.block()
            } finally {
                harness.close()
                // Otherwise a pending hold limit runs on the real main thread after the test.
                advanceUntilIdle()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private class Harness(private val testScope: TestScope) {
        var closedServices = 0
            private set
        private val koin = Koin().apply {
            loadModules(listOf(
                module {
                    scope<VaultSessionScope> {
                        scoped { Service() } onClose { closedServices++ }
                        scoped {
                            Worker().also { worker ->
                                requireNotNull(getSource<VaultScopeSource>()).onSessionClose(worker::stop)
                            }
                        }
                    }
                },
            ))
        }
        val factory = KoinVaultSessionFactory(koin)
        private val clock = BroadcastFrameClock()
        private val recomposer = Recomposer(testScope.backgroundScope.coroutineContext + clock)
        private val runner = testScope.backgroundScope.launch(clock) {
            recomposer.runRecomposeAndApplyChanges()
        }
        private val compositions = mutableListOf<Composition>()
        private var frameTime = 0L

        fun compose(content: @Composable () -> Unit): Composition =
            Composition(NoOpApplier(), recomposer).also { composition ->
                compositions += composition
                composition.setContent { KoinContext(koin, content = content) }
            }

        fun isContainerOpen(session: VaultSession) = koin.getScopeOrNull(session.id) != null

        fun frame() {
            Snapshot.sendApplyNotifications()
            testScope.runCurrent()
            // collectAsState may have written snapshot state while the coroutine queue ran.
            Snapshot.sendApplyNotifications()
            testScope.runCurrent()
            clock.sendFrame(++frameTime)
            testScope.runCurrent()
        }

        suspend fun close() {
            compositions.forEach(Composition::dispose)
            recomposer.cancel()
            runner.cancelAndJoin()
            koin.close()
        }
    }

    private class Service

    private class Worker {
        var stops = 0
            private set

        fun stop() {
            stops++
        }
    }

    private class NoOpApplier : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    private val masterKey = MasterKey(MasterKdfVersion.V1, byteArrayOf(1))
}
