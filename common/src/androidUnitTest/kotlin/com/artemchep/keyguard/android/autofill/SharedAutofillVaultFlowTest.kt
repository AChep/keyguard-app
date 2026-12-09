package com.artemchep.keyguard.android.autofill

import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.usecase.GetVaultSession
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SharedAutofillVaultFlowTest {
    private class FakeGetVaultSession : GetVaultSession {
        val collections = AtomicInteger()

        private val session = MutableStateFlow<MasterSession>(MasterSession.Empty())

        override val valueOrNull: MasterSession
            get() = session.value

        override fun invoke(): Flow<MasterSession> = session
            .onStart { collections.incrementAndGet() }
    }

    @Test
    fun `keeps the vault for subscribers within the keep-alive`() = runTest {
        val getVaultSession = FakeGetVaultSession()
        val vault = getVaultSession.sharedAutofillVaultFlow(backgroundScope)

        assertEquals(AutofillVault.Locked, vault.first())
        advanceTimeBy(AUTOFILL_VAULT_KEEP_IN_MEMORY_MS - 1)
        assertEquals(AutofillVault.Locked, vault.first())

        assertEquals(1, getVaultSession.collections.get())
    }

    @Test
    fun `forgets the vault after the keep-alive`() = runTest {
        val getVaultSession = FakeGetVaultSession()
        val vault = getVaultSession.sharedAutofillVaultFlow(backgroundScope)

        vault.first()
        advanceTimeBy(AUTOFILL_VAULT_KEEP_IN_MEMORY_MS + 1)
        // The vault is read on another dispatcher, so stopping
        // it finishes there.
        awaitUntil { vault.replayCache.isEmpty() }

        // A later subscriber reads the vault again.
        assertEquals(AutofillVault.Locked, vault.first())
        assertEquals(2, getVaultSession.collections.get())
    }

    private suspend fun awaitUntil(
        condition: () -> Boolean,
    ) = withContext(Dispatchers.Default) {
        withTimeout(5.seconds) {
            while (!condition()) {
                delay(10L)
            }
        }
    }
}
