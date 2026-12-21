package com.artemchep.keyguard.android.sharing

import android.content.Context
import android.content.Intent
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.service.browser.VaultShareForeground
import com.artemchep.keyguard.common.service.browser.VaultShareStatus
import com.artemchep.keyguard.common.service.deeplink.DeeplinkService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeoutOrNull

/** Main-thread rendezvous. Android only ever carries the opaque ID, even across process death. */
internal class AndroidVaultShareForeground(private val context: Context) : VaultShareForeground {
    class Request(
        val id: String,
        val status: Flow<VaultShareStatus>,
        val stop: () -> Unit,
        val notifications: VaultShareNotifications,
    ) {
        val ready = CompletableDeferred<Boolean>()
        val finished = CompletableDeferred<Unit>()
    }

    private var current: Request? = null

    fun lookup(intent: Intent?): Request? {
        val id = intent?.getStringExtra(DeeplinkService.VAULT_SHARE)
        return current?.takeIf { it.id == id }
    }

    override suspend fun start(
        id: String,
        status: Flow<VaultShareStatus>,
        stop: () -> Unit,
    ): Boolean {
        val notifications = runCatchingNonFatal { VaultShareNotifications.create(context) }.getOrNull()
        if (current != null || notifications == null) return false
        val request = Request(id, status, stop, notifications)
        current = request
        var promoted = false
        try {
            promoted = launchService(request) &&
                withTimeoutOrNull(START_TIMEOUT_MS) { request.ready.await() } == true &&
                current === request
            return promoted
        } finally {
            if (!promoted) finish(id)
        }
    }

    private fun launchService(request: Request) = runCatchingNonFatal {
        if (!request.notifications.enabled()) return@runCatchingNonFatal false
        val intent = Intent(context, VaultShareService::class.java)
            .putExtra(DeeplinkService.VAULT_SHARE, request.id)
        context.startForegroundService(intent) != null
    }.getOrDefault(false)

    override fun finish(id: String) {
        val request = current?.takeIf { it.id == id } ?: return
        current = null
        request.ready.complete(false)
        request.finished.complete(Unit)
    }

    companion object {
        private const val START_TIMEOUT_MS = 4_000L
    }
}
