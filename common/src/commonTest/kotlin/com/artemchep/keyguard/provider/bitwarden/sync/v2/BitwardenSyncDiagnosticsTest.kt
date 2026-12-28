package com.artemchep.keyguard.provider.bitwarden.sync.v2

import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.BitwardenSyncDiagnostics
import com.artemchep.keyguard.test.RecordingLogRepository
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class BitwardenSyncDiagnosticsTest {
    @Test
    fun `diagnostics does not emit messages when disabled`() = runTest {
        val logRepository = RecordingLogRepository()
        val diagnostics =
            BitwardenSyncDiagnostics(
                logRepository = logRepository,
                enabled = false,
            )

        diagnostics.revisionPrecheck(
            accountId = "account-1",
            serverRevisionDate = "2024-01-01T00:00:00Z",
        )

        assertEquals(emptyList(), logRepository.entries)
    }
}
