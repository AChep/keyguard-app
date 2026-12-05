package com.artemchep.keyguard.common.service.http.proxy

import com.artemchep.keyguard.common.model.MasterKdfVersion
import com.artemchep.keyguard.common.model.MasterKey
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.model.NetworkProxyConfig
import com.artemchep.keyguard.common.service.session.NetworkProxySessionAccess
import com.artemchep.keyguard.common.service.vault.VaultSession
import com.artemchep.keyguard.common.usecase.GetNetworkProxy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class NetworkProxyStateTest {
    private val socks = NetworkProxyConfig(
        mode = NetworkProxyConfig.Mode.SOCKS5,
        host = "proxy.example.com",
        port = 1080,
    )

    @Test
    fun `is the system proxy while locked`() = runTest {
        val fixture = Fixture()
        val state = fixture.state(this)
        assertNull(state.current())
    }

    @Test
    fun `returns the setting of the unlocked vault`() = runTest {
        val fixture = Fixture()
        val state = fixture.state(this)
        fixture.settings.getValue("a").value = socks
        fixture.sessions.value = unlocked("a")
        assertEquals(socks, state.current())

        fixture.sessions.value = MasterSession.Empty()
        assertNull(state.current())
    }

    @Test
    fun `waits for the setting right after an unlock`() = runTest {
        val fixture = Fixture()
        // The state collects on its own dispatcher, so it lags behind the session.
        val state = fixture.state(this, StandardTestDispatcher(testScheduler))
        fixture.settings.getValue("a").value = socks
        fixture.sessions.value = unlocked("a")
        val current = async(UnconfinedTestDispatcher(testScheduler)) { state.current() }
        assertFalse(current.isCompleted)

        runCurrent()
        assertEquals(socks, current.await())
    }

    @Test
    fun `is the system proxy in the system mode`() = runTest {
        val fixture = Fixture()
        val state = fixture.state(this)
        fixture.sessions.value = unlocked("a")
        assertNull(state.current())
    }

    @Test
    fun `never returns the setting of a previous session`() = runTest {
        val fixture = Fixture()
        val state = fixture.state(this)
        val none = NetworkProxyConfig(mode = NetworkProxyConfig.Mode.NONE)
        fixture.settings.getValue("a").value = socks
        fixture.settings.getValue("b").value = none
        fixture.sessions.value = unlocked("a")
        assertEquals(socks, state.current())

        fixture.sessions.value = unlocked("b")
        assertEquals(none, state.current())
    }

    @Test
    fun `stops waiting for a session that ends before its setting loads`() = runTest {
        val fixture = Fixture()
        val state = fixture.state(this)
        fixture.sessions.value = unlocked(RETIRED)
        val current = async(UnconfinedTestDispatcher(testScheduler)) { state.current() }
        assertFalse(current.isCompleted)

        fixture.sessions.value = MasterSession.Empty()
        assertNull(withTimeout(1.seconds) { current.await() })
    }

    @Test
    fun `waits for the next session if one ends before its setting loads`() = runTest {
        val fixture = Fixture()
        val state = fixture.state(this)
        fixture.settings.getValue("b").value = socks
        fixture.sessions.value = unlocked(RETIRED)
        val current = async(UnconfinedTestDispatcher(testScheduler)) { state.current() }
        assertFalse(current.isCompleted)

        fixture.sessions.value = unlocked("b")
        assertEquals(socks, withTimeout(1.seconds) { current.await() })
    }

    @Test
    fun `reports each change of the proxy in effect`() = runTest {
        val fixture = Fixture()
        val state = fixture.state(this)
        val changes = mutableListOf<NetworkProxyConfig?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            state.changes.toList(changes)
        }
        fixture.sessions.value = unlocked("a")
        fixture.settings.getValue("a").value = socks
        fixture.sessions.value = MasterSession.Empty()
        // The system mode and the locked vault both use the platform's settings.
        assertEquals(listOf(null, socks, null), changes)
    }

    private class Fixture {
        val sessions = MutableStateFlow<MasterSession?>(null)

        val settings = mapOf(
            "a" to MutableStateFlow(NetworkProxyConfig()),
            "b" to MutableStateFlow(NetworkProxyConfig()),
        )

        /** A session without a setting is retired. */
        private val access = NetworkProxySessionAccess { key ->
            val flow = settings[key.session.id]
                ?: return@NetworkProxySessionAccess null
            object : GetNetworkProxy {
                override fun invoke() = flow
            }
        }

        fun state(
            testScope: TestScope,
            dispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(testScope.testScheduler),
        ) = NetworkProxyState(
            sessions = sessions,
            sessionAccess = access,
            scope = CoroutineScope(testScope.backgroundScope.coroutineContext + dispatcher),
        )
    }
}

/** A session that is retired by the time the state asks for its setting. */
private const val RETIRED = "retired"

private fun unlocked(id: String) = MasterSession.Key(
    masterKey = MasterKey(MasterKdfVersion.V0, ByteArray(32)),
    session = object : VaultSession {
        override val id = id
        override val active = MutableStateFlow(true)
        override fun retire() = Unit
        override fun close() = Unit
    },
    origin = MasterSession.Key.Authenticated,
    createdAt = Instant.fromEpochSeconds(0),
)
