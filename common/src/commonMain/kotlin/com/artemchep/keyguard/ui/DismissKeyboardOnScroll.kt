package com.artemchep.keyguard.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Apply to the results list so a drag can dismiss the keyboard without clearing search focus. */
@Composable
internal expect fun Modifier.dismissKeyboardOnScroll(listState: LazyListState): Modifier
