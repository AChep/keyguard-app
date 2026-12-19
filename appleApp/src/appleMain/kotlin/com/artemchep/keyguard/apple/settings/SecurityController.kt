package com.artemchep.keyguard.apple.settings

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AutoUnlockMethod
import com.artemchep.keyguard.common.model.BiometricAuthException
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.UnlockAvailability
import com.artemchep.keyguard.common.service.settings.SettingsReadWriteRepository
import com.artemchep.keyguard.common.usecase.DisableBiometric
import com.artemchep.keyguard.common.usecase.EnableBiometric
import com.artemchep.keyguard.common.usecase.GetBiometricTimeout
import com.artemchep.keyguard.common.usecase.GetBiometricTimeoutVariants
import com.artemchep.keyguard.common.usecase.GetClipboardAutoClear
import com.artemchep.keyguard.common.usecase.GetClipboardAutoClearVariants
import com.artemchep.keyguard.common.usecase.GetConcealFields
import com.artemchep.keyguard.common.usecase.GetGeneratorHistoryRetention
import com.artemchep.keyguard.common.usecase.GetGravatar
import com.artemchep.keyguard.common.usecase.GetMasterKdf
import com.artemchep.keyguard.common.usecase.GetHistoryRetentionVariants
import com.artemchep.keyguard.common.usecase.GetUnlockAvailability
import com.artemchep.keyguard.common.usecase.GetVaultLockAfterReboot
import com.artemchep.keyguard.common.usecase.GetVaultLockAfterTimeout
import com.artemchep.keyguard.common.usecase.GetVaultLockAfterTimeoutVariants
import com.artemchep.keyguard.common.usecase.GetVaultPersist
import com.artemchep.keyguard.common.usecase.GetWebsiteIcons
import com.artemchep.keyguard.common.usecase.PutBiometricTimeout
import com.artemchep.keyguard.common.usecase.PutClipboardAutoClear
import com.artemchep.keyguard.common.usecase.PutConcealFields
import com.artemchep.keyguard.common.usecase.PutGeneratorHistoryRetention
import com.artemchep.keyguard.common.usecase.PutGravatar
import com.artemchep.keyguard.common.usecase.PutVaultLockAfterReboot
import com.artemchep.keyguard.common.usecase.PutVaultLockAfterTimeout
import com.artemchep.keyguard.common.usecase.PutVaultPersist
import com.artemchep.keyguard.common.usecase.PutWebsiteIcons
import com.artemchep.keyguard.common.usecase.ShowMessage
import com.artemchep.keyguard.feature.home.settings.component.autoUnlockOptions
import com.artemchep.keyguard.feature.home.settings.component.formatHistoryRetention
import com.artemchep.keyguard.feature.home.settings.component.formatMasterKdfSummary
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.apple.core.CoreContext
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.core.evaluateBiometrics
import com.artemchep.keyguard.apple.model.SettingOptionSnapshot
import com.artemchep.keyguard.platform.LeBiometricCipherApple
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.format
import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString

