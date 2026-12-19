package com.artemchep.keyguard.feature.autofillkeyboard

/**
 * How long after Keyguard's screen went away the field the user comes
 * back to takes the context of the round trip.
 */
private const val ROUND_TRIP_RETURN_MS = 30_000L

/**
 * The contexts of earlier fields that carry over to a field with no fill
 * request of its own: the [sticky] context of the previous field, and the
 * [roundTrip] context of the field that opened one of Keyguard's screens.
 * Both may be set: a field elsewhere must not drop the round trip of a
 * field the user hasn't come back to yet. A native browser form can
 * return to its own editor but cannot carry over to another input.
 */
data class CarriedContexts(
    val sticky: StickyContext? = null,
    val roundTrip: RoundTripContext? = null,
)

/**
 * The resolved context of the previous field, kept for the next field in
 * the same host view while the keyboard window stays shown.
 */
data class StickyContext(
    val context: AutofillKeyboardContext,
    val hostViewId: Int?,
    /** When the keyboard window was last shown, at the time the context was set. */
    val windowShownAtMs: Long,
    /** A native browser pick stays available only for the input that received it. */
    val inputSessionId: Long? = null,
)

/**
 * The context of the field whose keyboard opened one of Keyguard's
 * screens, for that field once the user comes back to it. Opening the
 * screen hid the keyboard window, which ended the [StickyContext], and a
 * browser may send no new fill request for a field that gets focus again.
 */
data class RoundTripContext(
    val context: AutofillKeyboardContext,
    /** The field's host view id, see [AutofillKeyboardEditor.hostViewId]. */
    val hostViewId: Int?,
    /**
     * When Keyguard's screen went away, on the clock of
     * [AutofillKeyboardEditor.startedAtMs], or null while it is open.
     */
    val endedAtMs: Long? = null,
)

/**
 * The [resolution] of the [editor] is its context: it carries over to
 * the next field while the window stays shown, and a round trip back to
 * the [editor] is used up once a context of its own sticks.
 */
fun CarriedContexts.afterResolved(
    resolution: ContextResolution,
    editor: AutofillKeyboardEditor,
    windowShownAtMs: Long?,
): CarriedContexts {
    val sticky = stickyContextOf(resolution, editor, windowShownAtMs)
    return CarriedContexts(
        sticky = sticky,
        roundTrip = roundTrip?.takeUnless { trip ->
            // A fresh request can supersede a native return without becoming sticky.
            val nativeReturn = trip.context.isNativeBrowserForm && windowShownAtMs != null
            (sticky != null || nativeReturn) && trip.appliesTo(editor)
        },
    )
}

/** The keyboard window hid, which ends the sticky context. */
fun CarriedContexts.afterWindowHidden(): CarriedContexts = copy(sticky = null)

/**
 * The keyboard of the [editor] opens one of Keyguard's screens for the
 * field in the [context]. Replaces the round trip before it, and starts
 * none for a context of another app.
 */
fun CarriedContexts.afterScreenOpened(
    context: AutofillKeyboardContext?,
    editor: AutofillKeyboardEditor?,
): CarriedContexts {
    val roundTrip = if (context != null && editor?.packageName == context.packageName) {
        RoundTripContext(
            context = context,
            hostViewId = editor.hostViewId,
        )
    } else {
        null
    }
    return copy(roundTrip = roundTrip)
}

/**
 * Keyguard's screen went away at [nowMs], whether the user finished or
 * cancelled. The last screen to go away sets the end: opening a new one
 * destroys the one before.
 */
fun CarriedContexts.afterScreenClosed(nowMs: Long): CarriedContexts =
    copy(roundTrip = roundTrip?.copy(endedAtMs = nowMs))

/** The context that carries over to the [editor], or null if none does. The sticky one wins. */
internal fun CarriedContexts.contextFor(
    editor: AutofillKeyboardEditor,
    windowShownAtMs: Long?,
): AutofillKeyboardContext? = sticky
    ?.takeIf { it.appliesTo(editor, windowShownAtMs) }
    ?.context
    ?: roundTrip
        ?.takeIf { it.appliesTo(editor) }
        ?.context

/**
 * The context to carry over to the next field after the [resolution] of
 * the [editor], or null if there is none. Only while the keyboard window
 * is shown.
 */
private fun stickyContextOf(
    resolution: ContextResolution,
    editor: AutofillKeyboardEditor,
    windowShownAtMs: Long?,
): StickyContext? {
    if (resolution !is ContextResolution.Resolved || windowShownAtMs == null) return null
    val context = resolution.context
    val nativeReturn = context.isNativeBrowserForm && context.source == ContextSource.Sticky
    return if (context.canCarry || nativeReturn) {
        StickyContext(
            context = context,
            hostViewId = editor.hostViewId,
            windowShownAtMs = windowShownAtMs,
            inputSessionId = editor.inputSessionId.takeIf { nativeReturn },
        )
    } else {
        null
    }
}

private fun StickyContext.appliesTo(
    editor: AutofillKeyboardEditor,
    windowShownAtMs: Long?,
): Boolean = context.packageName == editor.packageName &&
    (inputSessionId == null || inputSessionId == editor.inputSessionId) &&
    context.matchesHostView(hostViewId, editor) &&
    this.windowShownAtMs == windowShownAtMs

/**
 * Whether the [editor] is the field the user came back to from Keyguard's
 * screen: the same app and host view, with its input started or its panel
 * shown within [ROUND_TRIP_RETURN_MS] after the screen went away.
 */
private fun RoundTripContext.appliesTo(editor: AutofillKeyboardEditor): Boolean {
    val endedAtMs = endedAtMs
        ?: return false

    fun isAfterEnd(atMs: Long) = atMs in endedAtMs..(endedAtMs + ROUND_TRIP_RETURN_MS)
    val returned = isAfterEnd(editor.startedAtMs) ||
        editor.shownAtMs?.let(::isAfterEnd) == true
    return (context.canCarry || context.isNativeBrowserForm) &&
        context.packageName == editor.packageName &&
        context.matchesHostView(hostViewId, editor) &&
        returned
}

private fun AutofillKeyboardContext.matchesHostView(
    hostViewId: Int?,
    editor: AutofillKeyboardEditor,
): Boolean = if (isNativeBrowserForm) {
    hostViewId != null && hostViewId == editor.hostViewId
} else {
    isSameHostView(editor.hostViewId, setOfNotNull(hostViewId))
}
