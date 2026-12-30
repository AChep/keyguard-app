package com.artemchep.keyguard.android.sharing

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.artemchep.keyguard.android.MainActivity
import com.artemchep.keyguard.android.util.canPostNotifications
import com.artemchep.keyguard.common.R
import com.artemchep.keyguard.common.service.browser.VaultShareStatus
import com.artemchep.keyguard.common.service.deeplink.DeeplinkService
import com.artemchep.keyguard.copy.formatPercentage
import com.artemchep.keyguard.feature.auth.keyguard.pairing.formatPairingCountdown
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.notification_vault_share_active_title
import com.artemchep.keyguard.res.notification_vault_share_channel_label
import com.artemchep.keyguard.res.notification_vault_share_connected
import com.artemchep.keyguard.res.notification_vault_share_requested
import com.artemchep.keyguard.res.notification_vault_share_review
import com.artemchep.keyguard.res.notification_vault_share_stop
import com.artemchep.keyguard.res.web_share_preparing_title
import com.artemchep.keyguard.res.web_share_sending_title
import com.artemchep.keyguard.res.web_share_waiting_for_receipt
import org.jetbrains.compose.resources.getString
import kotlin.time.Duration.Companion.seconds

internal class VaultShareNotifications private constructor(
    private val context: Context,
    private val channelName: String,
    private val title: String,
    private val reviewLabel: String,
    private val stopLabel: String,
) {
    private val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
    private val channel = context.getString(R.string.notification_vault_share_channel_id)

    fun enabled(): Boolean {
        if (!canPostNotifications(context)) return false
        val existing = manager.getNotificationChannel(channel)
        if (existing == null || existing.name != channelName) {
            manager.createNotificationChannel(
                NotificationChannel(channel, channelName, NotificationManager.IMPORTANCE_LOW),
            )
        }
        val importance = manager.getNotificationChannel(channel)?.importance
        return importance != null && importance != NotificationManager.IMPORTANCE_NONE
    }

    fun initial(id: String): Notification = build(id, null, null)

    suspend fun update(
        id: String,
        status: VaultShareStatus,
    ): Notification {
        val text = when (status) {
            is VaultShareStatus.Connected -> {
                val message = if (status.review) {
                    Res.string.notification_vault_share_requested
                } else {
                    Res.string.notification_vault_share_connected
                }
                getString(message, formatPairingCountdown(status.seconds.seconds))
            }

            VaultShareStatus.Preparing -> getString(Res.string.web_share_preparing_title)

            is VaultShareStatus.Sending -> if (status.percent >= PERCENT) {
                getString(Res.string.web_share_waiting_for_receipt)
            } else {
                getString(Res.string.web_share_sending_title, formatPercentage(status.percent))
            }
        }
        return build(id, status, text)
    }

    private fun build(
        id: String,
        status: VaultShareStatus?,
        text: String?,
    ): Notification {
        val open = PendingIntent.getActivity(
            context,
            0,
            MainActivity.getIntent(context)
                .setAction("com.artemchep.keyguard.OPEN_SHARE.$id")
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(DeeplinkService.VAULT_SHARE, id),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, VaultShareStopReceiver::class.java)
                .setAction("com.artemchep.keyguard.STOP_SHARE.$id")
                .putExtra(DeeplinkService.VAULT_SHARE, id),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_keyguard_logo)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setDeleteIntent(stop)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setOngoing(true)
            .setLocalOnly(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        when (status) {
            is VaultShareStatus.Connected -> if (status.review) builder.addAction(0, reviewLabel, open)
            VaultShareStatus.Preparing -> builder.setProgress(0, 0, true)
            is VaultShareStatus.Sending -> builder.setProgress(PERCENT, status.percent, false)
            null -> Unit
        }
        return builder.addAction(0, stopLabel, stop).build()
    }

    companion object {
        private const val PERCENT = 100

        // Resolve the initial notification before launching the service. Promotion must be synchronous.
        suspend fun create(context: Context) = VaultShareNotifications(
            context = context,
            channelName = getString(Res.string.notification_vault_share_channel_label),
            title = getString(Res.string.notification_vault_share_active_title),
            reviewLabel = getString(Res.string.notification_vault_share_review),
            stopLabel = getString(Res.string.notification_vault_share_stop),
        )
    }
}
