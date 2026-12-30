package com.artemchep.keyguard.common.service.browser

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

/** The only state a platform notification may display. */
sealed interface VaultShareStatus {
    data class Connected(
        val seconds: Int,
        val review: Boolean,
    ) : VaultShareStatus

    data object Preparing : VaultShareStatus

    data class Sending(val percent: Int) : VaultShareStatus
}

interface VaultShareForeground {
    suspend fun start(
        id: String,
        status: Flow<VaultShareStatus>,
        stop: () -> Unit,
    ): Boolean

    fun finish(id: String)
}

internal sealed interface VaultShareClient {
    class Fill(val share: PhoneShare) : VaultShareClient

    class Web(val share: WebShare) : VaultShareClient
}

/** One in-memory session per unlocked vault. All access is on the main dispatcher. */
internal class VaultShareSessionManager(
    private val vault: CoroutineScope,
    private val foreground: VaultShareForeground,
) {
    private var current: VaultShareSession? = null

    fun resume(id: String) = current?.takeIf { it.id == id && it.background.value }

    fun open(create: (CoroutineScope, suspend () -> Unit) -> VaultShareClient): VaultShareSession {
        vault.ensureActive()
        current?.let { return it }
        val session = VaultShareSession(vault, foreground, create)
        current = session
        session.watch {
            if (current === session) current = null
        }
        return session
    }
}

internal class VaultShareSession(
    vault: CoroutineScope,
    private val foreground: VaultShareForeground,
    create: (CoroutineScope, suspend () -> Unit) -> VaultShareClient,
) {
    private val scope = CoroutineScope(SupervisorJob(vault.coroutineContext.job) + Dispatchers.Main.immediate)
    private val promoted = MutableStateFlow(false)
    val background = promoted.asStateFlow()
    val id = Uuid.random().toString()
    val client = create(scope, ::promote)

    private suspend fun promote() {
        val status = when (val owner = client) {
            is VaultShareClient.Fill -> combine(owner.share.state, owner.share.seconds) { state, seconds ->
                VaultShareStatus.Connected(seconds, state.stage == PhoneStage.REVIEW)
            }

            is VaultShareClient.Web -> combine(owner.share.state, owner.share.seconds) { view, seconds ->
                when {
                    view.stage == WebStage.SENDING -> VaultShareStatus.Sending(view.progress)
                    view.stage == WebStage.PREPARING -> VaultShareStatus.Preparing
                    view.connected && seconds > 0 -> VaultShareStatus.Connected(seconds, review = false)
                    else -> null
                }
            }.filterNotNull()
        }
        promoted.value = foreground.start(id, status.distinctUntilChanged(), ::stop)
    }

    fun watch(onFinished: () -> Unit) {
        scope.launch {
            try {
                when (val owner = client) {
                    is VaultShareClient.Fill -> owner.share.awaitCompletion()
                    is VaultShareClient.Web -> owner.share.awaitCompletion()
                }
            } finally {
                if (!isActive) stop()
                promoted.value = false
                foreground.finish(id)
                onFinished()
                scope.cancel()
            }
        }
    }

    fun detach() {
        scope.launch {
            if (!promoted.value) stop()
        }
    }

    private fun stop() {
        when (val owner = client) {
            is VaultShareClient.Fill -> owner.share.end()
            is VaultShareClient.Web -> owner.share.cancel()
        }
    }
}
