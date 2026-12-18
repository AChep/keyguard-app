package com.artemchep.keyguard.android.clipboard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.Parcelable
import android.util.Log
import androidx.annotation.ColorRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import com.artemchep.keyguard.android.Notifications
import com.artemchep.keyguard.android.downloader.receiver.CopyActionReceiver
import com.artemchep.keyguard.android.util.getParcelableCompat
import com.artemchep.keyguard.common.R
import com.artemchep.keyguard.common.model.TotpCode
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.usecase.GetClipboardAutoRefresh
import com.artemchep.keyguard.common.usecase.GetTotpCode
import com.artemchep.keyguard.di.KeyguardKoinOwner
import com.artemchep.keyguard.di.keyguardKoin
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.totp.formatCodeStr
import com.artemchep.keyguard.ui.totp.remainingProgressAt
import kotlin.coroutines.CoroutineContext
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.actor
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.parcelize.Parcelize
import org.jetbrains.compose.resources.getString

class KeyguardClipboardService : Service(), KeyguardKoinOwner {
    companion object {
        private const val KEY_ARGUMENTS = "arguments"

        fun getIntent(
            context: Context,
            cipherName: String?,
            totpToken: TotpToken,
            autoCopy: Boolean,
        ) = kotlin.run {
            val args = Args.CopyTotpCode(
                autoCopy = autoCopy,
                cipherName = cipherName,
                token = totpToken.raw,
            )
            getIntent(context, args)
        }

        fun getIntent(
            context: Context,
            cipherName: String?,
            value: String,
            concealed: Boolean,
            autoCopy: Boolean,
        ) = kotlin.run {
            val args = Args.CopyValue(autoCopy = autoCopy, cipherName, value, concealed)
            getIntent(context, args)
        }

        fun getIntent(
            context: Context,
            args: Args,
        ) = Intent(context, KeyguardClipboardService::class.java).apply {
            putExtra(KEY_ARGUMENTS, args)
        }

        //
        // Notification channel
        //

        fun createNotificationChannel(
            context: Context,
            clipboardService: ClipboardService,
        ): String {
            val channelImportance = if (clipboardService.hasCopyNotification()) {
                NotificationManager.IMPORTANCE_DEFAULT
            } else {
                NotificationManager.IMPORTANCE_HIGH
            }
            val channel = kotlin.run {
                val id = context.getString(R.string.notification_clipboard_channel_id)
                val name = context.getString(R.string.notification_clipboard_channel_name)
                NotificationChannel(id, name, channelImportance)
            }
            channel.enableVibration(false)
            val audioUri = getAudioUri(context)
            val audioAttributes = AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .build()
            channel.setSound(audioUri, audioAttributes)
            val nm = context.getSystemService<NotificationManager>()!!
            nm.createNotificationChannel(channel)
            return channel.id
        }

        private fun getAudioUri(context: Context) =
            "${ContentResolver.SCHEME_ANDROID_RESOURCE}://${context.packageName}/${R.raw.silence}"
                .toUri()
    }

    sealed interface Args : Parcelable {
        @Parcelize
        data class CopyValue(
            val autoCopy: Boolean,
            val cipherName: String?,
            val value: String,
            val concealed: Boolean,
        ) : Args

        @Parcelize
        data class CopyTotpCode(
            val autoCopy: Boolean,
            val cipherName: String?,
            val token: String,
        ) : Args

        @Parcelize
        data object Cancel : Args
    }

    private data class CopyValueEvent(
        val type: Type,
        val cipherName: String?,
        val value: String,
        val text: String = value,
        val concealed: Boolean,
        val autoCopy: Boolean,
        val counter: TotpCode.TimeBasedCounter? = null,
    ) {
        enum class Type {
            VALUE,
            TOTP,
        }
    }

    private val scope: CoroutineScope = object : CoroutineScope {
        override val coroutineContext: CoroutineContext = Dispatchers.Main + Job()
    }

    override val koin get() = this.keyguardKoin()

    private val clipboardService: ClipboardService by lazy { koin.get() }

    private val clipboardAutoRefreshFlow by lazy {
        val getClipboardAutoRefresh: GetClipboardAutoRefresh by lazy { koin.get() }
        getClipboardAutoRefresh()
            .shareIn(scope, SharingStarted.Eagerly, replay = 1)
    }

    private val notificationManager by lazy {
        getSystemService<NotificationManager>()!!
    }

    private val notificationIdPool = Notifications.totp

    private var notificationId: Int = 0

    override fun onCreate() {
        super.onCreate()
        notificationId = notificationIdPool.obtainId()
    }

