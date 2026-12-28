package com.artemchep.keyguard.ui

import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand

/** Expose the same toggle as the row's click to accessibility services. */
internal fun SemanticsPropertyReceiver.expandCollapse(
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val toggle = {
        onToggle()
        true
    }
    if (expanded) collapse(action = toggle) else expand(action = toggle)
}
