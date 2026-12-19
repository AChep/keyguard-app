package com.artemchep.keyguard.feature.keyguard.unlock

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.runtime.Composable
import arrow.core.Either
import arrow.core.None
import arrow.core.Option
import arrow.core.getOrElse
import arrow.core.identity
import arrow.core.some
import com.artemchep.keyguard.common.exception.YubiKeyAuthCanceledException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.effectTap
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.ioRaise
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.AutoUnlockMethod
import com.artemchep.keyguard.common.model.BiometricAuthException
import com.artemchep.keyguard.common.model.BiometricAuthPrompt
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.VaultState
import com.artemchep.keyguard.common.model.YubiKeyAuthPrompt
import com.artemchep.keyguard.common.usecase.ClearData
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.Validated
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.auth.common.util.validatedTitle
import com.artemchep.keyguard.feature.fido2.Fido2Prompt
import com.artemchep.keyguard.feature.fido2.Fido2PromptHost
import com.artemchep.keyguard.feature.loading.LoadingTask
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.platform.LeBiometricCipher
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val DEFAULT_PASSWORD = ""
private const val PROMPT_SHARE_TIMEOUT_MS = 5_000L

@Composable
fun unlockScreenState(
    clearData: ClearData,
    unlockVaultByMasterPassword: VaultState.Unlock.WithPassword,
    unlockVaultByBiometric: VaultState.Unlock.WithBiometric?,
    unlockVaultByYubiKey: VaultState.Unlock.WithYubiKey?,
    unlockVaultByFido2: VaultState.Unlock.WithFido2? = null,
    autoPrompt: VaultState.Unlock.AutoPrompt = VaultState.Unlock.AutoPrompt.Biometric,
    lockInfo: VaultState.Unlock.LockInfo? = null,
): Loadable<UnlockState> = produceScreenState<Loadable<UnlockState>>(
    key = "unlock",
    initial = Loadable.Loading,
    args = arrayOf(
        unlockVaultByMasterPassword,
        unlockVaultByBiometric,
        unlockVaultByYubiKey,
        unlockVaultByFido2,
        autoPrompt,
    ),
) {
    unlockStateProducer(
        clearData = clearData,
        unlockVaultByMasterPassword = unlockVaultByMasterPassword,
        unlockVaultByBiometric = unlockVaultByBiometric,
        unlockVaultByYubiKey = unlockVaultByYubiKey,
        unlockVaultByFido2 = unlockVaultByFido2,
        autoPrompt = autoPrompt,
        lockInfo = lockInfo,
    ).form(this).map { Loadable.Ok(it) }
}

fun RememberStateFlowScope.unlockStateProducer(
    clearData: ClearData,
    unlockVaultByMasterPassword: VaultState.Unlock.WithPassword,
    unlockVaultByBiometric: VaultState.Unlock.WithBiometric?,
    unlockVaultByYubiKey: VaultState.Unlock.WithYubiKey?,
    unlockVaultByFido2: VaultState.Unlock.WithFido2? = null,
    autoPrompt: VaultState.Unlock.AutoPrompt = VaultState.Unlock.AutoPrompt.Biometric,
    lockInfo: VaultState.Unlock.LockInfo? = null,
    canAutoPrompt: () -> Boolean = { true },
): UnlockSession {
    val executor = screenExecutor()
    val automatic = AutomaticUnlock(lockInfo) {
        canAutoPrompt() && !executor.isExecutingFlow.value
    }
    val prompts = UnlockPrompts(
        executor = executor,
        automatic = automatic,
        biometric = unlockVaultByBiometric?.let { UnlockVaultWithBiometric(executor, it) },
        yubiKey = unlockVaultByYubiKey?.let { UnlockVaultWithYubiKey(executor, it) },
        fido2 = unlockVaultByFido2,
    )
    val enabled = UnlockState.Options(
        lockReason = lockInfo?.reason,
        biometric = prompts.biometricButton(this),
        yubiKey = prompts.yubiKeyButton(),
        fido2 = prompts.fido2Button(),
        actions = unlockActions(clearData),
    )
    val busy = enabled.copy(
        isLoading = true,
        biometric = enabled.biometric?.copy(onClick = null),
        yubiKey = enabled.yubiKey?.copy(onClick = null),
        fido2 = enabled.fido2?.copy(onClick = null),
    )
    return UnlockSession(
        sideEffects = prompts.sideEffects(this, autoPrompt, lockInfo),
        options = executor.isExecutingFlow.map { if (it) busy else enabled },
        automatic = automatic,
        unlock = UnlockVaultWithPassword(executor, unlockVaultByMasterPassword),
    )
}

private fun RememberStateFlowScope.unlockActions(clearData: ClearData) = persistentListOf(
    FlatItemAction(
        id = "unlock.eraseData",
        icon = Icons.Outlined.Delete,
        title = Res.string.pref_item_erase_data_title.wrap(),
        text = Res.string.pref_item_erase_data_text.wrap(),
        danger = true,
        onClick = {
            clearData()
                .effectTap {
                    val exitIntent = NavigationIntent.Exit
                    navigate(exitIntent)
                }
                .attempt()
                .launchIn(GlobalScope)
        },
    ),
)

