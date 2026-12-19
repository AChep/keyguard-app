package com.artemchep.keyguard.common.service.download.scheduler

import android.content.Context
import androidx.work.ExistingWorkPolicy
import com.artemchep.keyguard.android.downloader.worker.AttachmentDownloadWorker

class DownloadBackgroundSchedulerAndroid(
    private val context: Context,
) : DownloadBackgroundScheduler {

    override fun cancel(downloadId: String) {
        AttachmentDownloadWorker.cancel(context, downloadId)
    }

    override suspend fun enqueue(downloadId: String) {
        val args = AttachmentDownloadWorker.Args(
            downloadId = downloadId,
        )
        AttachmentDownloadWorker.enqueueOnce(
            context = context,
            args = args,
            // An explicit requeue can race the cancelled writer's worker finishing.
            policy = ExistingWorkPolicy.REPLACE,
        )
    }
}
