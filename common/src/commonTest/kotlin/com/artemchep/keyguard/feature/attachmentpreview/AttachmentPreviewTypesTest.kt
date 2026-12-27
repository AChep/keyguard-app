package com.artemchep.keyguard.feature.attachmentpreview

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.AttachmentPreviewKind
import com.artemchep.keyguard.common.model.AttachmentPreviewLimits
import com.artemchep.keyguard.common.model.AttachmentPreviewPolicy
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.attachmentPreviewKindByFileName
import com.artemchep.keyguard.common.model.isAttachmentPreviewSupported
import com.artemchep.keyguard.common.model.isMarkdownAttachmentPreview
import com.artemchep.keyguard.common.usecase.impl.CanPreviewAttachmentImpl
import com.artemchep.keyguard.feature.navigation.Route
import dev.snipme.highlights.model.SyntaxLanguage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class AttachmentPreviewTypesTest {
    @Test
    fun `text extensions are previewable`() {
        assertEquals(AttachmentPreviewKind.Text, attachmentPreviewKindByFileName("notes.txt"))
        assertEquals(AttachmentPreviewKind.Text, attachmentPreviewKindByFileName("config.properties"))
        assertEquals(AttachmentPreviewKind.Text, attachmentPreviewKindByFileName("src/Main.kt"))
        assertEquals(AttachmentPreviewKind.Text, attachmentPreviewKindByFileName("script.sh"))
        assertEquals(AttachmentPreviewKind.Text, attachmentPreviewKindByFileName(".env.local"))
        assertEquals(AttachmentPreviewKind.Text, attachmentPreviewKindByFileName("config.toml"))
        assertEquals(AttachmentPreviewKind.Text, attachmentPreviewKindByFileName("Dockerfile"))
        assertEquals(AttachmentPreviewKind.Text, attachmentPreviewKindByFileName("README"))
        assertEquals(AttachmentPreviewKind.Text, attachmentPreviewKindByFileName("LICENSE"))
    }

    @Test
    fun `less common image and markdown extensions are previewable`() {
        assertEquals(AttachmentPreviewKind.Image, attachmentPreviewKindByFileName("archive/image.webp"))
        assertEquals(AttachmentPreviewKind.Markdown, attachmentPreviewKindByFileName("notes.markdown"))
    }

    @Test
    fun `gpg key extensions are previewable case insensitively`() {
        assertEquals(AttachmentPreviewKind.GpgKey, attachmentPreviewKindByFileName("public.asc"))
        assertEquals(AttachmentPreviewKind.GpgKey, attachmentPreviewKindByFileName("KEY.GPG"))
        assertEquals(AttachmentPreviewKind.GpgKey, attachmentPreviewKindByFileName("dir/secret.pgp"))
        assertEquals(AttachmentPreviewKind.Text, attachmentPreviewKindByFileName("private.key"))
        assertNull(attachmentPreviewSyntaxLanguageByFileName("public.asc"))
    }

    @Test
    fun `gzip files are previewable as the file they wrap`() {
        assertEquals(AttachmentPreviewKind.Text, attachmentPreviewKindByFileName("app.log.gz"))
        assertEquals(AttachmentPreviewKind.Text, attachmentPreviewKindByFileName("logs/data.json.GZ"))
        assertEquals(AttachmentPreviewKind.Text, attachmentPreviewKindByFileName("README.gz"))
        assertEquals(AttachmentPreviewKind.Table, attachmentPreviewKindByFileName("data.TSV.gz"))
        assertEquals(AttachmentPreviewKind.Markdown, attachmentPreviewKindByFileName("notes.md.gz"))
        assertEquals(AttachmentPreviewKind.Image, attachmentPreviewKindByFileName("photo.png.gz"))
        assertEquals(AttachmentPreviewKind.Archive, attachmentPreviewKindByFileName("archive.zip.gz"))
        assertEquals(true, isAttachmentPreviewSupported("app.log.gz"))
        assertEquals(true, isMarkdownAttachmentPreview("notes.md.gz"))
        assertEquals(SyntaxLanguage.KOTLIN, attachmentPreviewSyntaxLanguageByFileName("src/Main.kt.gz"))
    }

    @Test
    fun `gzip files are not previewable when the file they wrap is not`() {
        assertNull(attachmentPreviewKindByFileName("backup.tar.gz"))
        assertNull(attachmentPreviewKindByFileName("backup.tgz"))
        assertNull(attachmentPreviewKindByFileName("unknown.gz"))
        assertNull(attachmentPreviewKindByFileName("app.log.gz.gz"))
        assertNull(attachmentPreviewKindByFileName(".gz"))
    }

    @Test
    fun `syntax language falls back for config and plain text files`() {
        assertEquals(SyntaxLanguage.DEFAULT, attachmentPreviewSyntaxLanguageByFileName("data.json"))
        assertEquals(SyntaxLanguage.DEFAULT, attachmentPreviewSyntaxLanguageByFileName("config.toml"))
        assertEquals(SyntaxLanguage.DEFAULT, attachmentPreviewSyntaxLanguageByFileName("data.csv"))
        assertEquals(SyntaxLanguage.DEFAULT, attachmentPreviewSyntaxLanguageByFileName("Dockerfile"))
        assertEquals(SyntaxLanguage.DEFAULT, attachmentPreviewSyntaxLanguageByFileName("README"))
        assertEquals(SyntaxLanguage.DEFAULT, attachmentPreviewSyntaxLanguageByFileName(".env.local"))
        assertNull(attachmentPreviewSyntaxLanguageByFileName("archive.zip"))
        assertNull(attachmentPreviewSyntaxLanguageByFileName("cert.pem"))
    }

    @Test
    fun `preview text index exposes logical lines`() {
        assertEquals(
            listOf("first", "second"),
            "first\nsecond".previewLines(),
        )
        assertEquals(
            listOf("first", ""),
            "first\n".previewLines(),
        )
        assertEquals(
            listOf(""),
            "".previewLines(),
        )
        assertEquals(
            listOf("first", "second", "third"),
            "first\r\nsecond\nthird".previewLines(),
        )
    }

    @Test
    fun `preview text index exposes max line length`() {
        assertEquals(6, "first\nsecond".previewMaxLineLength())
        assertEquals(5, "first\n".previewMaxLineLength())
        assertEquals(0, "".previewMaxLineLength())
        assertEquals(5, "first\r\n\nthird".previewMaxLineLength())
    }

    @Test
    fun `route is created for a remote previewable attachment`() {
        val route = assertIs<AttachmentPreviewRoute>(
            createAttachmentPreviewRouteOrNull(
                localCipherId = "local-cipher",
                remoteCipherId = "remote-cipher",
                attachment = remoteAttachment(fileName = "diagram.png", size = 7L),
                canPreviewAttachment = CanPreviewAttachmentImpl(),
                attachmentPreviewRouteFactory = AttachmentPreviewRouteFactoryDefault,
            ),
        )
        assertEquals(
            AttachmentPreviewRoute.Args(
                localCipherId = "local-cipher",
                remoteCipherId = "remote-cipher",
                attachmentId = "attachment",
                fileName = "diagram.png",
                encryptedSize = 7L,
            ),
            route.args,
        )
    }

    @Test
    fun `route is created by supplied factory`() {
        val attachment = remoteAttachment(fileName = "diagram.png")
        val factory = TestAttachmentPreviewRouteFactory()

        val route = assertIs<TestAttachmentPreviewRoute>(
            createAttachmentPreviewRouteOrNull(
                localCipherId = "local-cipher",
                remoteCipherId = "remote-cipher",
                attachment = attachment,
                canPreviewAttachment = CanPreviewAttachmentImpl(),
                attachmentPreviewRouteFactory = factory,
            ),
        )

        assertEquals(factory.args, route.args)
        assertEquals("attachment", route.args.attachmentId)
        assertEquals("diagram.png", route.args.fileName)
    }

    @Test
    fun `route is not created for local unsupported or too large attachments`() {
        assertNull(
            createAttachmentPreviewRouteOrNull(
                localCipherId = "local-cipher",
                remoteCipherId = "remote-cipher",
                attachment = DSecret.Attachment.Local(
                    id = "attachment",
                    url = "file:///tmp/file.txt",
                    fileName = "file.txt",
                ),
                canPreviewAttachment = CanPreviewAttachmentImpl(),
                attachmentPreviewRouteFactory = AttachmentPreviewRouteFactoryDefault,
            ),
        )
        assertNull(
            createAttachmentPreviewRouteOrNull(
                localCipherId = "local-cipher",
                remoteCipherId = "remote-cipher",
                attachment = remoteAttachment(fileName = "archive.7z"),
                canPreviewAttachment = CanPreviewAttachmentImpl(),
                attachmentPreviewRouteFactory = AttachmentPreviewRouteFactoryDefault,
            ),
        )
        assertNull(
            createAttachmentPreviewRouteOrNull(
                localCipherId = "local-cipher",
                remoteCipherId = "remote-cipher",
                attachment = remoteAttachment(
                    fileName = "notes.txt",
                    size = AttachmentPreviewLimits.MAX_ENCRYPTED_BYTES + 1,
                ),
                canPreviewAttachment = CanPreviewAttachmentImpl(),
                attachmentPreviewRouteFactory = AttachmentPreviewRouteFactoryDefault,
            ),
        )
    }

    @Test
    fun `policy classifies preview availability`() {
        val desktopPolicy = CanPreviewAttachmentImpl()
        val androidPolicy = CanPreviewAttachmentImpl()
        val iosPolicy = CanPreviewAttachmentImpl()

        assertEquals(
            AttachmentPreviewPolicy.Previewable,
            desktopPolicy(
                fileName = "notes.txt",
                encryptedSize = AttachmentPreviewLimits.MAX_ENCRYPTED_BYTES,
            ),
        )
        assertEquals(
            AttachmentPreviewPolicy.Previewable,
            androidPolicy(
                fileName = "photo.png",
                encryptedSize = 1L,
            ),
        )
        assertEquals(
            AttachmentPreviewPolicy.Previewable,
            iosPolicy(
                fileName = "notes.txt",
                encryptedSize = 1L,
            ),
        )
        assertEquals(
            AttachmentPreviewPolicy.Previewable,
            desktopPolicy(
                fileName = "app.log.gz",
                encryptedSize = 1L,
            ),
        )
        assertEquals(
            AttachmentPreviewPolicy.UnsupportedType,
            desktopPolicy(
                fileName = "archive.7z",
                encryptedSize = 1L,
            ),
        )
        assertEquals(
            AttachmentPreviewPolicy.UnsupportedType,
            desktopPolicy(
                fileName = "backup.tar.gz",
                encryptedSize = 1L,
            ),
        )

        val tooLarge = assertIs<AttachmentPreviewPolicy.TooLarge>(
            desktopPolicy(
                fileName = "notes.txt",
                encryptedSize = AttachmentPreviewLimits.MAX_ENCRYPTED_BYTES + 1,
            ),
        )
        assertEquals(AttachmentPreviewLimits.MAX_ENCRYPTED_BYTES + 1, tooLarge.actualBytes)
    }

    private fun remoteAttachment(
        fileName: String,
        size: Long = 1L,
    ) = DSecret.Attachment.Remote(
        id = "attachment",
        url = "https://example.com/attachment",
        remoteCipherId = "remote-cipher",
        fileName = fileName,
        keyBase64 = null,
        size = size,
    )

    private fun String.previewLines(): List<String> {
        val lineIndex = AttachmentPreviewLineIndex.of(this)
        return List(lineIndex.size) { index ->
            lineIndex.lineAt(this, index)
        }
    }

    private fun String.previewMaxLineLength(): Int {
        val lineIndex = AttachmentPreviewLineIndex.of(this)
        return lineIndex.maxLineLength
    }
}

private class TestAttachmentPreviewRouteFactory : AttachmentPreviewRouteFactory {
    lateinit var args: AttachmentPreviewRoute.Args

    override fun create(
        args: AttachmentPreviewRoute.Args,
    ): Route {
        this.args = args
        return TestAttachmentPreviewRoute(args)
    }
}

private data class TestAttachmentPreviewRoute(
    val args: AttachmentPreviewRoute.Args,
) : Route {
    @Composable
    override fun Content() {
        // Do nothing.
    }
}
