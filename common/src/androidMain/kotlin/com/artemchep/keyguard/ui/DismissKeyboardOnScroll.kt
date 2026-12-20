package com.artemchep.keyguard.ui

import android.os.Build
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imeNestedScroll
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.Velocity

@Composable
internal actual fun Modifier.dismissKeyboardOnScroll(listState: LazyListState): Modifier {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        // A hidden keyboard must not take over pull-to-search or open
        // when scrolling past the last result.
        val fling = remember { ImeFling() }
        return if (WindowInsets.isImeVisible || fling.inProgress) {
            nestedScroll(fling).imeNestedScroll()
        } else {
            this
        }
    }

    // Older versions cannot hand control of the IME to the drag.
    val keyboard = LocalSoftwareKeyboardController.current
    CollectedEffect(listState.interactionSource.interactions) { interaction ->
        if (interaction is DragInteraction.Start) {
            keyboard?.hide()
        }
    }
    return this
}

// Android can report the IME hidden before Compose finishes its fling.
// Disposing imeNestedScroll while it awaits the insets controller can
// resume its continuation twice. Keep it attached through post-fling.
private class ImeFling : NestedScrollConnection {
    var inProgress by mutableStateOf(false)
        private set

    override suspend fun onPreFling(available: Velocity): Velocity {
        inProgress = true
        return Velocity.Zero
    }

    override suspend fun onPostFling(
        consumed: Velocity,
        available: Velocity,
    ): Velocity {
        inProgress = false
        return Velocity.Zero
    }
}
