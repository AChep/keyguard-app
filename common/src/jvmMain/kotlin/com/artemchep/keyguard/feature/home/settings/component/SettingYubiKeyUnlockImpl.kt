package com.artemchep.keyguard.feature.home.settings.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import arrow.core.Either
import arrow.core.partially1
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.model.YubiKeyAuthPrompt
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.vault.FingerprintReadRepository
import com.artemchep.keyguard.common.usecase.DisableYubiKeyUnlock
import com.artemchep.keyguard.common.usecase.EnableYubiKeyUnlock
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.yubikey.YubiKeyEnrollmentError
import com.artemchep.keyguard.feature.yubikey.YubiKeyEnrollmentErrorDialog
import com.artemchep.keyguard.feature.yubikey.YubiKeyPromptEffect
import com.artemchep.keyguard.feature.yubikey.YubiKeyProvisionEffect
import com.artemchep.keyguard.feature.yubikey.YubiKeyProvisionProbeEffect
import com.artemchep.keyguard.feature.yubikey.YubiKeyProvisionProbePrompt
import com.artemchep.keyguard.feature.yubikey.YubiKeyProvisionPrompt
import com.artemchep.keyguard.feature.yubikey.saveEnrollment
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.LocalLeContext
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.SwitchExpressive
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.KeyguardYubiKey
import com.artemchep.keyguard.util.yubikey.YubiKeyOperation.Kind
import kotlinx.collections.immutable.PersistentList
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

private const val YUBIKEY_CHALLENGE_LENGTH = 32
private const val YUBIKEY_SECRET_LENGTH = 20

private const val YUBIKEY_SLOTS_COUNT = 2


