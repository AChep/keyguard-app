package com.artemchep.keyguard.apple.auth

import com.artemchep.keyguard.apple.core.CoreContext
import com.artemchep.keyguard.apple.core.KeyguardRuntime
import com.artemchep.keyguard.common.model.AutoUnlockMethod
import com.artemchep.keyguard.common.model.MasterKdf
import com.artemchep.keyguard.common.model.VaultState
import com.artemchep.keyguard.common.usecase.Fido2UnlockAvailability
import com.artemchep.keyguard.common.usecase.YubiKeyUnlockAvailability
import com.artemchep.keyguard.feature.keyguard.unlock.KeyPromptFocus
import com.artemchep.keyguard.platform.lifecycle.LeLifecycleState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ForegroundKeyPromptTest {
    @Test
    fun autofillDoesNotInheritAppUsbDiscovery() {
        val context = CoreContext(KeyguardRuntime.AUTOFILL)
        try {
            assertFalse(context.koin.get<YubiKeyUnlockAvailability>().isSupported())
            assertFalse(context.koin.get<Fido2UnlockAvailability>().isSupported())
        } finally {
            context.scope.cancel()
            context.koin.close()
        }
    }

    @Test
    fun hidingQuickSearchRearmsThePromptWithoutReplacingTheFormOnAppear() = runTest {
        val locked = VaultState.Unlock(
            unlockWithMasterPassword = VaultState.Unlock.WithPassword(MasterKdf.Pbkdf2Legacy) { error("unused") },
            unlockWithBiometric = null,
            unlockWithYubiKey = VaultState.Unlock.WithYubiKey(
                slot = 2,
                challenge = byteArrayOf(1),
                getCreateIo = { error("unused") },
            ),
            autoPrompt = VaultState.Unlock.AutoPrompt.SecurityKey(AutoUnlockMethod.YubiKey, true) { true },
            lockInfo = null,
        )
        val visible = MutableStateFlow(false)
        val presentations = mutableListOf<VaultState.Unlock?>()
        backgroundScope.launch { flowOf(locked).unlockPresentations(visible).toList(presentations) }
        runCurrent()
        assertEquals(1, presentations.size)
        visible.value = true
        runCurrent()
        assertEquals(1, presentations.size)
        visible.value = false
        runCurrent()
        assertEquals(2, presentations.size)
        visible.value = true
        runCurrent()
        assertEquals(2, presentations.size)
        assertTrue(presentations.all { it === locked })
    }

    @Test
    fun cancellingOrLosingFocusStopsOnlyTheAutomaticChallenge() = runTest {
        for (loseFocus in listOf(true, false)) {
            val lifecycle = MutableStateFlow(LeLifecycleState.RESUMED)
            val prompt = ForegroundKeyPrompt(KeyPromptFocus(lifecycle))
            val finish = CompletableDeferred<Unit>()
            var manualStarted = false
            val collector = launch {
                prompt.run(automatic = true, showYubiKeyTouch = true) { awaitCancellation() }
                prompt.run(automatic = false) {
                    manualStarted = true
                    finish.await()
                }
            }
            runCurrent()
            assertTrue(prompt.waitingForYubiKeyTouch.first())
            if (loseFocus) lifecycle.value = LeLifecycleState.STARTED else prompt.cancel()
            runCurrent()
            assertFalse(prompt.waitingForYubiKeyTouch.first())
            assertTrue(manualStarted)
            lifecycle.value = LeLifecycleState.STARTED
            prompt.cancel()
            runCurrent()
            assertTrue(collector.isActive)
            finish.complete(Unit)
            collector.join()
        }
    }
}
