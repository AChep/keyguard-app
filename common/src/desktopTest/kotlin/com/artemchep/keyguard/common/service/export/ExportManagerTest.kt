package com.artemchep.keyguard.common.service.export

import arrow.core.right
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DownloadAttachmentRequestData
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.dirs.DirsService
import com.artemchep.keyguard.common.service.download.DownloadAttachmentSourceLoader
import com.artemchep.keyguard.common.service.download.DownloadProgress
import com.artemchep.keyguard.common.service.download.DownloadWriter
import com.artemchep.keyguard.common.service.download.awaitCompleteResult
import com.artemchep.keyguard.common.service.download.awaitNotificationResult
import com.artemchep.keyguard.common.service.download.writeBytes
import com.artemchep.keyguard.common.service.export.impl.ExportManagerBase
import com.artemchep.keyguard.common.service.export.model.ExportFormat
import com.artemchep.keyguard.common.service.export.model.ExportRequest
import com.artemchep.keyguard.common.service.export.model.JsonExportTarget
import com.artemchep.keyguard.common.service.session.VaultSessionLocker
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.util.age.AgePassword
import com.artemchep.keyguard.util.age.AgeZipReader
import com.artemchep.keyguard.util.zip.ZipReader
import com.artemchep.keyguard.util.zip.createZipService
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.toSet
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.io.Buffer
import kotlinx.io.Sink
import kotlinx.io.readByteArray
import kotlinx.io.readString

class ExportManagerTest {
    @Test
    fun encryptedExportPreservesFilterAndReleasesItsScope() = runBlocking {
        val windowJob = Job()
        val window = object : WindowCoroutineScope {
            override val coroutineContext = windowJob + Dispatchers.Default
        }
        val output = Buffer()
        var receivedFilter: DFilter? = null
        val manager = manager(window, object : DirsService {
            override fun saveToDownloads(fileName: String, write: suspend (Sink) -> Unit) = ioEffect {
                assertEquals("keyguard_export_test.zip", fileName)
                write(output)
                "file:///export.zip"
            }
        }) { receivedFilter = it }
        val existingJobs = windowJob.children.toSet()
        try {
            val request = ExportRequest(DFilter.All, "secret", true)
            val result = manager.queue(request)
            assertEquals("file:///export.zip", withTimeout(5000) { result.flow.awaitCompleteResult() }.getOrNull())
            assertEquals(request.filter, receivedFilter)
            val bytes = output.readByteArray()
            ZipReader(Buffer().apply { write(bytes) }, "secret").use { reader ->
                val entry = assertNotNull(reader.nextEntry())
                assertEquals("vault.json", entry.name)
                assertEquals("{\"items\":[]}", entry.source.readString())
                val attachment = assertNotNull(reader.nextEntry())
                assertEquals("attachments/attachment/file.txt", attachment.name)
                assertEquals("attachment bytes", attachment.source.readString())
                assertNull(reader.nextEntry())
            }
            assertFails {
                ZipReader(Buffer().apply { write(bytes) }, "wrong").use { reader ->
                    reader.nextEntry()?.source?.readByteArray()
                }
            }
            withTimeout(5000) { windowJob.children.filter { it !in existingJobs }.toList().forEach { it.join() } }
            assertNull(manager.getNotificationProgress(result.exportId))
            // A late subscriber still sees completion after the pool entry is removed.
            assertEquals("file:///export.zip", result.flow.awaitCompleteResult().getOrNull())
        } finally {
            windowJob.cancelAndJoin()
        }
    }

