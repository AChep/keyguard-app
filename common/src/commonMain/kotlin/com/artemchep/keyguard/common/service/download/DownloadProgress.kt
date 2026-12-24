package com.artemchep.keyguard.common.service.download

import arrow.core.Either
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last

sealed interface DownloadProgress {
    data object None : DownloadProgress

    data class Loading(
        val downloaded: Long? = null,
        val total: Long? = null,
    ) : DownloadProgress {
        /**
         * The share of the [total] that is downloaded, or `null` if it is
         * unknown. An empty total has no share, its ratio would be NaN.
         */
        val percentage: Float? =
            if (downloaded != null && total != null && total > 0L) {
                val p = downloaded.toDouble() / total.toDouble()
                p.toFloat().coerceIn(0f..1f)
            } else {
                null
            }
    }

    data class Complete(
        val result: Either<Throwable, String?>,
    ) : DownloadProgress
}

/** Removed and cancelled transfers need no notification or retry. */
internal suspend fun Flow<DownloadProgress>.awaitNotificationResult(): Either<Throwable, String?>? {
    val terminal = first { it !is DownloadProgress.Loading }
    return (terminal as? DownloadProgress.Complete)?.result
        ?.takeUnless { it.leftOrNull() is CancellationException }
}

/**
 * Awaits the terminal event of a download flow and returns its result.
 * Fails if the flow finishes without a [DownloadProgress.Complete] event.
 */
suspend fun Flow<DownloadProgress>.awaitCompleteResult(): Either<Throwable, String?> {
    val complete = last()
    check(complete is DownloadProgress.Complete) {
        "Download did not complete."
    }
    return complete.result
}

/** The steps of a progress of known total. */
private const val PROGRESS_STEPS = 100L

/** The bytes a progress of unknown total moves by before it is published again. */
private const val PROGRESS_STEP_BYTES = 1024L * 1024L

/**
 * Whether the progress moved a step on from the [previous] one: a whole
 * percent, or a MiB if the total is unknown. A load of 100 MB publishes
 * about a hundred updates instead of one per read, and every update
 * rebuilds the screens that show it.
 */
internal fun DownloadProgress.Loading.isStepFrom(
    previous: DownloadProgress.Loading?,
): Boolean = previous == null ||
    previous.total != total ||
    previous.step() != step()

private fun DownloadProgress.Loading.step(): Long? {
    val downloaded = downloaded
        ?: return null
    val total = total
    return if (total != null && total > 0L) {
        downloaded.coerceIn(0L, total) * PROGRESS_STEPS / total
    } else {
        downloaded / PROGRESS_STEP_BYTES
    }
}
