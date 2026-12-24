package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.service.backup.BackupByteRange
import com.artemchep.keyguard.common.service.backup.BackupObjectKey
import com.artemchep.keyguard.common.service.backup.BackupObjectStore
import com.artemchep.keyguard.common.service.backup.BackupObjectStoreException
import com.artemchep.keyguard.common.service.backup.BackupObjectStoreOperation
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.provider.bitwarden.usecase.ImportAttachmentStaging
import com.artemchep.keyguard.provider.bitwarden.usecase.RecordingPendingUploadCoordinator
import kotlinx.coroutines.test.runTest
import kotlinx.io.RawSource
import kotlinx.io.Source
import kotlinx.io.buffered
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals

class BackupImportRetryTest : BackupImportTestBase() {
    private val uploads = RecordingPendingUploadCoordinator()
    private val staging = ImportAttachmentStaging(
        accountId = AccountId("account"),
        pendingUploadCoordinator = uploads,
        cryptoGenerator = NativeCryptoGenerator(),
        base64Service = Base64ServiceImpl(),
    )
    private var blobReads = 0

    @Test
    fun `a transient ZIP close failure discards the staged file without staging it again`() = runTest {
        assertFailsWith<BackupObjectStoreException.Transient> {
            stageBackup(failOnClose = true)
        }

        assertEquals(1, blobReads)
        assertEquals("payload", uploads.stageCalls.single().content)
        assertEquals(uploads.stageCalls.map { it.file }, uploads.deleteCalls)
    }

    @Test
    fun `a transient open failure retries and stages a shared blob once per item`() = runTest {
        val staged = stageBackup(failOnClose = false, copies = 2)

        assertEquals(3, blobReads)
        assertEquals(listOf("payload", "payload"), uploads.stageCalls.map { it.content })
        val files = staged.map { it.single().file }
        assertNotEquals(files.first(), files.last())
        assertEquals(uploads.stageCalls.map { it.file }, files)
        assertEquals(emptyList(), uploads.deleteCalls)
    }

    private suspend fun stageBackup(
        failOnClose: Boolean,
        copies: Int = 1,
    ) = staging.discardOnFailure {
        backup(password = null)
        val unreliable = object : BackupObjectStore by store {
            override suspend fun read(
                key: BackupObjectKey,
                range: BackupByteRange?,
            ): Source {
                if (!key.value.startsWith("blobs/") || ++blobReads != 1) return store.read(key, range)
                val failure = BackupObjectStoreException.Transient(BackupObjectStoreOperation.Read, key)
                if (!failOnClose) throw failure
                // The JVM ZIP reader closes the underlying source after delivering the entry.
                val source = store.read(key, range)
                return object : RawSource by source {
                    override fun close() {
                        source.close()
                        throw failure
                    }
                }.buffered()
            }
        }
        val result = serviceFor(unreliable).open(LOCATION, password = null)
        val opened = assertIs<ImportOpenResult.Success>(result).source
        try {
            val parsed = opened.parse(opened.snapshots.single().id, IMPORT_TEST_NOW)
            val plan = assertIs<ImportResult.Success>(parsed).plan
            val items = List(copies) { plan.items.single() }
            staging.stage(plan.copy(items = items), opened)
        } finally {
            opened.close()
        }
    }
}
