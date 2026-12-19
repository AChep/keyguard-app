package com.artemchep.keyguard.core.session.usecase

import androidx.biometric.BiometricManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformWhile

/**
 * Emits the result of [canAuthenticate] and checks again on each of
 * the [resumeEvents] until it returns [BiometricManager.BIOMETRIC_SUCCESS].
 *
 * Android has no callback for these changes, and a failure may be
 * transient, for example while the sensor driver restarts. It stops
 * after a success, so an available option never disappears.
 */
internal fun biometricAuthenticateCodeFlow(
    canAuthenticate: () -> Int,
    resumeEvents: Flow<Unit>,
): Flow<Int> = resumeEvents
    .onStart { emit(Unit) }
    .map { canAuthenticate() }
    .transformWhile { code ->
        emit(code)
        code != BiometricManager.BIOMETRIC_SUCCESS
    }
    .distinctUntilChanged()
