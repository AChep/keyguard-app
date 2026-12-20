package com.artemchep.keyguard.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
internal actual fun Modifier.dismissKeyboardOnScroll(listState: LazyListState): Modifier = this
