package com.artemchep.keyguard.test.sharing

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.filters.SdkSuppress
import androidx.test.rule.GrantPermissionRule
import com.artemchep.keyguard.android.MainActivity
import com.artemchep.keyguard.android.sharing.VaultShareService
import com.artemchep.keyguard.common.R
import com.artemchep.keyguard.common.service.browser.VaultShareForeground
import com.artemchep.keyguard.common.service.browser.VaultShareStatus
import com.artemchep.keyguard.di.keyguardKoin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@MediumTest
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.TIRAMISU)
class VaultShareServiceTest {
    @get:Rule
    val notifications: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

    @Test
    fun foregroundProgressReviewAndScopedStop() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val foreground = context.keyguardKoin().get<VaultShareForeground>()
        val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
        val channel = context.getString(R.string.notification_vault_share_channel_id)
        fun current() = manager.activeNotifications.singleOrNull { it.notification.channelId == channel }

        // ActivityScenario synchronizes with the activity on its own. Time each notification separately.
        suspend fun awaitStatus(predicate: (Notification) -> Boolean): Notification = withTimeout(TIMEOUT_MS) {
            var notification = current()?.notification
            while (notification == null || !predicate(notification)) {
                delay(POLL_MS)
                notification = current()?.notification
            }
            notification
        }

        suspend fun awaitRemoval() = withTimeout(TIMEOUT_MS) {
            while (current() != null) delay(POLL_MS)
        }

        val status = MutableStateFlow<VaultShareStatus>(VaultShareStatus.Connected(180, review = false))
        val stopped = CompletableDeferred<String>()
        suspend fun start(id: String) = withContext(Dispatchers.Main) {
            assertTrue(
                foreground.start(id, status) {
                    stopped.complete(id)
                    foreground.finish(id)
                },
            )
        }

        val activity = ActivityScenario.launch<MainActivity>(MainActivity.getIntent(context))
        try {
            start("first")
            val first = awaitStatus { it.extras.getCharSequence(Notification.EXTRA_TEXT)?.contains("3:00") == true }
            assertFalse(first.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
            assertTrue(first.flags and Notification.FLAG_FOREGROUND_SERVICE != 0)
            assertEquals(Notification.VISIBILITY_SECRET, first.visibility)
            assertTrue(first.flags and Notification.FLAG_LOCAL_ONLY != 0)
            assertTrue(first.contentIntent.isImmutable)
            val stale = first.actions.single().actionIntent
            assertTrue(stale.isImmutable)
            activity.moveToState(Lifecycle.State.CREATED)
            status.value = VaultShareStatus.Preparing
            awaitStatus { it.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE) }
            status.value = VaultShareStatus.Sending(52)
            awaitStatus { it.extras.getInt(Notification.EXTRA_PROGRESS) == 52 }
            withContext(Dispatchers.Main) { foreground.finish("first") }
            awaitRemoval()

            activity.moveToState(Lifecycle.State.RESUMED)
            status.value = VaultShareStatus.Connected(60, review = false)
            start("second")
            awaitStatus { it.actions.size == 1 }
            stale.send()
            status.value = VaultShareStatus.Connected(59, review = true)
            val review = awaitStatus { it.actions.size == 2 }
            assertFalse(stopped.isCompleted)
            assertNotNull(review.contentIntent)
            assertEquals(review.contentIntent, review.actions.first().actionIntent)
            review.actions.last().actionIntent.send()
            assertEquals("second", withTimeout(TIMEOUT_MS) { stopped.await() })
            awaitRemoval()
        } finally {
            withContext(Dispatchers.Main) {
                foreground.finish("first")
                foreground.finish("second")
            }
            activity.close()
        }
    }

    @Test
    fun losingServiceStopsTheConnection() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val foreground = context.keyguardKoin().get<VaultShareForeground>()
        val stopped = CompletableDeferred<Unit>()
        val activity = ActivityScenario.launch<MainActivity>(MainActivity.getIntent(context))
        try {
            val status = MutableStateFlow(VaultShareStatus.Connected(30, review = false))
            withContext(Dispatchers.Main) {
                assertTrue(foreground.start("lost", status) { stopped.complete(Unit) })
            }
            assertTrue(context.stopService(Intent(context, VaultShareService::class.java)))
            withTimeout(TIMEOUT_MS) { stopped.await() }
        } finally {
            withContext(Dispatchers.Main) { foreground.finish("lost") }
            activity.close()
        }
    }

    companion object {
        private const val TIMEOUT_MS = 20_000L
        private const val POLL_MS = 100L
    }
}