fun settingYubiKeyUnlockProvider(
    fingerprintReadRepository: FingerprintReadRepository,
    getVaultSession: GetVaultSession,
    enableYubiKeyUnlock: EnableYubiKeyUnlock,
    disableYubiKeyUnlock: DisableYubiKeyUnlock,
    cryptoGenerator: CryptoGenerator,
    windowCoroutineScope: WindowCoroutineScope,
): SettingComponent = combine(
    fingerprintReadRepository.get(),
    getVaultSession(),
) { tokens, session ->
    if (tokens == null || session !is MasterSession.Key || CurrentPlatform.hasWatch()) {
        return@combine null
    }

    SettingIi(
        platformClasses = listOf(
            Platform.Mobile.Android::class,
            Platform.Desktop::class,
        ),
        search = SettingIi.Search(
            group = "biometric",
            tokens = listOf(
                "yubikey",
                "unlock",
                "slot",
            ),
        ),
    ) {
        val context = LocalLeContext
        val translator = remember(context) {
            TranslatorScope.of(context)
        }

        val navigationController = LocalNavigationController.current
        val probeSink = remember {
            EventFlow<YubiKeyProvisionProbePrompt>()
        }
        val provisionSink = remember {
            EventFlow<YubiKeyProvisionPrompt>()
        }

        val challengeSink = remember { EventFlow<YubiKeyAuthPrompt>() }
        var enrollmentError by remember { mutableStateOf<YubiKeyEnrollmentError?>(null) }

        fun completeEnrollment(
            slot: Int,
            challenge: ByteArray,
            operation: Kind,
        ): (Either<Throwable, ByteArray>) -> Unit = { result ->
            result.fold(
                ifLeft = { error ->
                    enrollmentError = YubiKeyEnrollmentError.from(error, operation, slot)
                },
                ifRight = { response ->
                    windowCoroutineScope.launch {
                        enrollmentError = enableYubiKeyUnlock.saveEnrollment(
                            slot, challenge, response, provisioned = operation == Kind.Provision,
                        )
                    }.invokeOnCompletion { response.fill(0) }
                },
            )
        }

        fun useExistingSlot(slot: Int) {
            val challenge = cryptoGenerator.seed(length = YUBIKEY_CHALLENGE_LENGTH)
            challengeSink.emit(
                YubiKeyAuthPrompt(slot, challenge, completeEnrollment(slot, challenge, Kind.ChallengeResponse)),
            )
        }

        fun launchProvisioning(slot: Int, overwrite: Boolean) {
            val challenge = cryptoGenerator.seed(length = YUBIKEY_CHALLENGE_LENGTH)
            val prompt = YubiKeyProvisionPrompt(
                slot = slot,
                challenge = challenge,
                secret = cryptoGenerator.seed(length = YUBIKEY_SECRET_LENGTH),
                overwrite = overwrite,
                onComplete = completeEnrollment(slot, challenge, Kind.Provision),
            )
            provisionSink.emit(prompt)
        }

        fun confirmProvisioning(slot: Int, overwrite: Boolean) {
            windowCoroutineScope.launch {
                val route = registerRouteResultReceiver(
                    route = ConfirmationRoute(
                        args = ConfirmationRoute.Args(
                            title = translator.translate(Res.string.pref_item_yubikey_unlock_confirm_title),
                            message = translator.provisioningMessage(slot, overwrite),
                        ),
                    ),
                ) { result ->
                    if (result is ConfirmationResult.Confirm) {
                        launchProvisioning(slot, overwrite)
                    }
                }
                navigationController.queue(
                    NavigationIntent.NavigateToRoute(route),
                )
            }
        }

        fun launchEnrollment(slot: Int) {
            val prompt = YubiKeyProvisionProbePrompt(
                slot = slot,
                onComplete = { result ->
                    result.fold(
                        ifLeft = { error ->
                            enrollmentError = YubiKeyEnrollmentError.from(error, Kind.Inspect, slot)
                        },
                        ifRight = { probe ->
                            confirmProvisioning(
                                slot = probe.slot,
                                overwrite = probe.isConfigured,
                            )
                        },
                    )
                },
            )
            probeSink.emit(prompt)
        }

        val dropdown = buildContextItems {
            section {
                for (slot in 1..YUBIKEY_SLOTS_COUNT) {
                    val action = FlatItemAction(
                        leading = {
                            Box(
                                modifier = Modifier
                                    .width(24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = slot.toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        },
                        title = TextHolder.Res(Res.string.pref_item_yubikey_unlock_provision_slot_title),
                        onClick = ::launchEnrollment
                            .partially1(slot),
                    )
                    this += action
                }
            }
            section {
                if (tokens.yubiKey == null) {
                    return@section
                }

                this += FlatItemAction(
                    title = Res.string.pref_item_yubikey_unlock_disable_title.wrap(),
                    onClick = {
                        disableYubiKeyUnlock()
                            .launchIn(windowCoroutineScope)
                    },
                )
            }
        }

        SettingYubiKeyUnlock(
            slot = tokens.yubiKey?.slot,
            dropdown = dropdown,
        )

        YubiKeyProvisionProbeEffect(probeSink)
        YubiKeyProvisionEffect(provisionSink)
        YubiKeyPromptEffect(challengeSink)
        enrollmentError?.let { error ->
            YubiKeyEnrollmentErrorDialog(
                error = error,
                onRetry = {
                    enrollmentError = null
                    if (error.retryWithExistingSlot) {
                        useExistingSlot(error.slot)
                    } else {
                        // Verification may have failed after a write. Inspect and confirm again.
                        launchEnrollment(error.slot)
                    }
                },
                onDismiss = { enrollmentError = null },
            )
        }
    }
}

private suspend fun TranslatorScope.provisioningMessage(slot: Int, overwrite: Boolean): String {
    val message = if (overwrite) {
        Res.string.pref_item_yubikey_unlock_confirm_message_configured
    } else {
        Res.string.pref_item_yubikey_unlock_confirm_message_empty
    }
    return translate(message, slot.toString()) + "\n\n" + translate(Res.string.yubikey_provision_warning)
}

@Composable
private fun SettingYubiKeyUnlock(
    slot: Int?,
    dropdown: PersistentList<ContextItem>,
) {
    val title = stringResource(Res.string.pref_item_yubikey_unlock_title)
    val text = when (slot) {
        null -> null
        else -> stringResource(
            Res.string.pref_item_yubikey_unlock_text_on_slot_n,
            slot.toString(),
        )
    }
    LocalSettingPaneComponents.current.KgPicker(
        icon = Icons.Outlined.KeyguardYubiKey,
        title = {
            Text(
                text = title,
            )
        },
        titleText = title,
        text = if (text != null) {
            // composable
            {
                Text(
                    text = text,
                )
            }
        } else {
            null
        },
        trailing = {
            CompositionLocalProvider(
                LocalMinimumInteractiveComponentSize provides Dp.Unspecified,
            ) {
                SwitchExpressive(
                    checked = slot != null,
                    enabled = true,
                    onCheckedChange = null,
                )
            }
        },
        dropdown = dropdown,
    )
}
