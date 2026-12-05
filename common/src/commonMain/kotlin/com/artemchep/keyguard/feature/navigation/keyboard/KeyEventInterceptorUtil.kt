package com.artemchep.keyguard.feature.navigation.keyboard

import com.artemchep.keyguard.feature.navigation.util.interceptEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

fun KeyEventInterceptorHost.interceptKeyEvent(
    scope: CoroutineScope,
    interceptorFlow: Flow<((KeyPress) -> Boolean)?>,
) = interceptEvent(
    scope,
    interceptorFlow = interceptorFlow,
) { callbackProvider ->
    interceptKeyEvent { keyPress ->
        val cb = callbackProvider()
            ?: return@interceptKeyEvent false
        cb.invoke(keyPress)
    }
}
