package com.artemchep.keyguard.feature.attachmentpreview

import arrow.core.left
import arrow.core.right
import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AttachmentPreviewLimits
import com.artemchep.keyguard.common.model.AttachmentPreviewPayload
import com.artemchep.keyguard.common.model.AttachmentPreviewPolicy
import com.artemchep.keyguard.common.model.AttachmentPreviewRequest
import com.artemchep.keyguard.common.service.crypto.PemBlock
import com.artemchep.keyguard.common.service.crypto.PemParseResult
import com.artemchep.keyguard.common.service.download.DownloadManager
import com.artemchep.keyguard.common.service.download.DownloadProgress
import com.artemchep.keyguard.common.service.download.DownloadQueueRequest
import com.artemchep.keyguard.common.usecase.CanPreviewAttachment
import com.artemchep.keyguard.common.usecase.GetAttachmentPreview
import com.artemchep.keyguard.common.usecase.impl.CanPreviewAttachmentImpl
import com.artemchep.keyguard.test.testCopyText
import com.artemchep.keyguard.util.gzip.gzip
import dev.snipme.highlights.model.SyntaxLanguage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

class AttachmentPreviewStateProducerTest {
    @Test
    fun `cached local url returns completed download uri`() = runTest {
        val localUrl = cachedAttachmentPreviewLocalUrl(
            args = args,
            downloadManager = FakeDownloadManager(
                status = DownloadProgress.Complete("file:///tmp/preview.txt".right()),
            ),
        )

        assertEquals("file:///tmp/preview.txt", localUrl)
    }

    @Test
    fun `cached local url ignores incomplete failed and null uri statuses`() = runTest {
        val statuses = listOf<DownloadProgress>(
            DownloadProgress.None,
            DownloadProgress.Loading(),
            DownloadProgress.Complete(RuntimeException().left()),
            DownloadProgress.Complete(null.right()),
        )

        statuses.forEach { status ->
            val localUrl = cachedAttachmentPreviewLocalUrl(
                args = args,
                downloadManager = FakeDownloadManager(status = status),
            )

            assertEquals(null, localUrl)
        }
    }

    @Test
    fun `plain text files decode as text content`() {
        val content = decodeTextPreview(
            fileName = "notes.txt",
            bytes = "hello".encodeToByteArray(),
            copyText = testCopyText(),
        )

        val text = assertIs<AttachmentPreviewContent.Text>(content)
        assertEquals("hello", text.text)
        assertEquals(1, text.lineIndex.size)
        assertEquals(5, text.lineIndex.maxLineLength)
    }

    @Test
    fun `markdown files decode as markdown content`() {
        val content = decodeTextPreview(
            fileName = "README.md",
            bytes = "# Hello".encodeToByteArray(),
            copyText = testCopyText(),
        )

        val markdown = assertIs<AttachmentPreviewContent.Markdown>(content)
        assertEquals("# Hello", markdown.text)
        assertEquals(1, markdown.lineIndex.size)
        assertEquals(7, markdown.lineIndex.maxLineLength)
    }

    @Test
    fun `csv files decode as table content`() {
        val source = "name,url\nGitHub,https://github.com"
        val content = decodeTextPreview(
            fileName = "logins.csv",
            bytes = source.encodeToByteArray(),
            copyText = testCopyText(),
        )

        val table = assertIs<AttachmentPreviewContent.Table>(content)
        assertEquals(source, table.text)
        assertEquals(
            listOf(
                listOf("name", "url"),
                listOf("GitHub", "https://github.com"),
            ),
            table.table.rows,
        )
    }

    @Test
    fun `csv files detect the semicolon delimiter`() {
        val content = decodeTextPreview(
            fileName = "prices.csv",
            bytes = "item;price\ntea;1,50".encodeToByteArray(),
            copyText = testCopyText(),
        )

        val table = assertIs<AttachmentPreviewContent.Table>(content)
        assertEquals(listOf("tea", "1,50"), table.table.rows[1])
    }

    @Test
    fun `tsv files split on tabs`() {
        val content = decodeTextPreview(
            fileName = "data.tsv",
            bytes = listOf("a,b\tc", "1\t2").joinToString("\n").encodeToByteArray(),
            copyText = testCopyText(),
        )

        val table = assertIs<AttachmentPreviewContent.Table>(content)
        assertEquals(listOf("a,b", "c"), table.table.rows[0])
    }

    @Test
    fun `malformed csv files fall back to text content`() {
        val content = decodeTextPreview(
            fileName = "broken.csv",
            bytes = "name,notes\nGitHub,\"unterminated".encodeToByteArray(),
            copyText = testCopyText(),
        )

        assertIs<AttachmentPreviewContent.Text>(content)
    }

    @Test
    fun `text decode rejects nul bytes`() {
        val content = decodeTextPreview(
            fileName = "notes.txt",
            bytes = byteArrayOf('a'.code.toByte(), 0, 'b'.code.toByte()),
            copyText = testCopyText(),
        )

        val error = assertIs<AttachmentPreviewContent.Error>(content)
        assertEquals(AttachmentPreviewError.TextDecode, error.type)
    }