    private val actor = scope.actor<Args>(capacity = 16) {
        var previousJob: Job? = null
        consumeEach { args ->
            val events = when (args) {
                is Args.CopyValue -> execute(args)
                is Args.CopyTotpCode -> execute(args) ?: return@consumeEach
                Args.Cancel -> {
                    previousJob?.cancel()
                    stopSelf()
                    return@consumeEach
                }
            }
            previousJob?.cancel()
            previousJob = scope.launch { handleCopyEvents(events) }
        }
    }

    private fun execute(args: Args.CopyValue): Flow<CopyValueEvent> {
        val event = CopyValueEvent(
            type = CopyValueEvent.Type.VALUE,
            cipherName = args.cipherName,
            value = args.value,
            concealed = args.concealed,
            autoCopy = args.autoCopy,
        )
        return flowOf(event)
    }

    private fun execute(args: Args.CopyTotpCode): Flow<CopyValueEvent>? {
        val token = TotpToken.parse(args.token).getOrNull()
        // The token should always be valid, because we
        // verified it before creating a service.
            ?: return null
        val getTotpCode: GetTotpCode by lazy { koin.get() }
        return getTotpCode(token)
            .mapNotNull { it.getOrNull() }
            .map {
                CopyValueEvent(
                    type = CopyValueEvent.Type.TOTP,
                    cipherName = args.cipherName,
                    value = it.code,
                    text = it.formatCodeStr(),
                    concealed = false,
                    autoCopy = args.autoCopy,
                    counter = it.counter as? TotpCode.TimeBasedCounter,
                )
            }
    }

    private suspend fun handleCopyEvents(events: Flow<CopyValueEvent>) {
        val autoRefreshDuration = clipboardAutoRefreshFlow.first()
        val activeEvents = if (autoRefreshDuration.isPositive()) {
            events.takeFor(autoRefreshDuration)
        } else {
            events.take(1)
        }
        activeEvents.collectLatest { event ->
            if (event.autoCopy) {
                performCopyToClipboard(event)
            }
            notify(event)
        }

        yield()
        stopSelf()
    }

    private suspend fun notify(event: CopyValueEvent) {
        val builder = createNotificationBuilder(event)
        val counter = event.counter
        if (counter == null) {
            startForegroundWithType(builder.build())
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            val segment = NotificationCompat.ProgressStyle.Segment(PROGRESS_MAX)
            val style = NotificationCompat.ProgressStyle().addProgressSegment(segment)
            builder.setStyle(style)
            postCountdown(builder, counter) { countdown ->
                segment.setColor(getColor(countdown.progressColorRes))
                style.setProgress(countdown.progress)
            }
        } else {
            postCountdown(builder, counter) { countdown ->
                val icon = countdownIcons.getOrElse(countdown.seconds.toInt()) { R.drawable.ic_number_9_plus }
                builder
                    .setSmallIcon(icon)
                    .setContentText("${event.text} (${countdown.seconds})")
            }
        }
    }

    private suspend inline fun postCountdown(
        builder: NotificationCompat.Builder,
        counter: TotpCode.TimeBasedCounter,
        update: (OtpNotificationCountdown) -> Unit,
    ) {
        while (true) {
            val countdown = counter.notificationCountdownAt(Clock.System.now()) ?: break
            update(countdown)
            startForegroundWithType(builder.build())
            builder.setOnlyAlertOnce(true)
            // Cross the boundary even when the delay is truncated to whole milliseconds.
            delay((countdown.nextUpdate - Clock.System.now()).inWholeMilliseconds + 1L)
        }
    }

    // https://github.com/AChep/keyguard-app/issues/226
    private fun startForegroundWithType(notification: Notification) {
        val serviceType = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        ServiceCompat.startForeground(
            this,
            notificationId,
            notification,
            serviceType,
        )
    }

    private fun <T> Flow<T>.takeFor(
        duration: Duration,
    ): Flow<T> = channelFlow<T> {
        coroutineScope {
            val consumeJob = launch {
                onEach {
                    send(it)
                }.collect()
            }

            try {
                withTimeout(duration) {
                    consumeJob.join()
                }
            } catch (e: TimeoutCancellationException) {
                Log.e("totp", "cancel event")
                // Stop observing for more events.
                consumeJob.cancelAndJoin()
            }
        }
    }

    private fun performCopyToClipboard(event: CopyValueEvent) =
        clipboardService.setPrimaryClip(
            value = event.value,
            concealed = event.concealed,
        )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val args = intent?.extras?.getParcelableCompat<Args>(KEY_ARGUMENTS)
        if (args != null) {
            actor.trySend(args)
        }

        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        val notificationId = notificationId
            .also {
                // we can not post with this ID anymore
                notificationId = 0
            }
        if (notificationId != 0) {
            notificationIdPool.releaseId(notificationId)
            notificationManager.cancel(notificationId)
        }

