package com.artemchep.keyguard.android.autofill

internal enum class AutofillPicker {
    UNLOCK,
    SELECT,
    MANUAL,
}

/** A locked index can miss matches that only the unlocked vault can find. */
internal class AutofillResponsePlan(
    locked: Boolean,
    ownApp: Boolean,
    hasSuggestions: Boolean,
    manualSelection: Boolean,
    private val inlineMax: Int,
) {
    val picker = when {
        ownApp -> null
        locked -> AutofillPicker.UNLOCK
        !hasSuggestions -> AutofillPicker.SELECT
        manualSelection -> AutofillPicker.MANUAL
        else -> null
    }

    // Keep the best locked suggestion on a single-slot keyboard. The popup
    // still offers the unlock action, even when no inline slots are available.
    val inlineSuggestionLimit = when {
        picker == null -> inlineMax
        picker == AutofillPicker.UNLOCK && inlineMax == 1 -> 1
        else -> (inlineMax - 1).coerceAtLeast(0)
    }

    fun pickerInlineIndex(inlineCount: Int): Int? =
        inlineCount.takeIf { picker != null && it < inlineMax }
}
