package com.artemchep.keyguard.apple.auth

import com.artemchep.keyguard.apple.core.CoreContext
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.core.collectOnMain
import com.artemchep.keyguard.apple.core.newHeadlessStateFlowScope
import com.artemchep.keyguard.apple.throttleLatest
import com.artemchep.keyguard.common.exception.Readable
import com.artemchep.keyguard.common.exception.YubiKeyAuthCanceledException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.model.BiometricAuthPrompt
import com.artemchep.keyguard.common.model.BiometricAuthPromptSimple
import com.artemchep.keyguard.common.model.MasterKdf
import com.artemchep.keyguard.common.model.PureBiometricAuthPrompt
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.VaultState
import com.artemchep.keyguard.common.model.YubiKeyAuthPrompt
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.usecase.ClearData
import com.artemchep.keyguard.common.usecase.DisableYubiKeyUnlock
import com.artemchep.keyguard.common.usecase.EnableYubiKeyUnlock
import com.artemchep.keyguard.common.usecase.ShowMessage
import com.artemchep.keyguard.feature.fido2.asFido2AppException
import com.artemchep.keyguard.feature.keyguard.setup.setupStateProducer
import com.artemchep.keyguard.feature.keyguard.unlock.KeyPromptFocus
import com.artemchep.keyguard.feature.keyguard.unlock.UnlockSession
import com.artemchep.keyguard.feature.keyguard.unlock.UnlockState
import com.artemchep.keyguard.feature.keyguard.unlock.unlockStateProducer
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.yubikey.YubiKeyEnrollmentError
import com.artemchep.keyguard.feature.yubikey.saveEnrollment
import com.artemchep.keyguard.platform.AppleSessionMode
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.platform.lifecycle.LeLifecycleState
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.util.yubikey.YubiKeyOperation.Kind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch

/**
 * Byte length of the random challenge generated when enrolling YubiKey unlock
 * (matches the shared Android `settingYubiKeyUnlockProvider`). The challenge is
 * stored and replayed verbatim at unlock, so the length only matters at enroll.
 */
private const val YUBIKEY_CHALLENGE_LENGTH = 32

/** Byte length of the HMAC-SHA1 secret written when provisioning a slot. */
private const val YUBIKEY_SECRET_LENGTH = 20

