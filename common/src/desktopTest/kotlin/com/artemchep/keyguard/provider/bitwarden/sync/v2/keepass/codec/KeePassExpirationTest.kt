package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec

import app.keemobile.kotpass.models.TimeData
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.buildEntry
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.createTestCipherCodec
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testBitwardenCipher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class KeePassExpirationTest {
    private val codec = createTestCipherCodec()
    private val revision = Instant.parse("2024-01-01T00:00:00Z")

    @Test
    fun `toggling favorite preserves the expiry flag and timestamp independently`() = runTest {
        val deadline = Instant.parse("2025-07-06T17:15:57Z")
        for (enabled in listOf(false, true)) {
            val times = TimeData.create(revision).copy(expires = enabled, expiryTime = deadline)
            val remote = buildEntry(title = "Entry").copy(times = times)
            val local = codec.decode(
                accountId = "account",
                folderId = null,
                cipherId = "cipher",
                remote = remote,
                local = null,
                revisionDate = revision,
                binaries = emptyMap(),
            )
            val edited = local.copy(favorite = !local.favorite)
            assertEquals(deadline.takeIf { enabled }, local.expiredDate)
            assertEquals(local.expiredDate, local.remoteEntity?.expiredDate)
            val entry = codec.encode(edited, remote, emptyMap()).entry
            assertEquals(enabled, entry.times?.expires)
            assertEquals(deadline, entry.times?.expiryTime)
            assertEquals(times, entry.history.single().times)

            val copy = codec.encode(edited, null, emptyMap()).entry
            assertEquals(enabled, copy.times?.expires)
            assertEquals(local.expiredDate, copy.times?.expiryTime)
        }
    }

    @Test
    fun `current file expiry wins over a stale cached date`() = runTest {
        val oldDate = Instant.parse("2021-01-01T00:00:00Z")
        val local = testBitwardenCipher(cipherId = "cipher").copy(expiredDate = oldDate)
        val base = TimeData.create(revision)
        val settings = listOf(
            base,
            base.copy(expiryTime = Instant.fromEpochSeconds(0)),
            base.copy(expiryTime = revision),
            base.copy(expires = true, expiryTime = revision),
        )
        for (times in settings) {
            val remote = buildEntry().copy(times = times)
            val entry = codec.encode(local, remote, emptyMap()).entry
            assertEquals(times.expires, entry.times?.expires)
            assertEquals(times.expiryTime, entry.times?.expiryTime)
        }
    }
}
