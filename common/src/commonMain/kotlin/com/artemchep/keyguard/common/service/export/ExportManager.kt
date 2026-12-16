package com.artemchep.keyguard.common.service.export

import com.artemchep.keyguard.common.service.download.DownloadProgress
import com.artemchep.keyguard.common.service.export.model.ExportRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

interface ExportManager {
    /**
     * Returns the active export or a recent unconsumed result for [exportId].
     * Returns `null` once the result is consumed or evicted.
     */
    fun getProgressFlowByExportId(exportId: String): Flow<Flow<DownloadProgress>?>

    fun cancel(exportId: String)

    class QueueResult(
        val exportId: String,
        val flow: Flow<DownloadProgress>,
    )

    suspend fun queue(
        request: ExportRequest,
    ): QueueResult
}

/** Cancellation is still visible to direct callers, but needs no user notification. */
internal suspend fun Flow<DownloadProgress>.awaitExportNotification(): DownloadProgress.Complete? {
    val terminal = first { it !is DownloadProgress.Loading }
    return (terminal as? DownloadProgress.Complete)
        ?.takeUnless { it.result.leftOrNull() is CancellationException }
}