    @Test
    fun `text decode strips utf8 byte order mark`() {
        val content = decodeTextPreview(
            fileName = "notes.txt",
            bytes = byteArrayOf(
                0xEF.toByte(),
                0xBB.toByte(),
                0xBF.toByte(),
            ) + "hello".encodeToByteArray(),
            copyText = testCopyText(),
        )

        val text = assertIs<AttachmentPreviewContent.Text>(content)
        assertEquals("hello", text.text)
        assertEquals(5, text.lineIndex.maxLineLength)
    }

    @Test
    fun `policy errors are returned without local status or preview fetch`() = runTest {
        val cases = listOf(
            Triple(
                args.copy(
                    fileName = "notes.txt",
                    encryptedSize = AttachmentPreviewLimits.MAX_ENCRYPTED_BYTES + 1,
                ),
                CanPreviewAttachmentImpl(),
                AttachmentPreviewError.TooLarge,
            ),
            Triple(
                args.copy(
                    fileName = "archive.7z",
                    encryptedSize = 1L,
                ),
                CanPreviewAttachmentImpl(),
                AttachmentPreviewError.UnsupportedFileType,
            ),
            Triple(
                args.copy(
                    fileName = "notes.txt",
                    encryptedSize = 1L,
                ),
                StaticCanPreviewAttachment(AttachmentPreviewPolicy.UnsupportedPlatform),
                AttachmentPreviewError.UnsupportedPlatform,
            ),
        )

        cases.forEach { (args, canPreviewAttachment, expectedError) ->
            val downloadManager = FakeDownloadManager(status = DownloadProgress.None)
            val getAttachmentPreview = CountingGetAttachmentPreview()

            val state = createAttachmentPreviewState(
                args = args,
                canPreviewAttachment = canPreviewAttachment,
                getAttachmentPreview = getAttachmentPreview,
                downloadManager = downloadManager,
                copyText = testCopyText(),
                gpgKeyDecoder = testGpgKeyDecoder(),
                pemDecoder = testPemDecoder(),
            )

            val error = assertIs<AttachmentPreviewContent.Error>(state.content)
            assertEquals(expectedError, error.type)
            assertEquals(0, downloadManager.statusByTagCalls)
            assertEquals(0, getAttachmentPreview.calls)
        }
    }

    @Test
    fun `previewable route passes encrypted size to preview request`() = runTest {
        val downloadManager = FakeDownloadManager(status = DownloadProgress.None)
        val getAttachmentPreview = CountingGetAttachmentPreview()

        val state = createAttachmentPreviewState(
            args = args.copy(encryptedSize = 123L),
            canPreviewAttachment = CanPreviewAttachmentImpl(),
            getAttachmentPreview = getAttachmentPreview,
            downloadManager = downloadManager,
            copyText = testCopyText(),
            gpgKeyDecoder = testGpgKeyDecoder(),
            pemDecoder = testPemDecoder(),
        )

        val text = assertIs<AttachmentPreviewContent.Text>(state.content)
        assertEquals("ok", text.text)
        assertEquals(1, downloadManager.statusByTagCalls)
        assertEquals(1, getAttachmentPreview.calls)
        assertEquals(123L, getAttachmentPreview.lastRequest?.encryptedSize)
    }

    @Test
    fun `gzip files decode as the file they wrap`() = runTest {
        val state = createGzipPreviewState(
            fileName = "Main.kt.gz",
            bytes = "fun main() = Unit".encodeToByteArray().gzip(),
        )

        val text = assertIs<AttachmentPreviewContent.Text>(state.content)
        assertEquals("fun main() = Unit", text.text)
        assertEquals(SyntaxLanguage.KOTLIN, text.syntaxLanguage)
        assertEquals("Main.kt.gz", state.fileName)
    }

    @Test
    fun `gzip tsv files split on tabs`() = runTest {
        val state = createGzipPreviewState(
            fileName = "data.tsv.gz",
            bytes = listOf("a,b\tc", "1\t2").joinToString("\n").encodeToByteArray().gzip(),
        )

        val table = assertIs<AttachmentPreviewContent.Table>(state.content)
        assertEquals(listOf("a,b", "c"), table.table.rows[0])
    }

    @Test
    fun `damaged gzip files return gzip error`() = runTest {
        val state = createGzipPreviewState(
            fileName = "app.log.gz",
            bytes = "not gzip".encodeToByteArray(),
        )

        val error = assertIs<AttachmentPreviewContent.Error>(state.content)
        assertEquals(AttachmentPreviewError.GzipInvalid, error.type)
    }

    @Test
    fun `gzip files over the decompressed limit return gzip too large error`() = runTest {
        val size = AttachmentPreviewLimits.MAX_ENTRY_PREVIEW_BYTES.toInt() + 1
        val state = createGzipPreviewState(
            fileName = "app.log.gz",
            bytes = ByteArray(size) { 'a'.code.toByte() }.gzip(),
        )

        val error = assertIs<AttachmentPreviewContent.Error>(state.content)
        assertEquals(AttachmentPreviewError.GzipTooLarge, error.type)
    }

