package com.artemchep.keyguard.util.io

import com.artemchep.keyguard.util.io.atomic.AtomicFilePermissions
import com.artemchep.keyguard.util.io.atomic.AtomicPublicationPolicy
import com.artemchep.keyguard.util.io.atomic.AtomicWriteOptions
import com.artemchep.keyguard.util.io.atomic.ExistingParentLinkPolicy
import com.artemchep.keyguard.util.io.atomic.ParentDirectoryPolicy
import com.artemchep.keyguard.util.io.atomic.ReplacementAccessPolicy
import com.artemchep.keyguard.util.io.atomic.SyncLevel
import com.artemchep.keyguard.util.io.atomic.SynchronizationPolicy
import java.io.FileNotFoundException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

// Backticked test names describe behavior more clearly than production-style identifiers.
@Suppress("FunctionNaming")
class LocalPathIoTest {
    @Test
    fun `readTextIfExists propagates permission errors`() {
        val root = createTempDirectory("local-path-io-unreadable")
        val file = root.resolve("preferences.json")
        try {
            if (!Files.getFileStore(root).supportsFileAttributeView("posix")) return
            Files.write(file, "saved".toByteArray())
            Files.setPosixFilePermissions(file, emptySet())
            try {
                assertFailsWith<AccessDeniedException> { file.toLocalPath().readTextIfExists() }
            } finally {
                Files.setPosixFilePermissions(file, setOf(PosixFilePermission.OWNER_READ))
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `writeText and readText round trip utf8 text`() {
        val root = createTempDirectory("local-path-io-text")
        val file = root.resolve("payload.txt").toLocalPath()
        val data = "payload Привіт"

        file.writeText(data, options = localPathTestOptions)

        assertEquals(data, file.readText())
    }

    @Test
    fun `writeBytes and readBytes round trip bytes`() {
        val root = createTempDirectory("local-path-io-bytes")
        val file = root.resolve("payload.bin").toLocalPath()
        val data = byteArrayOf(0x00, 0x01, 0x7F, 0x40, 0x7E)

        file.writeBytes(data, options = localPathTestOptions)

        assertContentEquals(data, file.readBytes())
    }

    @Test
    fun `delete removes a file and tolerates a missing one`() {
        val root = createTempDirectory("local-path-io-delete")
        val file = root.resolve("payload.bin").toLocalPath()
        file.writeBytes(byteArrayOf(1), options = localPathTestOptions)

        file.delete()
        assertFailsWith<FileNotFoundException> { file.readBytes() }

        // A second delete of the now-missing path is not an error...
        file.delete()
        // ...unless the caller explicitly requires existence.
        assertFailsWith<kotlinx.io.files.FileNotFoundException> {
            file.delete(mustExist = true)
        }
    }
}

private val localPathTestOptions = AtomicWriteOptions(
    publication = AtomicPublicationPolicy.Replace(
        access = ReplacementAccessPolicy.UseRequestedPermissions(
            permissions = AtomicFilePermissions.ProcessDefault,
        ),
    ),
    parentDirectories = ParentDirectoryPolicy.RequireExisting,
    existingParentLinks = ExistingParentLinkPolicy.FollowAndPin,
    synchronization = SynchronizationPolicy.Required(
        SyncLevel.FileSynchronized,
    ),
)
