package com.artemchep.keyguard.common.service

import com.artemchep.keyguard.common.io.closeQuietly
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.withTimeout

/** Give deletion a bounded chance to finish after cancellation without masking the probe failure. */
internal suspend fun deleteProbeQuietly(delete: suspend () -> Unit) = closeQuietly {
    withTimeout(5.seconds) { delete() }
}