/** One prompt decision and set of unlock actions, even when multiple windows display the vault. */
class UnlockSession internal constructor(
    val sideEffects: UnlockState.SideEffects,
    val options: Flow<UnlockState.Options>,
    private val automatic: AutomaticUnlock,
    private val unlock: (String) -> Unit,
) {
    fun form(scope: RememberStateFlowScope): Flow<UnlockState> = with(scope) {
        val password = textFieldHandle("password", initial = DEFAULT_PASSWORD)
        if (password.sink.value.text.isNotEmpty()) automatic.dismiss()
        launchUi {
            try {
                awaitCancellation()
            } finally {
                password.setText(DEFAULT_PASSWORD)
            }
        }

        val edit: (String) -> Unit = { text ->
            if (text.isNotEmpty()) automatic.dismiss()
            password.onChange(text)
        }
        val submit: () -> Unit = {
            automatic.dismiss()
            // Submission can race the last edit. Validate the canonical text from this form.
            val text = password.sink.value.text
            screenScope.launch {
                val validated = validatedTitle(text)
                if (validated is Validated.Success) unlock(validated.model)
            }
        }
        combine(
            password.sink.map { cell -> cell to validatedTitle(cell.text) },
            options,
        ) { (cell, validated), options ->
            UnlockState(
                sideEffects = sideEffects,
                options = options,
                password = TextFieldModel.of(cell, password, validated, onChange = edit),
                unlockVaultByMasterPassword = submit.takeIf { validated is Validated.Success && !options.isLoading },
            )
        }
    }
}

private class UnlockPrompts(
    private val executor: LoadingTask,
    private val automatic: AutomaticUnlock,
    private val biometric: UnlockVaultWithBiometric?,
    private val yubiKey: UnlockVaultWithYubiKey?,
    private val fido2: VaultState.Unlock.WithFido2?,
) {
    private val biometricEvents = EventFlow<BiometricAuthPrompt>()
    private val yubiKeyEvents = EventFlow<YubiKeyAuthPrompt>()
    private val fido2Host = Fido2PromptHost()

    fun sideEffects(
        scope: RememberStateFlowScope,
        autoPrompt: VaultState.Unlock.AutoPrompt,
        lockInfo: VaultState.Unlock.LockInfo?,
    ): UnlockState.SideEffects {
        val key = autoPrompt as? VaultState.Unlock.AutoPrompt.SecurityKey
        val fallback: suspend () -> Unit = {
            if (key?.biometricFallback == true) biometricFallback()
        }

        // Manual events stay subscribed even when automatic prompts are disabled.
        return UnlockState.SideEffects(
            showBiometricPromptFlow = if (autoPrompt == VaultState.Unlock.AutoPrompt.Biometric) {
                biometricEvents.onStart {
                    if (shouldPromptOnUnlock(lockInfo)) biometricPrompt()?.let { emit(it) }
                }.shareIn(scope.screenScope, SharingStarted.WhileSubscribed(PROMPT_SHARE_TIMEOUT_MS))
            } else biometricEvents,
            showYubiKeyPromptFlow = if (key?.method == AutoUnlockMethod.YubiKey && yubiKey != null) {
                automatic.withInitialPrompt(
                    manual = yubiKeyEvents,
                    probe = key.isConnected,
                    fallback = fallback,
                    isAutomatic = YubiKeyAuthPrompt::automatic,
                ) { createYubiKeyPrompt(executor, yubiKey, automatic) }
            } else yubiKeyEvents,
            showFido2PromptFlow = if (key?.method == AutoUnlockMethod.Fido2 && fido2 != null) {
                automatic.withInitialPrompt(
                    manual = fido2Host.events,
                    probe = key.isConnected,
                    fallback = fallback,
                    isAutomatic = Fido2Prompt::automatic,
                ) { createAutomaticFido2Prompt(executor, fido2, automatic) }
            } else fido2Host.events,
        )
    }

    private suspend fun biometricFallback() {
        if (biometric == null) return
        // Hosts may start concurrently. Wait for the biometric collector.
        biometricEvents.subscriptionCount.first { it > 0 }
        if (!automatic.canPrompt()) return
        biometricPrompt()?.let { prompt ->
            if (automatic.canPrompt()) biometricEvents.emit(prompt)
        }
    }

    private suspend fun biometricPrompt() = biometric?.let {
        withContext(Dispatchers.Main) { createPromptOrNull(executor, it) }
    }

    fun biometricButton(scope: RememberStateFlowScope): UnlockState.Biometric? {
        val fn = biometric ?: return null
        var cached: Option<BiometricAuthPrompt?> = None
        val mutex = Mutex()
        return UnlockState.Biometric {
            automatic.dismiss()
            scope.screenScope.launch {
                val prompt = mutex.withLock {
                    cached.getOrElse {
                        createPromptOrNull(executor, fn).also { cached = it.some() }
                    }
                } ?: return@launch
                biometricEvents.emit(prompt)
            }
        }
    }

    fun yubiKeyButton() = yubiKey?.let { fn ->
        UnlockState.YubiKey {
            automatic.dismiss()
            yubiKeyEvents.emit(createYubiKeyPrompt(executor, fn))
        }
    }

    fun fido2Button() = fido2?.let { options ->
        UnlockState.Fido2 {
            automatic.dismiss()
            executor.execute(ioEffect {
                val secret = fido2Host.execute(options.getRequest())
                try { options.getCreateIo(secret).bind() } finally { secret.fill(0) }
            })
        }
    }
}

