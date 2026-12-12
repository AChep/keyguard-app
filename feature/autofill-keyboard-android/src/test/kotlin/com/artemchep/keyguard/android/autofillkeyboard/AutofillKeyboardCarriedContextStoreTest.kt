package com.artemchep.keyguard.android.autofillkeyboard

import com.artemchep.keyguard.android.autofill.AutofillFillContext
import com.artemchep.keyguard.common.model.AutofillFormKind
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardContext
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardEditor
import com.artemchep.keyguard.feature.autofillkeyboard.CarriedContexts
import com.artemchep.keyguard.feature.autofillkeyboard.ContextResolution
import com.artemchep.keyguard.feature.autofillkeyboard.ContextSource
import com.artemchep.keyguard.feature.autofillkeyboard.FieldKind
import com.artemchep.keyguard.feature.autofillkeyboard.ImeAction
import com.artemchep.keyguard.feature.autofillkeyboard.RoundTripContext
import com.artemchep.keyguard.feature.autofillkeyboard.afterScreenOpened
import com.artemchep.keyguard.feature.autofillkeyboard.resolveContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals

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
    fun `renderer evidence reaches keyboard matching and the picker without an origin`() {
        val app = editor.copy(packageName = "com.acme.mobile")
        val fill = AutofillFillContext(
            applicationId = app.packageName,
            webDomain = null,
            webScheme = null,
            webView = false,
            focusedId = null,
            fieldIds = emptySet(),
            receivedAtElapsedMs = app.startedAtMs,
            formKind = AutofillFormKind.Web,
        )
        val result = resolveContext(app, listOf(fillContextEntryOf(fill)), isBrowser = false, nowMs = app.startedAtMs)
        val context = assertIs<ContextResolution.Resolved>(result).context
        assertEquals(AutofillFormKind.Web, context.formKind)
        val picker = AutofillKeyboardActivity.Args.of(AutofillKeyboardActivity.Mode.Pick, context)
        assertEquals(AutofillFormKind.Web, picker.formKind)
    }

    @Test
    fun `picker keeps the native browser account separate from an unidentified page`() {
        val native = context.copy(webDomain = null, webScheme = null, isNativeBrowserForm = true)
        val manual = AutofillKeyboardContext.manual(context.packageName)
        fun picker(context: AutofillKeyboardContext) = AutofillKeyboardActivity.Args.of(
            mode = AutofillKeyboardActivity.Mode.Pick,
            context = context,
        )

        assertEquals(AutofillFormKind.Native, picker(native).formKind)
        assertEquals(native.packageName, picker(native).packageName)
        assertEquals(context.packageName, picker(context).packageName)
        assertEquals(native.key, picker(native).key)
        assertNotEquals(picker(native).key, picker(manual).key)
        assertEquals(AutofillFormKind.Unknown, picker(manual).formKind)
        assertEquals(AutofillFormKind.Web, picker(context).formKind)
    }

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
