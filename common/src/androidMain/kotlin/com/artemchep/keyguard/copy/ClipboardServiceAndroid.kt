package com.artemchep.keyguard.copy

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import androidx.core.content.getSystemService
import com.artemchep.keyguard.android.clipboard.ClipboardClearWorker
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.usecase.GetClipboardAutoClear
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.platform.CurrentPlatformImpl
import kotlin.time.Duration
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ClipboardServiceAndroid(
    private val application: Application,
    private val clipboardManager: ClipboardManager,
    private val windowCoroutineScope: WindowCoroutineScope,
    private val getClipboardAutoClear: GetClipboardAutoClear,
) : ClipboardService {

    private val autoClearMutex = Mutex()

    override fun setPrimaryClip(value: String, concealed: Boolean) {
        val clip = createPlainTextClip(
            value = value,
            concealed = concealed,
        )
        clipboardManager.setPrimaryClip(clip)
        scheduleAutoClear()
    }

    override fun clearPrimaryClip() {
        cancelAutoClear()
        clearPrimaryClip(clipboardManager)
    }

    private fun cancelAutoClear() = launchAutoClearMutex {
        internalCancelAutoClear()
    }

    private fun scheduleAutoClear() = launchAutoClearMutex {
        val duration = getClipboardAutoClear()
            .first()
        internalScheduleAutoClear(
            duration = duration,
        )
    }

    private fun launchAutoClearMutex(
        block: suspend () -> Unit,
    ) {
        windowCoroutineScope.launch {
            autoClearMutex.withLock {
                block()
            }
        }
    }

    private fun internalCancelAutoClear() {
        ClipboardClearWorker.cancel(application)
    }

    private fun internalScheduleAutoClear(
        duration: Duration,
    ) {
        if (duration == Duration.INFINITE) {
            cancelAutoClear()
            return
        }

        if (!duration.isPositive()) {
            clearPrimaryClip()
            return
        }

        ClipboardClearWorker.enqueue(
            context = application,
            delay = duration,
        )
    }

    // Chromebooks do not show the copy notification, at least for now, therefore
    // we want to show the copy notification for those devices.
    override fun hasCopyNotification() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !CurrentPlatformImpl.isChromebook
}

private fun createPlainTextClip(
    value: String,
    concealed: Boolean,
): ClipData {
    val clip = ClipData.newPlainText(null, value)
    clip.description.extras = PersistableBundle().apply {
        // Do not show the plain value if it
        // should be concealed.
        val extraIsSensitiveKey =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ClipDescription.EXTRA_IS_SENSITIVE
            } else {
                // Some of the OS versions do still check for the
                // extra, namely:
                // https://github.com/AChep/keyguard-app/issues/1239
                "android.content.extra.IS_SENSITIVE"
            }
        putBoolean(extraIsSensitiveKey, concealed)
    }
    return clip
}

internal fun clearPrimaryClip(
    clipboardManager: ClipboardManager,
) {
    // Overwrite the value first: some OEM builds ignore the
    // clear call and keep the copied secret.
    // https://github.com/AChep/keyguard-app/issues/1700
    val clip = createPlainTextClip(
        value = "",
        concealed = true,
    )
    clipboardManager.setPrimaryClip(clip)
    // Then remove the blank entry, if the OS supports it.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        clipboardManager.clearPrimaryClip()
    }
}
