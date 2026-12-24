package com.artemchep.keyguard.common.service.browser

import kotlinx.coroutines.CompletableDeferred

/** One authentication attempt for one protected item. Clock ticks and reattachment cannot reopen it. */
class ShareUnlock internal constructor() {
    private val result = CompletableDeferred<Boolean>()
    private var presented = false

    internal fun present(show: ((Boolean) -> Unit) -> Unit) {
        if (presented || !result.isActive) return
        presented = true
        show { allowed -> result.complete(allowed) }
    }

    internal fun dismiss() {
        result.complete(false)
    }

    internal suspend fun await(): Boolean = try {
        result.await()
    } finally {
        result.cancel()
    }
}
