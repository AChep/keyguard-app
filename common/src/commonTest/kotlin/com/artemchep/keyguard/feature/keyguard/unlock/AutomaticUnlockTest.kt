package com.artemchep.keyguard.feature.keyguard.unlock

import arrow.core.left
import arrow.core.right
import com.artemchep.keyguard.common.exception.YubiKeyAuthCanceledException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AutoUnlockMethod
import com.artemchep.keyguard.common.model.AutoUnlockSettings
import com.artemchep.keyguard.common.model.VaultState.Unlock.AutoPrompt
import com.artemchep.keyguard.common.model.LockReason
import com.artemchep.keyguard.common.model.MasterKdf
import com.artemchep.keyguard.common.model.UnlockMethodStatus
import com.artemchep.keyguard.common.model.UnlockMethods
import com.artemchep.keyguard.common.model.VaultState
import com.artemchep.keyguard.common.model.YubiKeyAuthPrompt
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.common.service.settings.impl.SettingsRepositoryImpl
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.usecase.ClearData
import com.artemchep.keyguard.common.usecase.DesktopAutoUnlock
import com.artemchep.keyguard.feature.fido2.Fido2Prompt
import com.artemchep.keyguard.feature.loading.LoadingTask
import com.artemchep.keyguard.util.fido2.Fido2Operation
import com.artemchep.keyguard.feature.masterkdf.MasterKdfTestScope
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.platform.LeBiometricCipher
import com.artemchep.keyguard.util.yubikey.YubiKeyClient
import com.artemchep.keyguard.util.yubikey.YubiKeyException
import com.artemchep.keyguard.util.yubikey.YubiKeyFailure
import com.artemchep.keyguard.util.yubikey.YubiKeyOperation
import com.artemchep.keyguard.util.yubikey.YubiKeyResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json

class AutomaticUnlockTest {
    private val enrolled = UnlockMethodStatus(supported = true, enrolled = true)
    private val absent = UnlockMethodStatus(supported = true, enrolled = false)
    private val allMethods = UnlockMethods(enrolled, enrolled, enrolled)
    private val withoutYubiKey = allMethods.copy(yubiKey = absent)
    private val yubiKeyOnly = UnlockMethods(absent, enrolled, absent)
    private val biometricOnly = UnlockMethods(enrolled, absent, absent)

    @Test
    fun optInIsLocalAndOnlyInspectsTheEnrolledSlotWhenPresented() = runTest {
        val settings = repository()
        var inspections = 0
        val client = YubiKeyClient { operation ->
            assertIs<YubiKeyOperation.Inspect>(operation)
            assertEquals(2, operation.slot)
            inspections++
            YubiKeyResult.SlotStatus(true)
        }
        val availability = DesktopAutoUnlock(settings, client) { error("unexpected FIDO2 check") }
        assertEquals(AutoPrompt.Biometric, availability.prompt(allMethods, 2))
        settings.setAutoUnlockMethod(AutoUnlockMethod.YubiKey).bind()
        assertEquals(AutoPrompt.Biometric, availability.prompt(withoutYubiKey, null))
        val prompt = assertIs<AutoPrompt.SecurityKey>(availability.prompt(allMethods, 2))
        val probe = prompt.isConnected
        assertTrue(prompt.biometricFallback)
        settings.setAutoUnlockBiometricFallback(false).bind()
        assertFalse(settings.getAutoUnlockSettings().first().biometricFallback)
        assertEquals(AutoPrompt.None, availability.prompt(withoutYubiKey, null))
        val restored = repository()
        restored.restore(settings.backup().bind()).bind()
        assertEquals(AutoUnlockSettings(), restored.getAutoUnlockSettings().first())
        assertEquals(0, inspections)
        val automatic = AutomaticUnlock(null) { true }
        assertEquals(InitialPrompt.SecurityKey, automatic.select(probe))
        assertEquals(InitialPrompt.None, automatic.select(probe))
        assertEquals(1, inspections)
        settings.setAutoUnlockMethod(AutoUnlockMethod.Biometric).bind()
        assertEquals(AutoPrompt.Biometric, availability.prompt(allMethods, 2))
    }