/** Items the common providers hide on Apple are intentionally not surfaced. */
internal class SecurityController(
    private val ctx: CoreContext,
) {
    private val settings: SettingsReadWriteRepository by lazy { ctx.koin.get() }
    private val getVaultPersist: GetVaultPersist by lazy { ctx.koin.get() }
    private val putVaultPersist: PutVaultPersist by lazy { ctx.koin.get() }
    private val getVaultLockAfterReboot: GetVaultLockAfterReboot by lazy { ctx.koin.get() }
    private val putVaultLockAfterReboot: PutVaultLockAfterReboot by lazy { ctx.koin.get() }
    private val getVaultLockAfterTimeout: GetVaultLockAfterTimeout by lazy { ctx.koin.get() }
    private val getVaultLockAfterTimeoutVariants: GetVaultLockAfterTimeoutVariants by lazy { ctx.koin.get() }
    private val putVaultLockAfterTimeout: PutVaultLockAfterTimeout by lazy { ctx.koin.get() }
    private val getClipboardAutoClear: GetClipboardAutoClear by lazy { ctx.koin.get() }
    private val getClipboardAutoClearVariants: GetClipboardAutoClearVariants by lazy { ctx.koin.get() }
    private val putClipboardAutoClear: PutClipboardAutoClear by lazy { ctx.koin.get() }
    private val getConcealFields: GetConcealFields by lazy { ctx.koin.get() }
    private val putConcealFields: PutConcealFields by lazy { ctx.koin.get() }
    private val getWebsiteIcons: GetWebsiteIcons by lazy { ctx.koin.get() }
    private val putWebsiteIcons: PutWebsiteIcons by lazy { ctx.koin.get() }
    private val getGeneratorHistoryRetention: GetGeneratorHistoryRetention by lazy { ctx.koin.get() }
    private val getHistoryRetentionVariants: GetHistoryRetentionVariants by lazy { ctx.koin.get() }
    private val putGeneratorHistoryRetention: PutGeneratorHistoryRetention by lazy { ctx.koin.get() }
    private val getGravatar: GetGravatar by lazy { ctx.koin.get() }
    private val putGravatar: PutGravatar by lazy { ctx.koin.get() }
    private val getUnlockAvailability: GetUnlockAvailability by lazy { ctx.koin.get() }
    private val getBiometricTimeout: GetBiometricTimeout by lazy { ctx.koin.get() }
    private val getBiometricTimeoutVariants: GetBiometricTimeoutVariants by lazy { ctx.koin.get() }
    private val putBiometricTimeout: PutBiometricTimeout by lazy { ctx.koin.get() }
    private val enableBiometric: EnableBiometric by lazy { ctx.koin.get() }
    private val disableBiometric: DisableBiometric by lazy { ctx.koin.get() }
    private val getMasterKdf: GetMasterKdf by lazy { ctx.koin.get() }

    private var latestLockTimeoutVariants: List<Duration> = emptyList()
    private var latestHistoryRetentionVariants: List<Duration> = emptyList()
    private var latestClipboardAutoClearVariants: List<Duration> = emptyList()
    private var latestBiometricTimeoutVariants: List<Duration> = emptyList()

    private data class UnlockSettings(
        val availability: UnlockAvailability,
        val timeout: Duration,
        val timeoutVariants: List<Duration>,
    )

    fun observeSecuritySettings(
        onChange: (SecuritySettingsSnapshot) -> Unit,
    ): KeyguardCancellable {
        val leContext = ctx.koin.get<LeContext>()
        val vaultFlow = combine(
            getVaultPersist(),
            getVaultLockAfterReboot(),
            getMasterKdf().map { kdf -> formatMasterKdfSummary(kdf, leContext) },
            ::Triple,
        )
        val historyRetentionFlow = combine(
            getGeneratorHistoryRetention(),
            getHistoryRetentionVariants(),
        ) { current, variants -> current to variants }
        val lockFlow = combine(
            getVaultLockAfterTimeout(),
            getVaultLockAfterTimeoutVariants(),
        ) { current, variants -> current to variants }
        val clipFlow = combine(
            getClipboardAutoClear(),
            getClipboardAutoClearVariants(),
        ) { current, variants -> current to variants }
        val visualsFlow = combine(
            getConcealFields(),
            getWebsiteIcons(),
            getGravatar(),
        ) { conceal, websiteIcons, gravatar -> Triple(conceal, websiteIcons, gravatar) }
        val unlockFlow = combine(
            getUnlockAvailability(),
            getBiometricTimeout(),
            getBiometricTimeoutVariants(),
        ) { availability, timeout, variants ->
            UnlockSettings(
                availability = availability,
                timeout = timeout,
                timeoutVariants = variants.takeIf { availability.methods.biometric.enrolled }.orEmpty(),
            )
        }
        val visualsAndUnlockFlow = combine(visualsFlow, unlockFlow) { visuals, unlock -> visuals to unlock }
        val job = ctx.scope.launch {
            combine(
                vaultFlow,
                historyRetentionFlow,
                lockFlow,
                clipFlow,
                visualsAndUnlockFlow,
            ) { (persist, lockAfterReboot, masterKdfSummary), (retention, variants), lock, clip, (visuals, unlock) ->
                latestHistoryRetentionVariants = variants
                latestLockTimeoutVariants = lock.second
                latestClipboardAutoClearVariants = clip.second
                latestBiometricTimeoutVariants = unlock.timeoutVariants
                val methods = unlock.availability.methods
                val fallback = unlock.availability.biometricFallback
                SecuritySettingsSnapshot(
                    loaded = true,
                    vaultPersist = persist,
                    // The shared session persister does not enforce this policy.
                    // Do not offer an unenforced security setting in native apps.
                    lockAfterRebootVisible = false,
                    lockAfterReboot = lockAfterReboot,
                    lockTimeoutTitle = lockAfterTimeoutTitle(lock.first, leContext),
                    lockTimeoutOptions = lock.second.map { duration ->
                        SettingOptionSnapshot(
                            id = duration.inWholeMilliseconds.toString(),
                            title = lockAfterTimeoutTitle(duration, leContext),
                            selected = duration == lock.first,
                        )
                    },
                    clipboardAutoClearTitle = clipboardAutoClearTitle(clip.first, leContext),
                    clipboardAutoClearOptions = clip.second.map { duration ->
                        SettingOptionSnapshot(
                            id = duration.inWholeMilliseconds.toString(),
                            title = clipboardAutoClearTitle(duration, leContext),
                            selected = duration == clip.first,
                        )
                    },
                    generatorHistoryRetentionTitle = formatHistoryRetention(retention, leContext),
                    generatorHistoryRetentionOptions = historyRetentionOptions(retention, variants, leContext),
                    conceal = visuals.first,
                    websiteIcons = visuals.second,
                    gravatar = visuals.third,
                    biometricUnlockSupported = methods.biometric.supported,
                    biometricUnlockEnabled = methods.biometric.enrolled,
                    biometricTimeoutTitle = biometricTimeoutTitle(unlock.timeout, leContext),
                    biometricTimeoutOptions = unlock.timeoutVariants.map { duration ->
                        SettingOptionSnapshot(
                            id = duration.inWholeMilliseconds.toString(),
                            title = biometricTimeoutTitle(duration, leContext),
                            selected = duration == unlock.timeout,
                        )
                    },
                    yubiKeyUnlockSupported = methods.yubiKey.supported,
                    yubiKeyUnlockEnabled = methods.yubiKey.enrolled,
                    autoUnlockOptions = unlock.availability.autoUnlockOptions(leContext).map {
                        SettingOptionSnapshot(id = it.method.key, title = it.title, selected = it.selected)
                    },
                    autoUnlockFallbackVisible = fallback != null,
                    autoUnlockFallback = fallback == true,
                    fido2UnlockSupported = methods.fido2.supported,
                    fido2UnlockEnabled = methods.fido2.enrolled,
                    masterKdfSummary = masterKdfSummary,
                )
            }.collect { onChange(it) }
        }
        return KeyguardCancellable(job)
    }

    fun setAutoUnlockMethod(value: String) {
        val method = AutoUnlockMethod.entries.firstOrNull { it.key == value } ?: return
        settings.setAutoUnlockMethod(method).launchIn(ctx.scope)
    }

    fun setAutoUnlockFallback(value: Boolean) {
        settings.setAutoUnlockBiometricFallback(value).launchIn(ctx.scope)
    }

    fun setBiometricUnlock(value: Boolean) {
        ctx.scope.launch(Dispatchers.Default) {
            try {
                if (value) {
                    val withBiometric = enableBiometric(null).bind()
                    val cipher = withBiometric.getCipher() as LeBiometricCipherApple
                    val exception = evaluateBiometrics(
                        reason = getString(Res.string.pref_item_biometric_unlock_confirm_title),
                    ) { context -> cipher.materialize(context) }
                    if (exception != null) throw exception
                    withBiometric.getCreateIo().bind()
                } else {
                    disableBiometric().bind()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e is BiometricAuthException && e.code in setOf(
                        BiometricAuthException.ERROR_USER_CANCELED,
                        BiometricAuthException.ERROR_CANCELED,
                        BiometricAuthException.ERROR_NEGATIVE_BUTTON,
                    )) return@launch
                ctx.koin.get<ShowMessage>().copy(
                    ToastMessage(
                        type = ToastMessage.Type.ERROR,
                        title = getString(Res.string.unlock_biometric_auth_failed),
                        text = e.message,
                    ),
                )
            }
        }
    }

    private suspend fun lockAfterTimeoutTitle(duration: Duration, context: LeContext): String =
        when (duration) {
            Duration.ZERO -> textResource(Res.string.pref_item_lock_vault_after_delay_immediately_text, context)
            Duration.INFINITE -> textResource(Res.string.pref_item_lock_vault_after_delay_never_text, context)
            else -> duration.format(context)
        }

    private suspend fun clipboardAutoClearTitle(duration: Duration, context: LeContext): String =
        when (duration) {
            Duration.ZERO -> textResource(Res.string.pref_item_clipboard_auto_clear_immediately_text, context)
            Duration.INFINITE -> textResource(Res.string.pref_item_clipboard_auto_clear_never_text, context)
            else -> duration.format(context)
        }

    private suspend fun biometricTimeoutTitle(duration: Duration, context: LeContext): String =
        when (duration) {
            Duration.ZERO -> textResource(Res.string.pref_item_require_app_password_immediately_text, context)
            Duration.INFINITE -> textResource(Res.string.pref_item_require_app_password_never_text, context)
            else -> duration.format(context)
        }

    fun setVaultPersist(value: Boolean) {
        putVaultPersist(value).launchIn(ctx.scope)
    }

    fun setVaultLockAfterReboot(value: Boolean) {
        putVaultLockAfterReboot(value).launchIn(ctx.scope)
    }

    fun setVaultLockTimeout(optionId: String) {
        val duration = latestLockTimeoutVariants
            .firstOrNull { it.inWholeMilliseconds.toString() == optionId }
            ?: return
        putVaultLockAfterTimeout(duration).launchIn(ctx.scope)
    }

    fun setBiometricTimeout(optionId: String) {
        val duration = latestBiometricTimeoutVariants
            .firstOrNull { it.inWholeMilliseconds.toString() == optionId }
            ?: return
        putBiometricTimeout(duration).launchIn(ctx.scope)
    }

    fun setClipboardAutoClear(optionId: String) {
        val duration = latestClipboardAutoClearVariants
            .firstOrNull { it.inWholeMilliseconds.toString() == optionId }
            ?: return
        putClipboardAutoClear(duration).launchIn(ctx.scope)
    }

    fun setGeneratorHistoryRetention(optionId: String) {
        val duration = latestHistoryRetentionVariants
            .firstOrNull { it.inWholeMilliseconds.toString() == optionId }
            ?: return
        putGeneratorHistoryRetention(duration).launchIn(ctx.scope)
    }

    fun setConcealFields(value: Boolean) {
        putConcealFields(value).launchIn(ctx.scope)
    }

    fun setWebsiteIcons(value: Boolean) {
        putWebsiteIcons(value).launchIn(ctx.scope)
    }

    fun setGravatar(value: Boolean) {
        putGravatar(value).launchIn(ctx.scope)
    }
}

internal suspend fun historyRetentionOptions(
    current: Duration,
    variants: List<Duration>,
    context: LeContext,
): List<SettingOptionSnapshot> = variants.map { duration ->
    SettingOptionSnapshot(
        id = duration.inWholeMilliseconds.toString(),
        title = formatHistoryRetention(duration, context),
        selected = duration == current,
    )
}