    @Test
    fun ageExportPreservesFilterAttachmentsAndReleasesItsScope() = runBlocking {
        val windowJob = Job()
        val window = object : WindowCoroutineScope {
            override val coroutineContext = windowJob + Dispatchers.Default
        }
        val output = Buffer()
        var receivedFilter: DFilter? = null
        val manager = manager(window, object : DirsService {
            override fun saveToDownloads(fileName: String, write: suspend (Sink) -> Unit) = ioEffect {
                assertEquals("keyguard_export_test.zip.age", fileName)
                write(output)
                "file:///export.zip.age"
            }
        }, expectedTarget = JsonExportTarget.Bitwarden) { receivedFilter = it }
        val existingJobs = windowJob.children.toSet()
        try {
            val request = ExportRequest(
                DFilter.All, "secret", true,
                format = ExportFormat.ZipAge,
                jsonTarget = JsonExportTarget.Bitwarden,
            )
            val result = manager.queue(request)
            assertEquals("file:///export.zip.age", withTimeout(30000) { result.flow.awaitCompleteResult() }.getOrNull())
            assertEquals(request.filter, receivedFilter)
            val bytes = output.readByteArray()
            AgeZipReader(Buffer().apply { write(bytes) }, AgePassword("secret")).use { reader ->
                val entry = assertNotNull(reader.nextEntry())
                assertEquals("vault.json", entry.name)
                assertEquals("{\"items\":[]}", entry.source.readString())
                val attachment = assertNotNull(reader.nextEntry())
                assertEquals("attachments/attachment/file.txt", attachment.name)
                assertEquals("attachment bytes", attachment.source.readString())
                assertNull(reader.nextEntry())
            }
            assertFails {
                AgeZipReader(Buffer().apply { write(bytes) }, AgePassword("wrong")).use { reader ->
                    reader.nextEntry()?.source?.readByteArray()
                }
            }
            withTimeout(30000) { windowJob.children.filter { it !in existingJobs }.toList().forEach { it.join() } }
            assertNull(manager.getNotificationProgress(result.exportId))
            // A late subscriber still sees completion after the pool entry is removed.
            assertEquals("file:///export.zip.age", result.flow.awaitCompleteResult().getOrNull())
        } finally {
            windowJob.cancelAndJoin()
        }
    }

    @Test
    fun kdbxExportUsesKdbxFileAndLoadsAttachments() = runBlocking {
        val windowJob = Job()
        val window = object : WindowCoroutineScope {
            override val coroutineContext = windowJob + Dispatchers.Default
        }
        val output = Buffer()
        val kdbx = object : KdbxExportService {
            override suspend fun export(
                sink: Sink,
                password: String,
                data: ExportVaultData,
                loadAttachment: KdbxAttachmentLoader?,
            ) {
                val loader = assertNotNull(loadAttachment)
                val cipher = data.ciphers.single()
                val content = Buffer()
                loader.load(cipher, cipher.attachments.single(), content)
                sink.write("$password:".encodeToByteArray() + content.readByteArray())
            }
        }
        val manager = manager(window, object : DirsService {
            override fun saveToDownloads(fileName: String, write: suspend (Sink) -> Unit) = ioEffect {
                assertEquals("keyguard_export_test.kdbx", fileName)
                write(output)
                "file:///export.kdbx"
            }
        }, kdbx = kdbx) {}
        try {
            val request = ExportRequest(DFilter.All, "secret", true, ExportFormat.Kdbx)
            val result = manager.queue(request)
            assertEquals("file:///export.kdbx", withTimeout(5000) { result.flow.awaitCompleteResult() }.getOrNull())
            assertEquals("secret:attachment bytes", output.readString())
        } finally {
            windowJob.cancelAndJoin()
        }
    }

    @Test
    fun kdbxExportWithoutAttachmentsHasNoAttachmentLoader() = runBlocking {
        val windowJob = Job()
        val window = object : WindowCoroutineScope {
            override val coroutineContext = windowJob + Dispatchers.Default
        }
        var loaderProvided: Boolean? = null
        val kdbx = object : KdbxExportService {
            override suspend fun export(
                sink: Sink,
                password: String,
                data: ExportVaultData,
                loadAttachment: KdbxAttachmentLoader?,
            ) {
                loaderProvided = loadAttachment != null
            }
        }
        val manager = manager(window, object : DirsService {
            override fun saveToDownloads(fileName: String, write: suspend (Sink) -> Unit) = ioEffect {
                write(Buffer())
                "file:///export.kdbx"
            }
        }, kdbx = kdbx) {}
        try {
            val request = ExportRequest(DFilter.All, "secret", false, ExportFormat.Kdbx)
            val result = manager.queue(request)
            assertEquals("file:///export.kdbx", withTimeout(5000) { result.flow.awaitCompleteResult() }.getOrNull())
            assertEquals(false, loaderProvided)
        } finally {
            windowJob.cancelAndJoin()
        }
    }

