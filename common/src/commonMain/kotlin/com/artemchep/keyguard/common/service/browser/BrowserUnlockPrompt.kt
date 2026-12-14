package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserVaultState
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext

/** One prompt per authorized session, shared by explicit unlock and passkey requests. */
internal class BrowserUnlockPrompt(
    private val sessionScope: CoroutineScope,
    private val vaultAccess: BrowserVaultAccess,
    private val ask: suspend () -> BrowserApproval,
) {
    private val lock = SynchronizedObject()
    private var sharedUnlock: SharedUnlock? = null

    /**
     * Waits until the vault unlocks or the user answers its prompt; `null`
     * once it unlocks. The requests of the session that wait meanwhile share
     * one prompt, which closes once none of them waits.
     */
    suspend fun awaitUnlock(): BrowserApproval? {
        if (vaultAccess.currentState() == BrowserVaultState.UNLOCKED) return null
        val shared = synchronized(lock) {
            // A prompt that the user answered serves only the requests that waited for it.
            val current = sharedUnlock?.takeUnless { it.result.isCompleted }
                ?: SharedUnlock(sessionScope.async { runCatchingUnlessCancelled { promptUnlock() } })
                    .also { sharedUnlock = it }
            current.also { it.waiters += 1 }
        }
        try {
            return shared.result.await().getOrThrow()
        } finally {
            val last = synchronized(lock) {
                shared.waiters -= 1
                val none = shared.waiters == 0
                if (none && sharedUnlock === shared) sharedUnlock = null
                none
            }
            // Takes the prompt off the screen before the request is answered.
            if (last) withContext(NonCancellable) { shared.result.cancelAndJoin() }
        }
    }

    /** Shows the unlock prompt until the vault unlocks or the user answers it; `null` once it unlocks. */
    private suspend fun promptUnlock(): BrowserApproval? = coroutineScope {
        val prompt = async {
            ask()
        }
        val unlocked = async {
            vaultAccess.state.first { it == BrowserVaultState.UNLOCKED }
        }
        val result = select<BrowserApproval?> {
            prompt.onAwait { it }
            unlocked.onAwait { null }
        }
        // Takes the prompt off the screen.
        coroutineContext.cancelChildren()
        result
    }
}

/** An unlock prompt, and the requests of the session that wait for it. */
private class SharedUnlock(
    val result: Deferred<Result<BrowserApproval?>>,
) {
    /** Guarded by the lock of the session. */
    var waiters = 0
}