private fun createAutomaticFido2Prompt(
    executor: LoadingTask,
    options: VaultState.Unlock.WithFido2,
    automatic: AutomaticUnlock,
): Fido2Prompt? {
    val request = runCatchingNonFatal { options.getRequest() }.getOrNull() ?: return null
    return Fido2Prompt(request, automatic = true) { result ->
        val secret = result.getOrNull() ?: return@Fido2Prompt
        if (automatic.canPrompt()) {
            executor.execute(
                ioEffect { options.getCreateIo(secret).bind() },
                onCompletion = { secret.fill(0) },
            )
        } else {
            secret.fill(0)
        }
    }
}

private fun createYubiKeyPrompt(
    executor: LoadingTask,
    fn: UnlockVaultWithYubiKey,
    automatic: AutomaticUnlock? = null,
) = YubiKeyAuthPrompt(
    slot = fn.slot,
    challenge = fn.challenge,
    automatic = automatic != null,
    onComplete = { result ->
        result.fold(
            ifLeft = { exception ->
                if (automatic == null && exception !is YubiKeyAuthCanceledException) {
                    executor.execute(ioRaise<Unit>(exception))
                }
            },
            ifRight = { response ->
                if (automatic == null || automatic.canPrompt()) fn(response) else response.fill(0)
            },
        )
    },
)

private suspend fun createPromptOrNull(
    executor: LoadingTask,
    fn: UnlockVaultWithBiometric,
): BiometricAuthPrompt? = run {
    val cipher = fn.getCipher()
        .fold(
            ifLeft = { e ->
                val fakeIo = ioRaise<Unit>(e)
                executor.execute(fakeIo)
                return@run null
            },
            ifRight = ::identity,
        )
    BiometricAuthPrompt(
        title = TextHolder.Res(Res.string.unlock_biometric_auth_confirm_title),
        cipher = cipher,
        requireConfirmation = fn.requireConfirmation,
        onComplete = { result ->
            result.fold(
                ifLeft = { exception ->
                    when (exception.code) {
                        BiometricAuthException.ERROR_CANCELED,
                        BiometricAuthException.ERROR_USER_CANCELED,
                        BiometricAuthException.ERROR_NEGATIVE_BUTTON,
                            -> return@fold
                    }

                    val io = fn.getFailureIo(exception)
                    executor.execute(io)
                },
                ifRight = {
                    fn.invoke(it)
                },
            )
        },
    )
}

private class UnlockVaultWithPassword(
    private val executor: LoadingTask,
    private val getCreateIo: (String) -> IO<Unit>,
) : (String) -> Unit {
    // Create from vault state options
    constructor(
        executor: LoadingTask,
        options: VaultState.Unlock.WithPassword,
    ) : this(
        executor = executor,
        getCreateIo = options.getCreateIo,
    )

    override fun invoke(password: String) {
        val io = getCreateIo(password)
        executor.execute(io, password)
    }
}

internal class UnlockVaultWithBiometric(
    private val executor: LoadingTask,
    /**
     * A getter for the cipher to pass to the biometric
     * authentication.
     */
    val getCipher: suspend () -> Either<Throwable, LeBiometricCipher>,
    private val getCreateIo: () -> IO<Unit>,
    /**
     * Creates a failing action for a biometric prompt
     * error, performing any clean-up the error requires.
     */
    val getFailureIo: (BiometricAuthException) -> IO<Unit>,
    val requireConfirmation: Boolean,
) : (LeBiometricCipher) -> Unit {
    // Create from vault state options
    constructor(
        executor: LoadingTask,
        options: VaultState.Unlock.WithBiometric,
    ) : this(
        executor = executor,
        getCipher = options.getCipher,
        getCreateIo = options.getCreateIo,
        getFailureIo = options.getFailureIo,
        requireConfirmation = options.requireConfirmation,
    )

    override fun invoke(cipher: LeBiometricCipher) {
        runCatching {
            val io = getCreateIo()
            executor.execute(io, onCompletion = cipher::clear)
        }
            .onFailure { cipher.clear() }
            .getOrThrow()
    }
}

private class UnlockVaultWithYubiKey(
    private val executor: LoadingTask,
    val slot: Int,
    val challenge: ByteArray,
    private val getCreateIo: (ByteArray) -> IO<Unit>,
) : (ByteArray) -> Unit {
    constructor(
        executor: LoadingTask,
        options: VaultState.Unlock.WithYubiKey,
    ) : this(
        executor = executor,
        slot = options.slot,
        challenge = options.challenge,
        getCreateIo = options.getCreateIo,
    )

    override fun invoke(response: ByteArray) {
        val io = getCreateIo(response)
        executor.execute(io, onCompletion = { response.fill(0) })
    }
}
