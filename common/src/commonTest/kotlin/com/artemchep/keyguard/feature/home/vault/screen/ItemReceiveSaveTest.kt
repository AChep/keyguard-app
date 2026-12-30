package com.artemchep.keyguard.feature.home.vault.screen

import com.artemchep.keyguard.common.service.file.FileAccessToken
import com.artemchep.keyguard.common.service.file.FileMetadata
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.platform.leParseUri
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.readByteArray
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ItemReceiveSaveTest {
    @Test
    fun writesOnlyChosenBytesAndClearsTheExportBuffer() = runTest {
        val files = Files()
        val copy = byteArrayOf(7, 8, 9)
        saveReceivedFile(selected, files, { error("Unexpected cleanup") }) { copy }
        assertContentEquals(byteArrayOf(7, 8, 9), files.content.readByteArray())
        assertContentEquals(ByteArray(3), copy)
        assertFalse(files.deleted)
    }

    @Test
    fun clearedWhileChoosingDestinationRemovesAnEmptyNewFile() = runTest {
        val files = Files()
        saveReceivedFile(selected, files, { error("Unexpected cleanup failure") }) { null }
        assertTrue(files.deleted)
        assertFalse(files.opened)
    }

    @Test
    fun clearingAndOpenFailureLeaveAReplacementOrUnknownDocumentAlone() = runTest {
        for (size in listOf(12L, null)) {
            val files = Files(size = size, failOpen = true)
            saveReceivedFile(selected, files, { error("Unexpected cleanup") }) { null }
            assertFalse(files.opened || files.deleted)
            assertFailsWith<IOException> {
                saveReceivedFile(selected, files, { error("Unexpected cleanup") }) { byteArrayOf(1) }
            }
            assertFalse(files.deleted)
        }
    }

    @Test
    fun unsupportedOverwriteLeavesAnExistingFileIntactAndReleasesTheCopy() = runTest {
        val files = Files()
        val copy = byteArrayOf(7)
        assertFailsWith<IOException> {
            saveReceivedFile(selected.copy(created = false), files, { error("Unexpected cleanup") }) { copy }
        }
        assertFalse(files.opened || files.deleted)
        assertContentEquals(ByteArray(1), copy)
    }

    private val selected = FilePickerResult(
        uri = leParseUri("content://documents/document/selected"),
        name = "file.bin",
        size = null,
        created = true,
    )

    private class Files(
        private val size: Long? = 0L,
        private val failOpen: Boolean = false,
    ) : FileService {
        val content = Buffer()
        var deleted = false
        var opened = false

        override fun exists(uri: String) = !deleted

        override fun metadata(
            uri: String,
            accessToken: FileAccessToken?,
        ) = FileMetadata(null, size)

        override fun readFromFile(uri: String): Source = error("Unexpected read")

        override fun writeToFile(uri: String): Sink {
            if (failOpen) throw IOException("Open failed")
            opened = true
            return content
        }

        override fun delete(uri: String): Boolean {
            deleted = true
            return true
        }
    }
}
