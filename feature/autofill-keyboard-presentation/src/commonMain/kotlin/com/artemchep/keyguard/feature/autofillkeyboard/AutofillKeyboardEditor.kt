package com.artemchep.keyguard.feature.autofillkeyboard

/**
 * The field the keyboard types into, as plain values. The Android adapter
 * builds it from the editor info of the input.
 */
data class AutofillKeyboardEditor(
    /** Changes on every input start and finish. A fill checks it before typing. */
    val inputSessionId: Long,
    val packageName: String,
    /** When the input started, on the clock of [FillContextEntry.receivedAtMs]. */
    val startedAtMs: Long,
    /**
     * When the keyboard's panel was shown for this input, on the same clock,
     * or null until it is. Some browsers ask autofill only at that point.
     */
    val shownAtMs: Long? = null,
    /** The view id of the field's host view on Android 16 and newer, otherwise null. */
    val hostViewId: Int?,
    val fieldKind: FieldKind,
    val imeAction: ImeAction,
    /** The field asks not to learn from what is typed, e.g. in an incognito tab. */
    val noPersonalizedLearning: Boolean,
)

/** What the field asks for. Only picks the suggested fill key. */
enum class FieldKind {
    Username,
    Password,
    Code,
    Other,
}

/** The action the field offers for its action key. */
enum class ImeAction {
    None,
    Go,
    Search,
    Send,
    Next,
    Done,
    Previous,
}
