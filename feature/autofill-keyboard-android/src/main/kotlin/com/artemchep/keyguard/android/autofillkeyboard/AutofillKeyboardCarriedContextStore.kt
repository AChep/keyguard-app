package com.artemchep.keyguard.android.autofillkeyboard

import android.os.SystemClock
import com.artemchep.keyguard.feature.autofillkeyboard.CarriedContexts
import com.artemchep.keyguard.feature.autofillkeyboard.afterScreenClosed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The contexts the keyboard carries from one field to another, see
 * [CarriedContexts]. App-wide: Keyguard's activity ends the round trip
 * that the keyboard service started, and the service may be destroyed in
 * between. Holds the app and website of a field or two, no vault data,
 * as the fill context store does.
 */
class AutofillKeyboardCarriedContextStore(
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private val sink = MutableStateFlow(CarriedContexts())

    val contexts: StateFlow<CarriedContexts> = sink.asStateFlow()

    fun update(transform: CarriedContexts.() -> CarriedContexts) {
        sink.update(transform)
    }

    /** Keyguard's activity went away, whether the user finished or cancelled. */
    fun onScreenClosed() {
        val nowMs = now()
        update { afterScreenClosed(nowMs) }
    }
}
