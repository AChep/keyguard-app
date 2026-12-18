package com.artemchep.keyguard.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.flow.Flow

@Composable
fun <T> CollectedEffect(
    flow: Flow<T>,
    action: suspend (T) -> Unit,
) {
    val currentAction by rememberUpdatedState(action)
    LaunchedEffect(flow) {
        flow.collect {
            currentAction(it)
        }
    }
}
