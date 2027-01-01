package com.artemchep.keyguard.apple.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Swift shares one observation per visible stack across windows. Each observed stack can
 * show its own top detail, regardless of which section receives the next navigation push.
 * Registrations, stack reads and writes to [visible] are confined to the main thread.
 */
internal class NavigationStackObservers(
    private val mainScope: CoroutineScope,
    private val topDetailId: (String) -> Long?,
) {
    private val sinks = mutableMapOf<String, () -> Unit>()
    private val visible = MutableStateFlow<Map<String, Long>>(emptyMap())

    fun isVisible(instanceId: Long) = visible.map { instanceId in it.values }

    fun observe(
        scope: String,
        onChange: () -> Unit,
    ): KeyguardCancellable = KeyguardCancellable(
        mainScope.launch {
            val sink = {
                if (isActive) {
                    setVisible(scope, topDetailId(scope))
                    onChange()
                }
            }
            sinks[scope] = sink
            try {
                sink()
                awaitCancellation()
            } finally {
                if (sinks[scope] === sink) {
                    sinks.remove(scope)
                    setVisible(scope, null)
                }
            }
        },
    )

    fun emit(scope: String) {
        sinks[scope]?.invoke()
    }

    fun emitAll() {
        sinks.values.toList().forEach { it() }
    }

    private fun setVisible(
        scope: String,
        instanceId: Long?,
    ) {
        val current = visible.value
        if (current[scope] == instanceId) return
        visible.value = if (instanceId == null) current - scope else current + (scope to instanceId)
    }
}