        super.onDestroy()
        scope.cancel()
    }

    //
    // Notifications
    //

    private suspend fun createNotificationBuilder(
        event: CopyValueEvent,
    ): NotificationCompat.Builder {
        val liveCounter = event.counter?.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA }
        val title = when (event.type) {
            CopyValueEvent.Type.TOTP -> if (event.autoCopy) Res.string.copied_otp_code else Res.string.found_otp_code
            CopyValueEvent.Type.VALUE -> if (event.autoCopy) Res.string.copied_value else Res.string.found_value
        }
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val copyIntent = PendingIntent.getBroadcast(
            applicationContext,
            notificationId,
            CopyActionReceiver.cancel(applicationContext, event.value),
            flags,
        )
        val copyAction = NotificationCompat.Action.Builder(R.drawable.ic_copy, getString(Res.string.copy), copyIntent)
            .setAuthenticationRequired(liveCounter != null)
            .build()
        val cancelIntent = PendingIntent.getService(
            applicationContext,
            notificationId + 1,
            getIntent(applicationContext, Args.Cancel),
            flags,
        )
        val cancelTitle = getString(android.R.string.cancel)
        val cancelAction = NotificationCompat.Action.Builder(R.drawable.ic_cancel, cancelTitle, cancelIntent)
            .build()

        val channelId = createNotificationChannel()
        val audioUri = getAudioUri(this)
        // Keep the entry name with the code on one line for the live notification
        // instead of on the header's sub-text line.
        val isLiveTotp = liveCounter != null
        val contentText = if (isLiveTotp && !event.cipherName.isNullOrBlank()) {
            "${event.cipherName} ${event.text}"
        } else {
            event.text
        }
        val builder = NotificationCompat.Builder(this, channelId)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentTitle(getString(title))
            .setContentText(contentText)
            .setSubText(if (isLiveTotp) null else event.cipherName)
            .addAction(copyAction)
            .addAction(cancelAction)
            .setSmallIcon(R.drawable.ic_keyguard_logo)
            .setSound(audioUri)
            .setSilent(true)
            .setOngoing(true)

        if (liveCounter != null) {
            // Show the code on the status-bar chip; the countdown stays on the
            // promoted notification's progress bar and chronometer.
            builder
                .setWhen(liveCounter.chronometerBaseMillis)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setShortCriticalText(event.value)
                .setRequestPromotedOngoing(NotificationManagerCompat.from(this).canPostPromotedNotifications())
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .setLocalOnly(true)
                .setDeleteIntent(cancelIntent)
        }
        return builder
    }

    private fun createNotificationChannel(): String = createNotificationChannel(
        context = this,
        clipboardService = clipboardService,
    )
}

private val countdownIcons = intArrayOf(
    R.drawable.ic_number_0,
    R.drawable.ic_number_1,
    R.drawable.ic_number_2,
    R.drawable.ic_number_3,
    R.drawable.ic_number_4,
    R.drawable.ic_number_5,
    R.drawable.ic_number_6,
    R.drawable.ic_number_7,
    R.drawable.ic_number_8,
    R.drawable.ic_number_9,
)

internal data class OtpNotificationCountdown(
    val seconds: Long,
    val progress: Int,
    val nextUpdate: Instant,
) {
    @get:ColorRes
    val progressColorRes: Int
        get() = when {
            seconds < CRITICAL_SECONDS -> R.color.otp_progress_critical
            seconds <= WARNING_SECONDS -> R.color.otp_progress_warning
            else -> R.color.green
        }
}

private const val PROGRESS_MAX = 100
private const val WARNING_SECONDS = 10L
private const val CRITICAL_SECONDS = 5L

// Android's countdown chronometer drops fractional seconds. Round the display
// up so the last second reads 00:01 and the transition at expiry reads 00:00.
// The actual refresh and removal still use the unmodified expiration.
internal val TotpCode.TimeBasedCounter.chronometerBaseMillis: Long
    get() = expiration.toEpochMilliseconds() + 1.seconds.inWholeMilliseconds - 1L

internal fun TotpCode.TimeBasedCounter.notificationCountdownAt(now: Instant): OtpNotificationCountdown? {
    val remaining = expiration - now
    if (!remaining.isPositive()) return null

    // A code is still valid during its last fractional second.
    val seconds = ceil(remaining / 1.seconds).toLong()
    return OtpNotificationCountdown(
        seconds = seconds,
        progress = (remainingProgressAt(now) * PROGRESS_MAX).roundToInt(),
        nextUpdate = expiration - (seconds - 1).seconds,
    )
}
