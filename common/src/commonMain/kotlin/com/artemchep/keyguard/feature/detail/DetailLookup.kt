package com.artemchep.keyguard.feature.detail

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn

/**
 * Optional, one-shot data for a detail. Start on first use, let the row render
 * while pending, and keep the result until the owning version is retired.
 */
internal fun <T> CoroutineScope.detailLookup(lookup: suspend () -> T?): StateFlow<T?> =
    flow { emit(lookup()) }.stateIn(this, SharingStarted.Lazily, null)
