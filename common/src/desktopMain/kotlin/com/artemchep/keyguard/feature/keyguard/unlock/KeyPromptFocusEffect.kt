package com.artemchep.keyguard.feature.keyguard.unlock

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.artemchep.keyguard.platform.lifecycle.LocalLifecycleStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onStart

@Composable
internal fun rememberKeyPromptFocus(systemDialog: Boolean = false): KeyPromptFocus {
    val lifecycle = LocalLifecycleStateFlow
    return remember(lifecycle, systemDialog) { KeyPromptFocus(lifecycle, systemDialog) }
}

@Composable
internal fun <T> KeyPromptFocus.whenForeground(flow: Flow<T>): Flow<T> =
    remember(this, flow) { flow.onStart { awaitForeground() } }

@Composable
internal fun KeyPromptFocus.WatchFocus(prompt: Any, automatic: Boolean, onFocusLost: () -> Unit) {
    val currentOnFocusLost by rememberUpdatedState(onFocusLost)
    LaunchedEffect(this, prompt) { watch(automatic) { currentOnFocusLost() } }
}
