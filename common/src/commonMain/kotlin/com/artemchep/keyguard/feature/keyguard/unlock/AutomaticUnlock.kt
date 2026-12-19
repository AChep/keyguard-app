package com.artemchep.keyguard.feature.keyguard.unlock

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.LockReason
import com.artemchep.keyguard.common.model.VaultState
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

internal fun shouldPromptOnUnlock(
    lockInfo: VaultState.Unlock.LockInfo?,
    now: Instant = Clock.System.now(),
): Boolean = lockInfo == null || lockInfo.type != LockReason.LOCK || now - lockInfo.timestamp >= 5.minutes

internal enum class InitialPrompt { None, Biometric, SecurityKey }

/** One decision per unlock screen, even if its collectors restart or the user cancels. */
internal class AutomaticUnlock(
    private val lockInfo: VaultState.Unlock.LockInfo?,
    private val idle: () -> Boolean,
) {
    private val started = atomic(false)
    private val dismissed = atomic(false)

    fun dismiss() {
        dismissed.value = true
    }

    fun canPrompt() = !dismissed.value && idle()

    fun <T> withInitialPrompt(
        manual: Flow<T>,
        probe: suspend () -> Boolean,
        fallback: suspend () -> Unit,
        isAutomatic: (T) -> Boolean,
        create: () -> T?,
    ): Flow<T> = channelFlow {
        val initial = launch {
            when (select(probe)) {
                InitialPrompt.SecurityKey -> create()?.let { send(it) }
                InitialPrompt.Biometric -> fallback()
                InitialPrompt.None -> Unit
            }
        }
        manual.collect {
            // Release the native device lock before a manual request.
            initial.cancelAndJoin()
            send(it)
        }
    }.filter { !isAutomatic(it) || canPrompt() }

    suspend fun select(probe: suspend () -> Boolean): InitialPrompt {
        if (!started.compareAndSet(false, true) || !shouldPromptOnUnlock(lockInfo) || !canPrompt()) {
            return InitialPrompt.None
        }
        val available = runCatchingNonFatal { probe() }.getOrDefault(false)
        currentCoroutineContext().ensureActive()
        return when {
            !canPrompt() -> InitialPrompt.None
            available -> InitialPrompt.SecurityKey
            else -> InitialPrompt.Biometric
        }
    }
}
