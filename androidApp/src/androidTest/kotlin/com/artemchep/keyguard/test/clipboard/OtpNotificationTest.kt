package com.artemchep.keyguard.test.clipboard

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.filters.SdkSuppress
import androidx.test.rule.GrantPermissionRule
import com.artemchep.keyguard.android.clipboard.KeyguardClipboardService
import com.artemchep.keyguard.common.R
import com.artemchep.keyguard.common.model.TotpToken
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@MediumTest
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.TIRAMISU)
class OtpNotificationTest {
    @get:Rule
    val notifications: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

    @Test
    fun countdownUpdatesInPlaceAndStopsOnDismissal() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
        val channel = context.getString(R.string.notification_clipboard_channel_id)
        fun current() = manager.activeNotifications.singleOrNull { it.notification.channelId == channel }

        suspend fun awaitNotification(predicate: (Notification) -> Boolean): StatusBarNotification {
            while (true) {
                val posted = current()
                if (posted != null && predicate(posted.notification)) return posted
                delay(POLL_MS)
            }
        }

        val intent = KeyguardClipboardService.getIntent(
            context = context,
            cipherName = "Test login",
            totpToken = checkNotNull(TotpToken.parse("otpauth://totp/test?secret=KEYGUARD&period=5").getOrNull()),
            autoCopy = false,
        )
        context.startForegroundService(intent)
        try {
            withTimeout(TIMEOUT_MS) {
                val live = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA
                // Leave enough time to see the bar move before the code rotates.
                val first = awaitNotification {
                    !live || it.extras.getInt(Notification.EXTRA_PROGRESS) >= 50
                }
                val notification = first.notification
                val extras = notification.extras
                val progress = extras.getInt(Notification.EXTRA_PROGRESS)
                val text = extras.getCharSequence(Notification.EXTRA_TEXT)
                val next = awaitNotification {
                    if (live) {
                        it.`when` == notification.`when` && it.extras.getInt(Notification.EXTRA_PROGRESS) < progress
                    } else {
                        it.extras.getCharSequence(Notification.EXTRA_TEXT) != text
                    }
                }
                assertEquals(first.id, next.id)
                assertEquals(live, NotificationCompat.getUsesChronometer(notification))
                assertEquals(
                    NotificationManagerCompat.from(context).canPostPromotedNotifications(),
                    NotificationCompat.isRequestPromotedOngoing(notification),
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                    assertTrue(extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
                    assertEquals(
                        Notification.ProgressStyle::class.java.name,
                        extras.getString(Notification.EXTRA_TEMPLATE),
                    )
                    assertFalse(NotificationCompat.getShortCriticalText(notification).isNullOrEmpty())
                    assertEquals(Notification.VISIBILITY_SECRET, notification.visibility)
                    assertTrue(NotificationCompat.getLocalOnly(notification))
                    assertTrue(notification.actions.first().isAuthenticationRequired)
                    val rotated = awaitNotification { it.`when` > notification.`when` }
                    assertEquals(first.id, rotated.id)
                    checkNotNull(rotated.notification.deleteIntent).send()
                } else {
                    notification.actions.last().actionIntent.send()
                }
                while (current() != null) delay(POLL_MS)
            }
        } finally {
            context.stopService(intent)
        }
    }

    private companion object {
        const val POLL_MS = 100L
        const val TIMEOUT_MS = 15_000L
    }
}
