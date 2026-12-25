package com.artemchep.keyguard.common.util.flow

import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlin.time.Duration

/**
 * Passes the first value at once, and each later one only once [timeout] passed without another:
 * a burst of values passes as its last.
 */
@OptIn(FlowPreview::class)
fun <T> Flow<T>.debounceAfterFirst(timeout: Duration): Flow<T> = flow {
    var first = true
    val debounced = debounce {
        if (first) {
            first = false
            Duration.ZERO
        } else {
            timeout
        }
    }
    emitAll(debounced)
}