internal class AuthController(
    private val ctx: CoreContext,
    private val authPromptHost: AuthPromptHost,
    private val fido2PromptHost: Fido2PromptController,
    lifecycle: StateFlow<LeLifecycleState>,
) {
    private val clearData: ClearData by lazy { ctx.koin.get() }
    private val enableYubiKeyUnlock: EnableYubiKeyUnlock by lazy { ctx.koin.get() }
    private val disableYubiKeyUnlock: DisableYubiKeyUnlock by lazy { ctx.koin.get() }
    private val showMessage: ShowMessage by lazy { ctx.koin.get() }

    /** Refuses a password unlock the AutoFill extension has no memory for. */
    private val autofillKdfAllows: ((MasterKdf) -> Boolean)? =
        if (ctx.koin.getOrNull<AppleSessionMode>() == AppleSessionMode.AUTOFILL) {
            platformAutofillKdfAllows()
        } else {
            null
        }

    private var latestUnlockOptions: UnlockState.Options? = null
    private var latestUnlockActionHandlers: Map<String, () -> Unit> = emptyMap()
    // Shared executor rejects simultaneous unlock/create operations across form owners.
    private val executor by lazy {
        ctx.koin.newHeadlessStateFlowScope("authentication", ctx.backgroundScope).screenExecutor()
    }
    private val prompts = AuthPromptCoordinator()
    private val unlockPromptHostActive = MutableStateFlow(false)
    private val focus = KeyPromptFocus(lifecycle)
    private val foregroundPrompt = ForegroundKeyPrompt(focus)

    fun cancelYubiKeyPrompt() {
        foregroundPrompt.cancel()
    }

    private fun formScope(key: String, scope: CoroutineScope): RememberStateFlowScope {
        val delegate = ctx.koin.newHeadlessStateFlowScope(key, scope)
        return object : RememberStateFlowScope by delegate {
            override fun screenExecutor() = executor
        }
    }

    private fun perform(action: (() -> Unit)?) {
        if (!executor.isExecutingFlow.value && !prompts.isActive.value) action?.invoke()
    }

    // Replay only the session. Each window owns its password buffer for the lifetime of its form.
    private val unlockSessions by lazy {
        channelFlow<UnlockSession?> {
            ctx.unlockUseCase().unlockPresentations(unlockPromptHostActive).collectLatest { state ->
                if (state == null) {
                    send(null)
                    return@collectLatest
                }
                coroutineScope {
                    val session = formScope("unlock", this).unlockStateProducer(
                        clearData = clearData,
                        unlockVaultByMasterPassword = state.unlockWithMasterPassword.guardedBy(autofillKdfAllows),
                        unlockVaultByBiometric = state.unlockWithBiometric,
                        unlockVaultByYubiKey = state.unlockWithYubiKey,
                        unlockVaultByFido2 = state.unlockWithFido2,
                        autoPrompt = state.autoPrompt,
                        lockInfo = state.lockInfo,
                        canAutoPrompt = { unlockPromptHostActive.value && focus.canStart(automatic = true) },
                    )
                    send(session)
                    collectUnlockPrompts(session.sideEffects, state.autoPrompt)
                }
            }
        }.shareIn(ctx.backgroundScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)
    }

    private suspend fun collectUnlockPrompts(
        effects: UnlockState.SideEffects,
        autoPrompt: VaultState.Unlock.AutoPrompt,
    ) {
        unlockPromptHostActive.collectLatest { active ->
            if (!active) return@collectLatest
            coroutineScope {
                launch {
                    effects.showBiometricPromptFlow.collect { prompt ->
                        handleBiometricPrompt(
                            prompt,
                            org.jetbrains.compose.resources.getString(Res.string.unlock_biometric_auth_confirm_title),
                        )
                    }
                }
                if (autoPrompt is VaultState.Unlock.AutoPrompt.SecurityKey) focus.awaitForeground()
                collectKeyPrompts(effects)
            }
        }
    }

    fun makeUnlockSession(): MasterPasswordSession = MasterPasswordSession { publish ->
        ctx.launchObserver {
            unlockSessions.collectLatest { session ->
                ctx.publishOnMain { publish(MasterPasswordSnapshot.empty, MasterPasswordActions()) }
                if (session != null) coroutineScope {
                    session.form(formScope("unlock.password", this))
                        .throttleLatest()
                        .combine(prompts.isActive) { form, busy ->
                            form.toMasterPasswordSnapshot(busy) to MasterPasswordActions(
                                setPassword = form.password.onChange,
                                submit = { perform(form.unlockVaultByMasterPassword) },
                            )
                        }
                        .collectOnMain { (snapshot, actions) -> publish(snapshot, actions) }
                }
            }
        }
    }

    fun observeUnlockOptions(
        onChange: (UnlockOptionsSnapshot) -> Unit,
    ): KeyguardCancellable {
        val leContext = ctx.koin.get<LeContext>()
        return ctx.launchObserver {
            unlockSessions.collectLatest { session ->
                if (session == null) {
                    ctx.publishOnMain {
                        latestUnlockOptions = null
                        latestUnlockActionHandlers = emptyMap()
                        onChange(UnlockOptionsSnapshot.empty)
                    }
                    return@collectLatest
                }
                combine(
                    session.options,
                    prompts.isActive,
                    foregroundPrompt.waitingForYubiKeyTouch,
                ) { options, busy, waitingForYubiKey ->
                    val handlers = LinkedHashMap<String, () -> Unit>()
                    val actions = options.toUnlockActionSnapshots(leContext, handlers)
                    val snapshot = options.toUnlockOptionsSnapshot(actions).copy(
                        isLoading = options.isLoading || busy,
                        waitingForYubiKey = waitingForYubiKey,
                    )
                    Triple(options, snapshot, handlers)
                }.collectOnMain { (options, snapshot, handlers) ->
                    latestUnlockOptions = options
                    latestUnlockActionHandlers = handlers
                    onChange(snapshot)
                }
            }
        }
    }

    private suspend fun collectKeyPrompts(effects: UnlockState.SideEffects) = coroutineScope {
        launch {
            effects.showYubiKeyPromptFlow.collect { prompt ->
                when (prompt) {
                    is YubiKeyAuthPrompt -> handleUnlockYubiKey(prompt)
                }
            }
        }
        effects.showFido2PromptFlow.collectLatest { prompt ->
            prompts.run(onRejected = prompt::cancel) {
                foregroundPrompt.run(prompt.automatic) { fido2PromptHost.handle(prompt) }
            }
        }
    }

    private suspend fun handleUnlockYubiKey(prompt: YubiKeyAuthPrompt) {
        prompts.run {
            if (executor.isExecutingFlow.value) return@run
            foregroundPrompt.run(prompt.automatic, showYubiKeyTouch = true) {
                authPromptHost.handleYubiKeyPrompt(prompt)
            }
        }
    }

    private suspend fun handleBiometricPrompt(prompt: PureBiometricAuthPrompt, reason: String) {
        prompts.run {
            if (!executor.isExecutingFlow.value) {
                when (prompt) {
                    is BiometricAuthPrompt -> authPromptHost.handleBiometricPrompt(prompt, reason)
                    is BiometricAuthPromptSimple -> authPromptHost.handleBiometricPromptSimple(prompt, reason)
                }
            }
        }
    }

    fun setUnlockScreenVisible(visible: Boolean) {
        unlockPromptHostActive.value = visible
    }

    fun triggerUnlockBiometric() {
        perform(latestUnlockOptions?.biometric?.onClick)
    }

    fun invokeUnlockAction(id: String) {
        perform(latestUnlockActionHandlers[id])
    }

    fun triggerUnlockYubiKey() {
        perform(latestUnlockOptions?.yubiKey?.onClick)
    }

    fun triggerUnlockFido2() { perform(latestUnlockOptions?.fido2?.onClick) }

    @Suppress("TooGenericExceptionCaught") // Report enrollment failures through the application message bus.
    fun setFido2Unlock(value: Boolean) {
        ctx.scope.launch {
            try {
                val service = ctx.koin.get<com.artemchep.keyguard.common.usecase.impl.Fido2UnlockService>()
                if (value) {
                    fido2PromptHost.run { execute -> service.enroll(execute).bind() }
                } else {
                    service.disable().bind()
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                val readable = error.asFido2AppException() as Readable
                val leContext = ctx.koin.get<LeContext>()
                showMessage.copy(ToastMessage(type = ToastMessage.Type.ERROR,
                    title = textResource(readable.title, leContext), text = textResource(readable.text, leContext)))
            }
        }
    }

    fun setYubiKeyUnlock(
        value: Boolean,
        slot: Int,
        provision: Boolean,
        overwrite: Boolean,
        onResult: (YubiKeyEnrollmentErrorSnapshot?) -> Unit,
    ): KeyguardCancellable {
        val job = ctx.scope.launch(Dispatchers.Default) {
            val error = if (value) {
                runCatching { enrollYubiKey(slot, provision, overwrite) }.getOrElse {
                    it.throwIfFatalOrCancellation()
                    val operation = if (provision) Kind.Provision else Kind.ChallengeResponse
                    YubiKeyEnrollmentError.from(it, operation, slot)
                }
            } else {
                runCatching { disableYubiKeyUnlock().bind() }.onFailure {
                    it.throwIfFatalOrCancellation()
                    postYubiKeyEnrollError(it)
                }
                null
            }
            val snapshot = error?.snapshot(ctx.koin.get())
            ctx.publishOnMain { onResult(snapshot) }
        }
        return KeyguardCancellable(job)
    }

    private suspend fun enrollYubiKey(slot: Int, provision: Boolean, overwrite: Boolean): YubiKeyEnrollmentError? {
        require(slot == 1 || slot == 2) { "YubiKey slot must be 1 or 2." }
        val cryptoGenerator = ctx.koin.get<CryptoGenerator>()
        val challenge = cryptoGenerator.seed(YUBIKEY_CHALLENGE_LENGTH)
        val response = if (provision) {
            val secret = cryptoGenerator.seed(YUBIKEY_SECRET_LENGTH)
            try {
                authPromptHost.runYubiKeyProvision(slot, secret, challenge, overwrite)
            } finally {
                secret.fill(0)
            }
        } else {
            authPromptHost.runYubiKeyChallengeResponse(slot, challenge)
        }
        return try {
            enableYubiKeyUnlock.saveEnrollment(slot, challenge, response, provision)
        } finally {
            response.fill(0)
        }
    }

    private suspend fun postYubiKeyEnrollError(e: Throwable) {
        if (e is YubiKeyAuthCanceledException || e is kotlinx.coroutines.CancellationException) return
        val leContext = ctx.koin.get<LeContext>()
        val title: String
        val text: String?
        if (e is Readable) {
            title = textResource(e.title, leContext)
            text = textResource(e.text, leContext)
        } else {
            title = textResource(Res.string.yubikey_error_title, leContext)
            text = e.message
        }
        showMessage.copy(
            ToastMessage(
                type = ToastMessage.Type.ERROR,
                title = title,
                text = text,
            ),
        )
    }

    fun makeSetupSession(): MasterPasswordSession = MasterPasswordSession { publish ->
        ctx.launchObserver {
            ctx.unlockUseCase().collectLatest { state ->
                ctx.publishOnMain { publish(MasterPasswordSnapshot.empty, MasterPasswordActions()) }
                if (state is VaultState.Create) coroutineScope {
                    val stateFlow = formScope("setup", this)
                        .setupStateProducer(
                            createVaultWithMasterPassword = state.createWithMasterPassword,
                            createVaultWithMasterPasswordAndBiometric = state.createWithMasterPasswordAndBiometric,
                            measureMasterKdf = ctx.koin.get(),
                        )
                        .throttleLatest()
                        .shareIn(this, SharingStarted.Eagerly, replay = 1)
                    launch {
                        val effects = stateFlow.mapNotNull { it.getOrNull()?.sideEffects }.first()
                        effects.showBiometricPromptFlow.collect { prompt ->
                            handleBiometricPrompt(
                                prompt,
                                org.jetbrains.compose.resources.getString(
                                    Res.string.setup_biometric_auth_confirm_title,
                                ),
                            )
                        }
                    }
                    stateFlow.combine(prompts.isActive) { loadable, busy ->
                        val form = loadable.getOrNull()
                        form.toMasterPasswordSnapshot(busy) to MasterPasswordActions(
                            setPassword = form?.password?.onChange,
                            setBiometric = form?.biometric?.onChange,
                            setCrashlytics = form?.crashlytics?.onChange,
                            kdf = form?.kdf?.toMasterKdfHandlers() ?: MasterKdfHandlers(),
                            setKdfExpanded = form?.onKdfExpandedChange,
                            submit = { perform(form?.onCreateVault) },
                        )
                    }.collectOnMain { (snapshot, actions) -> publish(snapshot, actions) }
                }
            }
        }
    }
}

/**
 * Prepare the next one-shot check when the last unlock window closes. Showing a window
 * must keep its form mounted: SwiftUI reports visibility from the loaded form itself.
 * The Vault menu still needs the locked-state actions while all windows are closed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<VaultState>.unlockPresentations(
    visible: StateFlow<Boolean>,
): Flow<VaultState.Unlock?> = map { it as? VaultState.Unlock }
    .distinctUntilChanged()
    .transformLatest { locked ->
        emit(locked)
        if (locked?.autoPrompt is VaultState.Unlock.AutoPrompt.SecurityKey) {
            visible.drop(1).collect { shown ->
                if (!shown) emit(locked)
            }
        }
    }
