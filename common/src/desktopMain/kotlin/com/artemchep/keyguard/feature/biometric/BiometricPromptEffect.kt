package com.artemchep.keyguard.feature.biometric

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import arrow.core.left
import arrow.core.right
import com.artemchep.autotype.biometricsVerify
import com.artemchep.keyguard.common.model.BiometricAuthPrompt
import com.artemchep.keyguard.common.model.BiometricAuthPromptSimple
import com.artemchep.keyguard.common.model.PureBiometricAuthPrompt
import com.artemchep.keyguard.common.service.session.VaultSessionLocker
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.platform.LocalLeContext
import com.artemchep.keyguard.ui.CollectedEffect
import com.artemchep.keyguard.ui.LocalComposeWindow
import com.artemchep.keyguard.ui.LocalWindowSystemPrompts
import com.artemchep.keyguard.ui.track
import com.artemchep.keyguard.ui.nativeWindowHandle
import kotlinx.coroutines.flow.Flow
import org.koin.compose.koinInject

@Composable
actual fun BiometricPromptEffect(flow: Flow<PureBiometricAuthPrompt>) {
    val context by rememberUpdatedState(LocalLeContext)
    val lifecycle by rememberUpdatedState(LocalLifecycleOwner.current)
    val promptHost = koinInject<BiometricPromptHost>()
    val window = LocalComposeWindow.current
    val windowHandle = remember(window) { window.nativeWindowHandle ?: 0L }
    val systemPrompts = LocalWindowSystemPrompts.current
    val sessionLocker = koinInject<VaultSessionLocker>()
    CollectedEffect(flow) { event ->
        // We want the screen to be visible and on front, when the biometric
        // prompt is popping up. Only wait once: the prompt takes the focus
        // and pauses the window, the result must not wait for a resume.
        lifecycle.lifecycle.withResumed {}
        when (event) {
            is BiometricAuthPrompt -> {
                val title = textResource(event.title, context)
                kotlin.runCatching {
                    systemPrompts.track(sessionLocker) {
                        promptHost.materialize(
                            request = BiometricPromptRequest(title, windowHandle),
                            cipher = event.cipher,
                        )
                    }
                }.fold(
                    onSuccess = {
                        runCatching {
                            event.onComplete(event.cipher.right())
                        }
                            .onFailure { event.cipher.clear() }
                            .getOrThrow()
                    },
                    onFailure = {
                        event.cipher.clear()
                        val result = it.toBiometricAuthException(context)
                            .left()
                        event.onComplete(result)
                    },
                )
            }

            is BiometricAuthPromptSimple -> {
                val title = textResource(event.title, context)
                kotlin.runCatching {
                    systemPrompts.track(sessionLocker) {
                        biometricsVerify(
                            windowHandle = windowHandle,
                            title = title,
                        )
                    }
                }.fold(
                    onSuccess = {
                        val result = Unit.right()
                        event.onComplete(result)
                    },
                    onFailure = {
                        val result = it.toBiometricAuthException(context)
                            .left()
                        event.onComplete(result)
                    },
                )
            }
        }
    }
}
