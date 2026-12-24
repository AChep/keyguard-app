package com.artemchep.keyguard.common.service.download.store

import arrow.core.right
import com.artemchep.keyguard.common.model.DownloadAttachmentRequestData
import com.artemchep.keyguard.common.service.download.DownloadAttachmentSourceLoader
import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import com.artemchep.keyguard.common.service.download.DownloadManager
import com.artemchep.keyguard.common.service.download.DownloadManagerImpl
import com.artemchep.keyguard.common.service.download.DownloadProgress
import com.artemchep.keyguard.common.service.download.DownloadRepositoryInMemory
import com.artemchep.keyguard.common.service.download.DownloadWriter
import com.artemchep.keyguard.common.service.download.FixedUuidCryptoGenerator
import com.artemchep.keyguard.common.service.download.awaitCompleteResult
import com.artemchep.keyguard.common.service.download.downloadTag
import com.artemchep.keyguard.common.service.download.locationUri
import com.artemchep.keyguard.common.service.download.scheduler.DownloadBackgroundSchedulerNoOp
import com.artemchep.keyguard.common.service.download.writeBytes
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.copy.DataDirectory
import com.artemchep.keyguard.test.withTempDirectory
import com.artemchep.keyguard.util.io.atomic.AtomicDirectoryDestination
import com.artemchep.keyguard.util.io.atomic.AtomicRelativePath
import com.artemchep.keyguard.util.io.toLocalPath
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import net.harawata.appdirs.AppDirsFactory
import java.io.File
import java.net.URI
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class DownloadFileStoreDesktopTest {
    private val dataDirectory = DataDirectory()
    private val store = DownloadFileStoreDesktop(dataDirectory)

    @Test
    fun uriIncludesTheDownloadIdBeforeTheExtensionInAppDirs() = runTest {
        val info = downloadInfo(name = "дані_日本語.bin")
        val downloadsDirectory = AppDirsFactory.getInstance()
            .getUserDownloadsDir(DataDirectory.APP_NAME, null, DataDirectory.APP_AUTHOR)
        val expected = File(downloadsDirectory)
            .resolve("дані_日本語 (download-id).bin")
            .toURI()
            .toString()

        assertEquals(expected, store.uri(info))
    }

    @Test
    fun filenamesWithoutExtensionsKeepTheirStemAndLongNamesKeepTheId() = runTest {
        withTempDirectory { root ->
            val store = store(root)
            suspend fun storedName(name: String) = File(URI(store.uri(downloadInfo(name)))).name

            assertEquals("notes (download-id)", storedName("notes"))
            assertEquals(".env (download-id)", storedName(".env"))
            assertEquals("notes.tar (download-id).gz", storedName("notes.tar.gz"))
            assertEquals("download-id.pdf", storedName("語".repeat(82) + ".pdf"))
            assertEquals("download-id", storedName("a".repeat(250) + "."))
            assertEquals("download-id", storedName("a." + "x".repeat(250)))
        }
    }

    @Test
    fun sameNameDownloadsReadTheirOwnSourcesAndRemovingTheSecondKeepsTheFirst() = runTest {
        withTempDirectory { root ->
            val opened = mutableListOf<String>()
            val manager = manager(root) { opened += it }
            val first = downloadInfo("report.pdf").copy(attachmentId = "first")
            val second = first.copy(attachmentId = "second")
            val firstFile = manager.queue(first).awaitFile()
            val secondFile = manager.queue(second).awaitFile()

            assertEquals(listOf("first", "second"), opened)
            assertEquals("first", firstFile.readText())
            assertEquals("second", secondFile.readText())
            manager.removeByTag(second.downloadTag())
            assertFalse(secondFile.exists())
            assertEquals("first", firstFile.readText())
            assertEquals(DownloadProgress.None, manager.statusByTag(second.downloadTag()).first())
            assertEquals(
                DownloadProgress.Complete(firstFile.toURI().toString().right()),
                manager.statusByTag(first.downloadTag()).first(),
            )
            assertEquals(firstFile, manager.queue(first).awaitFile())
            assertEquals(listOf("first", "second"), opened)
        }
    }

    @Test
    fun overlappingDownloadsCanFinishInReverseOrderAndRemovingTheFirstKeepsTheSecond() = runTest {
        withTempDirectory { root ->
            val started = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            val manager = manager(root) { id ->
                if (id == "first") {
                    started.complete(Unit)
                    resume.await()
                }
            }
            val info = downloadInfo("report.pdf")
            val first = manager.queue(info.copy(attachmentId = "first"))
            started.await()
            val secondFile = try {
                manager.queue(info.copy(attachmentId = "second")).awaitFile()
            } finally {
                resume.complete(Unit)
            }
            val firstFile = first.awaitFile()

            assertEquals("second", secondFile.readText())
            assertEquals("first", firstFile.readText())
            manager.removeByDownloadId(first.info.id)
            assertFalse(firstFile.exists())
            assertEquals("second", secondFile.readText())
        }
    }

    @Test
    fun aPreExistingFileWithTheDisplayNameIsNeverClaimedOrDeleted() = runTest {
        withTempDirectory { root ->
            val store = store(root)
            val info = downloadInfo("report.pdf")
            val legacy = root.resolve("downloads/report.pdf").toFile()
            legacy.parentFile.mkdirs()
            legacy.writeText("original")

            assertFalse(store.exists(info))
            store.writer(info).writeBytes("new".encodeToByteArray())
            val file = File(URI(store.uri(info)))
            assertEquals("new", file.readText())
            assertTrue(store.delete(info))
            assertFalse(file.exists())
            assertEquals("original", legacy.readText())
        }
    }

    @Test
    fun neitherFileNameNorIdCanAddOrEscapeDescendants() = runTest {
        listOf(
            "nested/payload.bin",
            "nested\\payload.bin",
            "payload:stream",
            ".",
            "..",
        ).forEach { name ->
            assertFailsWith<IllegalArgumentException>(message = name) {
                store.uri(downloadInfo(name))
            }
            assertFailsWith<IllegalArgumentException>(message = name) {
                store.uri(downloadInfo("report.pdf").copy(id = name))
            }
        }
    }

    private fun store(root: Path) = DownloadFileStoreDesktop {
        AtomicDirectoryDestination(root.toLocalPath(), AtomicRelativePath.parse("downloads"))
    }

    private fun TestScope.manager(
        root: Path,
        onRead: suspend (String) -> Unit,
    ) = DownloadManagerImpl(
        windowCoroutineScope = object : WindowCoroutineScope, CoroutineScope by backgroundScope {},
        downloadRepository = DownloadRepositoryInMemory(),
        sourceLoader = object : DownloadAttachmentSourceLoader {
            override fun fileLoader(
                request: DownloadAttachmentRequestData,
                writer: DownloadWriter,
            ) = flow {
                onRead(request.attachmentId)
                writer.writeBytes(request.attachmentId.encodeToByteArray())
                emit(DownloadProgress.Complete(writer.locationUri().right()))
            }
        },
        downloadFileStore = store(root),
        downloadBackgroundScheduler = DownloadBackgroundSchedulerNoOp,
        base64Service = Base64ServiceImpl(),
        cryptoGenerator = FixedUuidCryptoGenerator(),
    )

    private suspend fun DownloadManager.QueueResult.awaitFile(): File {
        assertEquals("report.pdf", info.name)
        val uri = flow.awaitCompleteResult().fold({ throw it }, { assertNotNull(it) })
        return File(URI(uri))
    }

    private fun downloadInfo(name: String) = DownloadInfoEntity(
        id = "download-id",
        localCipherId = "local-cipher-id",
        remoteCipherId = "remote-cipher-id",
        attachmentId = "attachment-id",
        url = "https://example.com/file",
        urlIsOneTime = false,
        name = name,
        createdDate = Instant.DISTANT_PAST,
    )
}
