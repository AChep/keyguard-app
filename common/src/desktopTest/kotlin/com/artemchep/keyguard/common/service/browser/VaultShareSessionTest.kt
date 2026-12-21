package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.ElevatedAccessResult
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.ElevatedAccessRoute
import com.artemchep.keyguard.feature.home.vault.screen.showAccessDialog
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.provider.keyguard.transport.RelayDialer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

internal class TestShareForeground(private val allowed: Boolean = true) : VaultShareForeground {
    var started = false
    lateinit var status: Flow<VaultShareStatus>
    lateinit var cancel: () -> Unit
    val finished = CompletableDeferred<String>()

    override suspend fun start(
        id: String,
        status: Flow<VaultShareStatus>,
        stop: () -> Unit,
    ): Boolean {
        check(!started)
        started = true
        this.status = status
        cancel = stop
        return allowed
    }

    override fun finish(id: String) {
        finished.complete(id)
    }
}

internal fun BrowserFixture.shareSession() = object : GetVaultSession {
    override val valueOrNull: MasterSession get() = session.value
    override fun invoke() = session
}

internal fun ShareUnlock.accessDialog(): RouteResultTransmitter<ElevatedAccessResult> {
    lateinit var reply: RouteResultTransmitter<ElevatedAccessResult>
    showAccessDialog { intent ->
        val receiver = intent.route as RouteResultReceiver<*>
        assertTrue(receiver.innerRoute is ElevatedAccessRoute)
        @Suppress("UNCHECKED_CAST")
        reply = receiver.resultTransmitter as RouteResultTransmitter<ElevatedAccessResult>
        true
    }
    return reply
}

class VaultShareSessionTest {
    @Test
    fun onlyOneAccessDialogCanAnswerEachPrompt() = browserTest {
        val unlock = ShareUnlock()
        val reply = unlock.accessDialog()
        unlock.showAccessDialog { error("Repeated state must not open a second dialog") }
        reply(ElevatedAccessResult.Deny)
        reply(ElevatedAccessResult.Allow)
        assertFalse(unlock.await())
        val unavailable = ShareUnlock()
        unavailable.showAccessDialog { false }
        assertFalse(unavailable.await())
    }

    @Test
    fun setupStopsOnDetach() = exercise(authorized = false, allowed = true)

    @Test
    fun deniedPromotionKeepsScreenOwnership() = exercise(authorized = true, allowed = false)

    @Test
    fun authorizedConnectionSurvivesDetachUntilStop() = exercise(authorized = true, allowed = true)

    @Test
    fun closingVaultEndsDetachedSession() = exercise(authorized = true, allowed = true, lock = true)

    private fun exercise(
        authorized: Boolean,
        allowed: Boolean,
        lock: Boolean = false,
    ) = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val vault = CoroutineScope(SupervisorJob(scope.coroutineContext.job))
        val foreground = TestShareForeground(allowed)
        val manager = VaultShareSessionManager(vault, foreground)
        val channel = PhoneShareChannel(RelayDialer { error("No dialing in lifecycle tests") }, fixture.crypto)
        withContext(Dispatchers.Main) {
            lateinit var authorize: suspend () -> Unit
            val session = manager.open { child, promote ->
                authorize = promote
                VaultShareClient.Fill(
                    PhoneShare(
                        child,
                        fixture.shareSession(),
                        channel,
                        fixture.shareVault(),
                        promote,
                    ),
                )
            }
            val phone = (session.client as VaultShareClient.Fill).share
            assertNull(manager.resume(session.id))
            assertFalse(foreground.started)
            if (authorized) authorize()
            assertEquals(authorized && allowed, session.background.value)
            session.detach()
            if (authorized && allowed) {
                assertTrue(foreground.started)
                assertNull(manager.resume("expired"))
                assertSame(session, manager.resume(session.id))
                assertSame(session, manager.open { _, _ -> error("Only one active session") })
                if (lock) vault.cancel() else foreground.cancel()
            }
            assertEquals(session.id, foreground.finished.await())
            assertNull(manager.resume(session.id))
            assertFalse(session.background.value)
            assertEquals(PhoneStage.ENDED, phone.state.value.stage)
        }
    }
}
