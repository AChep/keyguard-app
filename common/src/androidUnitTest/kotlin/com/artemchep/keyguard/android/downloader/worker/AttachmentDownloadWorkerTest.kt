package com.artemchep.keyguard.android.downloader.worker

import arrow.core.left
import com.artemchep.keyguard.common.service.download.DownloadProgress
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest

class AttachmentDownloadWorkerTest {
    @Test
    fun `removal and writer cancellation finish without retrying`() = runTest {
        val status = MutableStateFlow<DownloadProgress>(DownloadProgress.None)
        assertNull(status.awaitDownloadFailure())
        status.value = DownloadProgress.Complete(CancellationException("Removed").left())
        assertNull(status.awaitDownloadFailure())

        val failure = IllegalStateException("Failed")
        status.value = DownloadProgress.Complete(failure.left())
        assertSame(failure, status.awaitDownloadFailure())
    }
}