    @Test
    fun `gzip files of an unsupported type are not inflated`() = runTest {
        val state = createGzipPreviewState(
            fileName = "backup.tar.gz",
            bytes = "not gzip".encodeToByteArray(),
            canPreviewAttachment = StaticCanPreviewAttachment(AttachmentPreviewPolicy.Previewable),
        )

        val error = assertIs<AttachmentPreviewContent.Error>(state.content)
        assertEquals(AttachmentPreviewError.UnsupportedFileType, error.type)
    }

    @Test
    fun `gzip files leave the payload bytes as they are`() = runTest {
        val bytes = "hello".encodeToByteArray().gzip()
        val original = bytes.copyOf()
        createGzipPreviewState(
            fileName = "app.log.gz",
            bytes = bytes,
        )

        assertContentEquals(original, bytes)
    }

    private suspend fun createGzipPreviewState(
        fileName: String,
        bytes: ByteArray,
        canPreviewAttachment: CanPreviewAttachment = CanPreviewAttachmentImpl(),
        pemDecoder: AttachmentPreviewPemDecoder = testPemDecoder(),
    ) = createAttachmentPreviewState(
        args = args.copy(fileName = fileName),
        canPreviewAttachment = canPreviewAttachment,
        getAttachmentPreview = CountingGetAttachmentPreview(bytes),
        downloadManager = FakeDownloadManager(status = DownloadProgress.None),
        copyText = testCopyText(),
        gpgKeyDecoder = testGpgKeyDecoder(),
        pemDecoder = pemDecoder,
    )

    @Test
    fun `gzip JSON produces a tree while preserving source`() = runTest {
        val source = "{\"enabled\":true}"
        val state = createGzipPreviewState("config.json.gz", source.encodeToByteArray().gzip())
        val content = assertIs<AttachmentPreviewContent.Json>(state.content)
        assertEquals(source, content.text)
        assertEquals(null, content.preview.error)
        assertEquals(SyntaxLanguage.DEFAULT, content.syntaxLanguage)
    }

    @Test
    fun `gzip PEM files inflate and decode as pem content`() = runTest {
        val source = """
            -----BEGIN CERTIFICATE-----
            AQID
            -----END CERTIFICATE-----
        """.trimIndent() + "\n"
        val decoder = testPemDecoder(
            parser = testPemParser(
                PemParseResult.Success(
                    blocks = listOf(PemBlock.Opaque(label = "CERTIFICATE", byteLength = 3)),
                ),
            ),
        )
        val state = createGzipPreviewState(
            fileName = "bundle.pem.gz",
            bytes = source.encodeToByteArray().gzip(),
            pemDecoder = decoder,
        )
        val content = assertIs<AttachmentPreviewContent.Pem>(state.content)
        assertEquals(source, content.source?.text)
        assertEquals("bundle.pem.gz", state.fileName)
    }
}

private class StaticCanPreviewAttachment(
    private val policy: AttachmentPreviewPolicy,
) : CanPreviewAttachment {
    override fun invoke(
        fileName: String,
        encryptedSize: Long?,
    ): AttachmentPreviewPolicy = policy
}

private class FakeDownloadManager(
    private val status: DownloadProgress,
) : DownloadManager {
    override fun statusByDownloadId2(
        downloadId: String,
    ): Flow<DownloadProgress> = flowOf(status)

    var statusByTagCalls = 0
        private set

    override fun statusByTag(
        tag: DownloadInfoEntity.AttachmentDownloadTag,
    ): Flow<DownloadProgress> {
        statusByTagCalls++
        return flowOf(status)
    }

    override suspend fun queue(
        downloadInfo: DownloadInfoEntity,
    ): DownloadManager.QueueResult = error("Unexpected queue.")

    override suspend fun queue(
        request: DownloadQueueRequest,
    ): DownloadManager.QueueResult = error("Unexpected queue.")

    override suspend fun removeByDownloadId(
        downloadId: String,
    ) = error("Unexpected remove.")

    override suspend fun removeByTag(
        tag: DownloadInfoEntity.AttachmentDownloadTag,
    ) = error("Unexpected remove.")
}

private class CountingGetAttachmentPreview(
    private val bytes: ByteArray = "ok".encodeToByteArray(),
) : GetAttachmentPreview {
    var calls = 0
        private set
    var lastRequest: AttachmentPreviewRequest? = null
        private set

    override fun invoke(
        request: AttachmentPreviewRequest,
    ): IO<AttachmentPreviewPayload> = {
        calls++
        lastRequest = request
        AttachmentPreviewPayload(
            fileName = request.fileName,
            encryptedSize = request.encryptedSize ?: 1L,
            bytes = bytes,
        )
    }
}

private val args = AttachmentPreviewRoute.Args(
    localCipherId = "local-cipher",
    remoteCipherId = "remote-cipher",
    attachmentId = "attachment",
    fileName = "preview.txt",
)
