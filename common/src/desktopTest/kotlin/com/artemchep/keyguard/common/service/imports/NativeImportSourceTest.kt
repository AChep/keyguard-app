package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.provider.nativeaccount.withNativeImportTarget
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class NativeImportSourceTest : BackupImportTestBase() {
    @Test
    fun `a password protected backup restores attachments into a native account`() = runTest {
        val password = Password("backup")
        backup(password)
        val opened = serviceFor(store).open(LOCATION, password)
        assertIs<ImportOpenResult.Success>(opened).source.assertNativeFiles("file.txt" to "payload")
    }
}

/** Parse a real source, commit the review, then open the stored files after the source is gone. */
internal suspend fun OpenedImportSource.assertNativeFiles(vararg expected: Pair<String, String>) =
    withNativeImportTarget { target ->
        try {
            val plan = assertIs<ImportResult.Success>(parse(snapshots.singleOrNull()?.id, IMPORT_TEST_NOW)).plan
            val result = target.write(plan, this)
            assertEquals(plan.items.size, result.itemCount)
            assertEquals(plan.folders.size, result.folderCount)
        } finally {
            close()
        }
        target.blobs.sweep(target.accountId)
        val files = target.items().flatMap { it.attachments }.map { assertIs<BitwardenCipher.Attachment.Remote>(it) }
        assertEquals(expected.size, files.map { it.url }.distinct().size)
        assertEquals(expected.toMap(), files.associate { it.fileName to target.read(it).decodeToString() })
    }
