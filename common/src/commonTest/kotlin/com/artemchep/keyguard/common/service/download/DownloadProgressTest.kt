package com.artemchep.keyguard.common.service.download

import arrow.core.left
import arrow.core.right
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest

class DownloadProgressTest {
    @Test
    fun `removal and writer cancellation finish without a notification result`() = runTest {
        val status = MutableStateFlow<DownloadProgress>(DownloadProgress.None)
        assertNull(status.awaitNotificationResult())
        status.value = DownloadProgress.Complete(CancellationException("Removed").left())
        assertNull(status.awaitNotificationResult())

        val failure = IllegalStateException("Failed")
        status.value = DownloadProgress.Complete(failure.left())
        assertSame(failure, status.awaitNotificationResult()?.leftOrNull())
    }

    @Test
    fun `notification skips loading and keeps a successful result with no URI`() = runTest {
        val success = DownloadProgress.Complete(null.right())
        val status = flowOf(DownloadProgress.Loading(), success, DownloadProgress.None)
        assertEquals(success.result, status.awaitNotificationResult())
    }

    @Test
    fun `an empty total has no percentage`() {
        assertNull(DownloadProgress.Loading(downloaded = 0L, total = 0L).percentage)
    }

    @Test
    fun `an unknown size has no percentage`() {
        assertNull(DownloadProgress.Loading().percentage)
        assertNull(DownloadProgress.Loading(downloaded = 5L).percentage)
        assertNull(DownloadProgress.Loading(total = 10L).percentage)
    }

    @Test
    fun `the percentage is the share of the total`() {
        assertEquals(0f, DownloadProgress.Loading(downloaded = 0L, total = 10L).percentage)
        assertEquals(0.5f, DownloadProgress.Loading(downloaded = 5L, total = 10L).percentage)
    }

    @Test
    fun `the percentage stops at the total`() {
        assertEquals(1f, DownloadProgress.Loading(downloaded = 20L, total = 10L).percentage)
    }
}