    @Test
    fun fido2PreferenceOnlyChecksFido2AndRequiresEnrollment() = runTest {
        val settings = repository()
        var checks = 0
        val availability = DesktopAutoUnlock(settings, YubiKeyClient { error("unexpected slot check") }) {
            checks++
            true
        }
        settings.setAutoUnlockMethod(AutoUnlockMethod.Fido2).bind()
        assertEquals(AutoPrompt.None, availability.prompt(yubiKeyOnly, 2))
        settings.setAutoUnlockBiometricFallback(false).bind()
        val prompt = assertIs<AutoPrompt.SecurityKey>(availability.prompt(allMethods, 2))
        assertFalse(prompt.biometricFallback)
        assertEquals(AutoUnlockMethod.Fido2, prompt.method)
        assertEquals(0, checks)
        assertTrue(prompt.isConnected())
        assertEquals(1, checks)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun fido2NeedsVerificationAndClearsTheResult() = runTest {
        var unlocked = false
        val form = unlockForm({ true }, method = AutoUnlockMethod.Fido2) { unlocked = true }
        val prompt = form.sideEffects.showFido2PromptFlow.first()
        assertTrue(prompt.automatic)
        assertIs<Fido2Operation.Derive>(prompt.operation)
        assertFalse(unlocked)
        val secret = ByteArray(32) { 1 }
        prompt.complete(Result.success(secret))
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(unlocked)
        assertTrue(secret.all { it == 0.toByte() })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancelledFido2PromptAllowsManualRetryAndDiscardsLateSuccess() = runTest {
        var unlocked = false
        val form = unlockForm({ true }, method = AutoUnlockMethod.Fido2) { unlocked = true }
        val prompts = mutableListOf<Fido2Prompt>()
        backgroundScope.launch { form.sideEffects.showFido2PromptFlow.collect { prompts += it } }
        runCurrent()
        val first = prompts.single()
        first.cancel()
        val late = ByteArray(32) { 1 }
        first.complete(Result.success(late))
        assertTrue(late.all { it == 0.toByte() })
        assertNotNull(form.options.fido2?.onClick).invoke()
        runCurrent()
        assertEquals(2, prompts.size)
        assertFalse(prompts.last().automatic)
        assertFalse(unlocked)
        val secret = ByteArray(32) { 1 }
        prompts.last().complete(Result.success(secret))
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(unlocked)
        assertTrue(secret.all { it == 0.toByte() })
    }

    @Test
    fun manualLockSuppressesBothMethodsBeforeDiscovery() = runTest {
        val now = Clock.System.now()
        val lock = VaultState.Unlock.LockInfo(LockReason.LOCK, now, "")
        val automatic = AutomaticUnlock(lock) { true }
        assertEquals(InitialPrompt.None, automatic.select { error("unexpected probe") })
        assertFalse(shouldPromptOnUnlock(lock, now))
        assertTrue(shouldPromptOnUnlock(lock, now + 5.minutes))
        assertTrue(shouldPromptOnUnlock(lock.copy(type = LockReason.TIMEOUT), now))
    }

    @Test
    fun unavailableKeysFallBackOnce() = runTest {
        for (failure in listOf(
            YubiKeyFailure.NO_DEVICE,
            YubiKeyFailure.MULTIPLE_DEVICES,
            YubiKeyFailure.PERMISSION_DENIED,
            YubiKeyFailure.BUSY,
        )) {
            val automatic = AutomaticUnlock(null) { true }
            assertEquals(InitialPrompt.Biometric, automatic.select { throw YubiKeyException(failure) })
            assertEquals(InitialPrompt.None, automatic.select { true })
        }
        assertEquals(InitialPrompt.Biometric, AutomaticUnlock(null) { true }.select { false })
    }

    @Test
    fun typingOrChoosingAnotherMethodWinsDuringDiscovery() = runTest {
        var idle = true
        val typing = AutomaticUnlock(null) { idle }
        val afterTyping = typing.select {
            idle = false
            true
        }
        assertEquals(InitialPrompt.None, afterTyping)
        val manual = AutomaticUnlock(null) { true }
        val afterClick = manual.select {
            manual.dismiss()
            false
        }
        assertEquals(InitialPrompt.None, afterClick)
        assertEquals(InitialPrompt.None, AutomaticUnlock(null) { false }.select { error("unexpected probe") })
    }

    @Test
    fun cancellationDoesNotStartBiometricsOrRetry() = runTest {
        val automatic = AutomaticUnlock(null) { true }
        assertFailsWith<CancellationException> { automatic.select { throw CancellationException() } }
        assertEquals(InitialPrompt.None, automatic.select { true })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun manualRequestWaitsForInspectionToReleaseDevice() = runTest {
        var inspecting = false
        val form = unlockForm(probe = {
            inspecting = true
            try {
                awaitCancellation()
            } finally {
                inspecting = false
            }
        })
        var manual = false
        backgroundScope.launch {
            form.sideEffects.showYubiKeyPromptFlow.collect {
                assertFalse(inspecting)
                manual = !assertIs<YubiKeyAuthPrompt>(it).automatic
            }
        }
        runCurrent()
        assertTrue(inspecting)
        assertNotNull(form.options.yubiKey?.onClick).invoke()
        runCurrent()
        assertTrue(manual)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun passwordEditBeforeDeliveryDropsQueuedAutomaticPrompt() = runTest {
        lateinit var form: UnlockState
        form = unlockForm(probe = {
            backgroundScope.launch { assertNotNull(form.password.onChange).invoke("typing") }
            true
        })
        backgroundScope.launch {
            form.sideEffects.showYubiKeyPromptFlow.collect { error("unexpected queued prompt") }
        }
        runCurrent()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancellingAutomaticPromptLeavesManualUnlockAvailable() = runTest {
        var unlocked = false
        val form = unlockForm(probe = { true }) { unlocked = true }
        val prompts = mutableListOf<YubiKeyAuthPrompt>()
        backgroundScope.launch {
            form.sideEffects.showYubiKeyPromptFlow.collect { prompts += assertIs<YubiKeyAuthPrompt>(it) }
        }
        runCurrent()
        val automatic = prompts.single()
        assertTrue(automatic.automatic)
        assertEquals(2, automatic.slot)
        automatic.onComplete(YubiKeyAuthCanceledException().left())
        runCurrent()
        assertFalse(unlocked)
        assertNotNull(form.options.yubiKey?.onClick).invoke()
        runCurrent()
        assertEquals(2, prompts.size)
        assertFalse(prompts.last().automatic)
        val response = ByteArray(20) { 1 }
        prompts.last().onComplete(response.right())
        // LoadingTask briefly keeps a successful operation busy before completion.
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(unlocked)
        assertTrue(response.all { it == 0.toByte() })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun automaticResponseAfterFocusLossIsDiscarded() = runTest {
        var focused = true
        var unlocked = false
        val form = unlockForm(probe = { true }, canAutoPrompt = { focused }) { unlocked = true }
        val prompt = assertIs<YubiKeyAuthPrompt>(form.sideEffects.showYubiKeyPromptFlow.first())
        val response = ByteArray(20) { 1 }
        focused = false
        prompt.onComplete(response.right())
        runCurrent()
        assertFalse(unlocked)
        assertTrue(response.all { it == 0.toByte() })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun biometricFallbackWaitsForItsCollector() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val biometric = biometricUnlock()
            for (method in listOf(AutoUnlockMethod.YubiKey, AutoUnlockMethod.Fido2)) {
                val form = unlockForm(probe = { false }, biometric = biometric, method = method)
                backgroundScope.launch {
                    form.sideEffects.showYubiKeyPromptFlow.collect { error("unexpected YubiKey prompt") }
                }
                backgroundScope.launch {
                    form.sideEffects.showFido2PromptFlow.collect { error("unexpected FIDO2 prompt") }
                }
                runCurrent()
                var prompts = 0
                backgroundScope.launch {
                    form.sideEffects.showBiometricPromptFlow.collect { prompts++ }
                }
                runCurrent()
                assertEquals(1, prompts)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun biometricUnlock(): VaultState.Unlock.WithBiometric {
        val cipher = object : LeBiometricCipher {
            override val iv = byteArrayOf()
            override fun encode(data: ByteArray) = error("unexpected encryption")
        }
        return VaultState.Unlock.WithBiometric(
            getCipher = { cipher.right() },
            getCreateIo = { error("unexpected unlock") },
            getFailureIo = { error("unexpected failure") },
            requireConfirmation = false,
        )
    }

    @Test
    fun noneDisablesAutoPromptEvenWhenBiometricsAreTheOnlyEnrollment() = runTest {
        val settings = repository()
        val availability = DesktopAutoUnlock(settings, YubiKeyClient { error("unexpected USB access") }) {
            error("unexpected FIDO2 check")
        }
        assertEquals(AutoPrompt.Biometric, availability.prompt(biometricOnly, null))
        settings.setAutoUnlockMethod(AutoUnlockMethod.None).bind()
        assertEquals(AutoPrompt.None, availability.prompt(biometricOnly, null))
        assertEquals(AutoPrompt.None, availability.prompt(allMethods, 2))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun noAutomaticPromptStillAllowsManualBiometrics() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (method in AutoUnlockMethod.entries) {
                var checks = 0
                val form = unlockForm(
                    probe = { checks++; false },
                    biometric = biometricUnlock(),
                    method = method,
                    fallback = false,
                )
                var prompts = 0
                backgroundScope.launch { form.sideEffects.showBiometricPromptFlow.collect { prompts++ } }
                backgroundScope.launch {
                    form.sideEffects.showYubiKeyPromptFlow.collect { error("unexpected YubiKey prompt") }
                }
                backgroundScope.launch {
                    form.sideEffects.showFido2PromptFlow.collect { error("unexpected FIDO2 prompt") }
                }
                runCurrent()
                assertEquals(if (method.isSecurityKey) 1 else 0, checks, method.key)
                val expected = if (method == AutoUnlockMethod.Biometric) 1 else 0
                assertEquals(expected, prompts, method.key)
                assertNotNull(form.options.biometric?.onClick).invoke()
                runCurrent()
                assertEquals(expected + 1, prompts, method.key)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun windowsShareOnePromptDecisionButKeepIndependentPasswords() = runTest {
        var checks = 0
        val submitted = mutableListOf<String>()
        val session = unlockSession(unlockScope(), probe = { checks++; true }, onPassword = { submitted += it })
        val main = session.form(unlockScope())
        val search = session.form(unlockScope())
        val first = main.first()
        val second = search.first()
        val prompts = mutableListOf<YubiKeyAuthPrompt>()
        for (form in listOf(first, second)) {
            backgroundScope.launch {
                form.sideEffects.showYubiKeyPromptFlow.collect { prompts += assertIs<YubiKeyAuthPrompt>(it) }
            }
        }
        runCurrent()
        assertEquals(1, checks)
        val prompt = prompts.single()
        assertNotNull(first.password.onChange).invoke("main")
        assertEquals("", search.first().password.text)
        assertNotNull(second.password.onChange).invoke("search")
        assertEquals("main", main.first().password.text)
        val late = ByteArray(20) { 1 }
        prompt.onComplete(late.right())
        assertTrue(late.all { it == 0.toByte() })

        val submit = assertNotNull(main.first().unlockVaultByMasterPassword)
        assertNotNull(first.password.onChange).invoke("main edited")
        submit()
        runCurrent()
        assertEquals(listOf("main edited"), submitted)
        assertTrue(search.first().options.isLoading)
        advanceTimeBy(1_000)
        assertNotNull(search.first().unlockVaultByMasterPassword).invoke()
        runCurrent()
        assertEquals(listOf("main edited", "search"), submitted)
        assertEquals("", session.form(unlockScope()).first().password.text)
    }

    private suspend fun TestScope.unlockForm(
        probe: suspend () -> Boolean,
        biometric: VaultState.Unlock.WithBiometric? = null,
        canAutoPrompt: () -> Boolean = { true },
        method: AutoUnlockMethod = AutoUnlockMethod.YubiKey,
        fallback: Boolean = true,
        onUnlock: () -> Unit = {},
    ): UnlockState {
        val scope = unlockScope()
        return unlockSession(scope, probe, biometric, canAutoPrompt, method, fallback, onUnlock).form(scope).first()
    }

    private fun TestScope.unlockScope(): RememberStateFlowScope {
        val delegate = MasterKdfTestScope(backgroundScope)
        return object : RememberStateFlowScope by delegate {
            override fun screenExecutor() = LoadingTask(delegate, backgroundScope)

            override fun launchUi(block: suspend CoroutineScope.() -> Unit): () -> Unit {
                val job = backgroundScope.launch(block = block)
                return { job.cancel() }
            }
        }
    }

    private fun unlockSession(
        scope: RememberStateFlowScope,
        probe: suspend () -> Boolean,
        biometric: VaultState.Unlock.WithBiometric? = null,
        canAutoPrompt: () -> Boolean = { true },
        method: AutoUnlockMethod = AutoUnlockMethod.YubiKey,
        fallback: Boolean = true,
        onUnlock: () -> Unit = {},
        onPassword: (String) -> Unit = { error("unexpected password submission") },
    ): UnlockSession {
        return scope.unlockStateProducer(
            clearData = object : ClearData {
                override fun invoke() = error("unexpected erase")
            },
            unlockVaultByMasterPassword = VaultState.Unlock.WithPassword(MasterKdf.Pbkdf2Legacy) {
                ioEffect { onPassword(it) }
            },
            unlockVaultByBiometric = biometric,
            canAutoPrompt = canAutoPrompt,
            autoPrompt = when (method) {
                AutoUnlockMethod.None -> AutoPrompt.None
                AutoUnlockMethod.Biometric -> AutoPrompt.Biometric
                else -> AutoPrompt.SecurityKey(method, fallback, probe)
            },
            unlockVaultByFido2 = if (method == AutoUnlockMethod.Fido2) VaultState.Unlock.WithFido2(
                getRequest = { Fido2Operation.Derive(byteArrayOf(1), ByteArray(32), ByteArray(32)) },
                getCreateIo = { ioEffect { onUnlock() } },
            ) else null,
            unlockVaultByYubiKey = if (method == AutoUnlockMethod.Fido2) null else VaultState.Unlock.WithYubiKey(
                slot = 2,
                challenge = byteArrayOf(1),
                getCreateIo = { ioEffect { onUnlock() } },
            ),
        )
    }

    private fun repository() = SettingsRepositoryImpl(
        store = JsonKeyValueStore(),
        json = Json,
        base64Service = Base64ServiceImpl(),
    )
}