    @Test
    fun cancellationWaitsForWriterCleanupAndReleasesScope() = runBlocking {
        val windowJob = Job()
        val window = object : WindowCoroutineScope {
            override val coroutineContext = windowJob + Dispatchers.Default
        }
        val started = CompletableDeferred<Unit>()
        var cleaned = false
        val manager = manager(window, object : DirsService {
            override fun saveToDownloads(fileName: String, write: suspend (Sink) -> Unit) = ioEffect<String?> {
                try {
                    started.complete(Unit)
                    awaitCancellation()
                } finally {
                    cleaned = true
                }
            }
        }, onLaunch = {}) {}
        val existingJobs = windowJob.children.toSet()
        try {
            val result = manager.queue(ExportRequest(DFilter.All, "secret", false))
            withTimeout(5000) { started.await() }
            val observer = assertNotNull(manager.getNotificationProgress(result.exportId))
            manager.cancel(result.exportId)
            val complete = withTimeout(5000) { result.flow.awaitCompleteResult() }
            assertTrue(complete.leftOrNull() is CancellationException)
            assertTrue(cleaned)
            withTimeout(5000) { windowJob.children.filter { it !in existingJobs }.toList().forEach { it.join() } }
            assertNull(manager.getNotificationProgress(result.exportId))
            assertNull(withTimeout(5000) { observer.awaitNotificationResult() })
        } finally {
            windowJob.cancelAndJoin()
        }
    }

    @Test
    fun writeFailureIsReportedAndReleasesScope() = runBlocking {
        val windowJob = Job()
        val window = object : WindowCoroutineScope {
            override val coroutineContext = windowJob + Dispatchers.Default
        }
        val failure = IllegalStateException("disk full")
        val manager = manager(window, object : DirsService {
            override fun saveToDownloads(fileName: String, write: suspend (Sink) -> Unit) = ioEffect<String?> {
                throw failure
            }
        }) {}
        val existingJobs = windowJob.children.toSet()
        try {
            val result = manager.queue(ExportRequest(DFilter.All, "secret", false))
            val reported = withTimeout(5000) { result.flow.awaitCompleteResult() }.leftOrNull()
            assertIs<IllegalStateException>(reported)
            assertEquals(failure.message, reported.message)
            withTimeout(5000) { windowJob.children.filter { it !in existingJobs }.toList().forEach { it.join() } }
        } finally {
            windowJob.cancelAndJoin()
        }
    }

    @Test
    fun lateNotificationObserverReceivesWriteFailureAfterScopeCleanup() = runBlocking {
        val windowJob = Job()
        val window = object : WindowCoroutineScope {
            override val coroutineContext = windowJob + Dispatchers.Default
        }
        val manager = manager(window, object : DirsService {
            override fun saveToDownloads(fileName: String, write: suspend (Sink) -> Unit) = ioEffect<String?> {
                error("disk full")
            }
        }, onLaunch = {}) {}
        val existingJobs = windowJob.children.toSet()
        try {
            val result = manager.queue(ExportRequest(DFilter.All, "secret", false))
            withTimeout(5000) { windowJob.children.filter { it !in existingJobs }.toList().forEach { it.join() } }

            val direct = withTimeout(5000) { result.flow.awaitCompleteResult().leftOrNull() }
            assertEquals("disk full", direct?.message)
            val progress = assertNotNull(manager.getNotificationProgress(result.exportId))
            // Looking up the flow alone must not consume the pending result.
            assertNotNull(manager.getNotificationProgress(result.exportId))
            val failure = withTimeout(5000) { progress.awaitNotificationResult()?.leftOrNull() }
            assertEquals("disk full", failure?.message)
            assertNull(manager.getNotificationProgress(result.exportId))
        } finally {
            windowJob.cancelAndJoin()
        }
    }

    @Test
    fun fatalWriteFailureCompletesProgressAndIsRethrown() = runBlocking {
        val windowJob = Job()
        val handled = CompletableDeferred<Throwable>()
        val handler = CoroutineExceptionHandler { _, error -> handled.complete(error) }
        val window = object : WindowCoroutineScope {
            override val coroutineContext = windowJob + Dispatchers.Default + handler
        }
        val failure = OutOfMemoryError("Synthetic export failure")
        val manager = manager(window, object : DirsService {
            override fun saveToDownloads(fileName: String, write: suspend (Sink) -> Unit) = ioEffect<String?> {
                throw failure
            }
        }) {}
        val existingJobs = windowJob.children.toSet()
        try {
            val result = manager.queue(ExportRequest(DFilter.All, "secret", false))
            val reported = withTimeout(5000) { result.flow.awaitCompleteResult() }.leftOrNull()
            assertIs<OutOfMemoryError>(reported)
            assertEquals(failure.message, reported.message)
            val uncaught = withTimeout(5000) { handled.await() }
            assertIs<OutOfMemoryError>(uncaught)
            assertEquals(failure.message, uncaught.message)
            withTimeout(5000) { windowJob.children.filter { it !in existingJobs }.toList().forEach { it.join() } }
            assertNull(manager.getNotificationProgress(result.exportId))
            // Completion remains available after the failed producer has been removed.
            assertSame(reported, withTimeout(5000) { result.flow.awaitCompleteResult() }.leftOrNull())
        } finally {
            windowJob.cancelAndJoin()
        }
    }

