package com.artemchep.keyguard.common.service.download

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DownloadProgressTest {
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
