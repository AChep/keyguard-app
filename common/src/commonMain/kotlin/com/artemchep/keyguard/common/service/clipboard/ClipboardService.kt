package com.artemchep.keyguard.common.service.clipboard

import com.artemchep.keyguard.common.io.runCatchingNonFatal

interface ClipboardService {
    fun setPrimaryClip(
        value: String,
        concealed: Boolean,
    )

    /** For actions that show success feedback. Some platforms report a rejected write without throwing. */
    fun trySetPrimaryClip(
        value: String,
        concealed: Boolean,
    ): Boolean = runCatchingNonFatal { setPrimaryClip(value, concealed) }.isSuccess

    fun clearPrimaryClip()

    fun hasCopyNotification(): Boolean
}
