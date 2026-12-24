package com.artemchep.keyguard.android.sharing

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.ServiceCompat
import com.artemchep.keyguard.android.Notifications
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.di.keyguardKoin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch

class VaultShareStopReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        context.keyguardKoin().get<AndroidVaultShareForeground>().lookup(intent)?.stop?.invoke()
    }
}

class VaultShareService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val foreground by lazy { keyguardKoin().get<AndroidVaultShareForeground>() }
    private var active: AndroidVaultShareForeground.Request? = null
    private var latestStart = 0

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        latestStart = startId
        val request = foreground.lookup(intent)
        if (request == null) {
            // A canceled start may arrive after the next session has already started.
            if (active == null) stopSelfResult(startId)
        } else if (active !== request) {
            promote(request)
        }
        return START_NOT_STICKY
    }

    private fun promote(request: AndroidVaultShareForeground.Request) {
        val promoted = runCatchingNonFatal {
            check(request.notifications.enabled())
            ServiceCompat.startForeground(
                this,
                Notifications.VAULT_SHARE,
                request.notifications.initial(request.id),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        }
        if (promoted.isFailure) {
            stopSelfResult(latestStart)
            foreground.finish(request.id)
            return
        }
        active = request
        observe(request)
        request.ready.complete(true)
    }

    private fun observe(request: AndroidVaultShareForeground.Request) {
        scope.launch {
            val updates = launch {
                request.status.conflate().collect { status ->
                    val posted = runCatchingNonFatal {
                        check(request.notifications.enabled())
                        val manager = checkNotNull(getSystemService(NotificationManager::class.java))
                        val notification = request.notifications.update(request.id, status)
                        if (active === request) manager.notify(Notifications.VAULT_SHARE, notification)
                    }
                    if (posted.isFailure) request.stop()
                    delay(UPDATE_INTERVAL_MS)
                }
            }
            request.finished.await()
            updates.cancel()
            if (active === request) {
                active = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(latestStart)
            }
        }
    }

    override fun onTimeout(
        startId: Int,
        fgsType: Int,
    ) {
        stopSharing()
        stopSelf()
    }

    override fun onDestroy() {
        stopSharing()
        scope.cancel()
        super.onDestroy()
    }

    private fun stopSharing() {
        val request = active ?: return
        active = null
        request.stop()
        foreground.finish(request.id)
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    companion object {
        private const val UPDATE_INTERVAL_MS = 500L
    }
}
