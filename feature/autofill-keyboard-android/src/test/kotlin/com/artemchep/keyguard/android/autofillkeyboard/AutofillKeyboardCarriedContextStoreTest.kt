package com.artemchep.keyguard.android.autofillkeyboard

import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardContext
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardEditor
import com.artemchep.keyguard.feature.autofillkeyboard.CarriedContexts
import com.artemchep.keyguard.feature.autofillkeyboard.ContextSource
import com.artemchep.keyguard.feature.autofillkeyboard.FieldKind
import com.artemchep.keyguard.feature.autofillkeyboard.ImeAction
import com.artemchep.keyguard.feature.autofillkeyboard.RoundTripContext
import com.artemchep.keyguard.feature.autofillkeyboard.afterScreenOpened
import kotlin.test.Test
import kotlin.test.assertEquals

class AutofillKeyboardCarriedContextStoreTest {
    private var nowMs = 1_000_000L

    private val store = AutofillKeyboardCarriedContextStore(now = { nowMs })

    private val context = AutofillKeyboardContext(
        packageName = "com.android.chrome",
        webDomain = "github.com",
        webScheme = "https",
        webView = false,
        source = ContextSource.Fresh,
        isBrowser = true,
    )

    private val editor = AutofillKeyboardEditor(
        inputSessionId = 1L,
        packageName = "com.android.chrome",
        startedAtMs = 0L,
        hostViewId = 7,
        fieldKind = FieldKind.Username,
        imeAction = ImeAction.Next,
        noPersonalizedLearning = false,
    )

    @Test
    fun `screen closed ends the round trip on the store's clock`() {
        store.update { afterScreenOpened(context, editor) }
        nowMs += 5_000L
        store.onScreenClosed()
        assertEquals(
            CarriedContexts(
                roundTrip = RoundTripContext(
                    context = context,
                    hostViewId = 7,
                    endedAtMs = nowMs,
                ),
            ),
            store.contexts.value,
        )
    }

    @Test
    fun `screen closed without a round trip changes nothing`() {
        store.onScreenClosed()
        assertEquals(CarriedContexts(), store.contexts.value)
    }
}