    @Test
    fun alreadyCancelledWindowCompletesProgressAndRemovesEntry() = runBlocking {
        val windowJob = Job()
        val window = object : WindowCoroutineScope {
            override val coroutineContext = windowJob + Dispatchers.Default
        }
        val manager = manager(window, object : DirsService {
            override fun saveToDownloads(fileName: String, write: suspend (Sink) -> Unit) = ioEffect<String?> {
                awaitCancellation()
            }
        }) {}
        try {
            windowJob.cancelAndJoin()
            val result = manager.queue(ExportRequest(DFilter.All, "secret", false))
            val reported = withTimeout(5000) { result.flow.awaitCompleteResult() }.leftOrNull()
            assertIs<CancellationException>(reported)
            // The writer publishes cancellation before its finally block removes the entry.
            withTimeout(5000) {
                while (manager.getNotificationProgress(result.exportId) != null) {
                    yield()
                }
            }
            assertTrue(windowJob.children.none())
        } finally {
            windowJob.cancelAndJoin()
        }
    }

    private fun manager(
        window: WindowCoroutineScope,
        dirs: DirsService,
        kdbx: KdbxExportService = stub { error("Must not export a KDBX file") },
        expectedTarget: JsonExportTarget = JsonExportTarget.Keyguard,
        onLaunch: (ExportManager.(String) -> Unit)? = null,
        onFilter: (DFilter) -> Unit,
    ): ExportManagerBase {
        val lockerScope = CoroutineScope(window.coroutineContext)
        return ExportManagerBase(
            windowCoroutineScope = window,
            cryptoGenerator = stub<CryptoGenerator> { "export" },
            exportVaultDataService = object : ExportVaultDataService {
                override suspend fun create(filter: DFilter): ExportVaultData {
                    onFilter(filter)
                    val cipher = DSecret(
                        id = "cipher", accountId = "account", folderId = null,
                        organizationId = null, collectionIds = emptySet(),
                        revisionDate = Instant.fromEpochMilliseconds(0), createdDate = null,
                        archivedDate = null, deletedDate = null, service = BitwardenService(),
                        name = "Fixture", notes = "", favorite = false, reprompt = false,
                        synced = true, type = DSecret.Type.SecureNote,
                        attachments = listOf(DSecret.Attachment.Local(
                            id = "attachment", url = "file:///fixture", fileName = "file.txt", size = 16L,
                        )),
                    )
                    return ExportVaultData(listOf(cipher), emptyList(), emptyList(), emptyList())
                }
                override fun exportJson(data: ExportVaultData, target: JsonExportTarget): String {
                    assertEquals(expectedTarget, target)
                    return "{\"items\":[]}"
                }
            },
            kdbxExportService = kdbx,
            dirsService = dirs,
            zipService = createZipService(),
            dateFormatter = stub<DateFormatter> { "test" },
            downloadSourceLoader = object : DownloadAttachmentSourceLoader {
                override fun fileLoader(request: DownloadAttachmentRequestData, writer: DownloadWriter) = flow {
                    writer.writeBytes("attachment bytes".encodeToByteArray())
                    emit(DownloadProgress.Loading(16L, 16L))
                    emit(DownloadProgress.Complete(null.right()))
                }
            },
            downloadAttachmentMetadata = stub {
                ioEffect {
                    DownloadAttachmentRequestData(
                        localCipherId = "cipher", remoteCipherId = null, attachmentId = "attachment",
                        source = DownloadAttachmentRequestData.DirectSource("attachment bytes".encodeToByteArray()),
                        name = "file.txt", encryptionKey = null,
                    )
                }
            },
            vaultSessionLocker = VaultSessionLocker(
                getVaultLockAfterTimeout = stub { flowOf(Duration.INFINITE) },
                clearVaultSession = stub { error("Must not lock during export") },
                scope = lockerScope,
            ),
            onLaunch = onLaunch,
        )
    }

    private inline fun <reified T> stub(crossinline invoke: () -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { proxy, method, args ->
            // Keep the Object methods working, so a failing assertion reports the
            // assertion instead of the stub's own result.
            if (method.declaringClass == Any::class.java) {
                when (method.name) {
                    "toString" -> "stub<" + T::class.java.simpleName + ">"
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.firstOrNull()
                    else -> invoke()
                }
            } else {
                invoke()
            }
        } as T
}
