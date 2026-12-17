package com.artemchep.keyguard.provider.bitwarden.upload

import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.copy.DataDirectory
import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import com.artemchep.keyguard.crypto.FileEncryptionCodecJvm
import com.artemchep.keyguard.provider.bitwarden.upload.impl.PendingUploadCoordinatorImpl
import com.artemchep.keyguard.provider.nativeaccount.NativeCommandsHarness
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.test.withTempDirectory
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

class PortablePendingUploadTest {
    private val key = ByteArray(64) { it.toByte() }
    private val bytes = "selected file".encodeToByteArray()
    private val send = PendingUploadTarget.SendFile("account-1", "send-1")
    private val attachment = PendingUploadTarget.CipherAttachment("account-1", "cipher-1", "attachment-1")
    private val imported = PendingUploadTarget.NewCipherAttachment("account-1", "import-1")

    @Test
    fun installedJsonKeepsTheOriginalPathFieldAndReservation() {
        val old = """{"path":"/tmp/1.bin","plainSize":7,"encryptedSize":65,"remoteId":"remote-1"}"""
        val upload = Json.decodeFromString<PendingUploadFile>(old)
        assertEquals("/tmp/1.bin", upload.ref.absolutePath().value)
        assertEquals(old, Json.encodeToString(upload))
        assertEquals(upload.ref, upload.copy(remoteId = null).ref)
        val original = """{"path":"C:\\Users\\test\\file.bin","plainSize":7,"encryptedSize":65}"""
        assertEquals(original, Json.encodeToString(Json.decodeFromString<PendingUploadFile>(original)))
    }

    @Test
    fun pendingFilesSurviveMovingAndReopeningWithoutTheOriginalSource() = runTest {
        withTempDirectory { temp ->
            val root = temp.toRealPath()
            val before = root.resolve("old").createDirectory()
            val after = root.resolve("new Україна")
            val source = root.resolve("source.txt").also { it.writeBytes(bytes) }
            val first = portableCoordinator(before)
            val staged = listOf(send, attachment, imported).associateWith { target ->
                if (target == imported) {
                    first.stage(target, plaintext(), key)
                } else {
                    first.stage(target, source.toUri().toString(), key)
                }
            }
            Files.delete(source)
            first.markUploaded(staged.getValue(attachment))
            Files.move(before, after)
            val next = portableCoordinator(after)
            for ((target, upload) in staged) {
                val saved = Json.encodeToString(upload)
                assertFalse(saved.contains(before.toString()))
                val restored = Json.decodeFromString<PendingUploadFile>(saved)
                val name = "${target.namespace}/${target.accountId}/${target.fileId}.bin"
                assertEquals("kg-upload:v1/$name", restored.editorUri())
                assertFailsWith<IllegalArgumentException> { restored.ref.absolutePath() }
                val encrypted = after.resolve("vault/$name").readBytes()
                assertFalse(bytes.contentEquals(encrypted))
                val content = next.content(restored, target.scope)
                assertEquals(encrypted.size.toLong(), content.size)
                repeat(2) {
                    assertContentEquals(encrypted, content.openSource().use { it.readByteArray() })
                }
                assertContentEquals(bytes, next.readPlaintext(restored, key))
                assertEquals(target == attachment, next.isUploaded(restored))
                next.delete(restored)
                assertFalse(after.resolve("vault/$name").exists())
                assertFalse(next.isUploaded(restored))
            }
        }
    }

    @Test
    fun sweepAfterMoveProtectsReferencesAndAbortsOnUnknownScope() = runTest {
        withTempDirectory { temp ->
            val root = temp.toRealPath()
            val before = root.resolve("old").createDirectory()
            val first = portableCoordinator(before)
            val staged = first.stage(send, plaintext(), key)
            first.markUploaded(staged)
            val after = Files.move(before, root.resolve("new"))
            val next = portableCoordinator(after)
            val directory = after.resolve("vault/send_uploads/account-1")
            val orphan = directory.resolve("orphan.bin").also { it.writeBytes(bytes) }
            suspend fun sweep(ref: PendingUploadRef) {
                next.sweepOrphans(send.scope, setOf(ref), Instant.DISTANT_FUTURE)
            }
            assertFailsWith<IllegalArgumentException> { sweep(PendingUploadRef("kg-upload:v2/unknown")) }
            assertFailsWith<IllegalArgumentException> {
                sweep(PendingUploadRef("kg-upload:v1/send_uploads/account-2/send-1.bin"))
            }
            assertTrue(orphan.exists())
            sweep(staged.ref)
            assertFalse(orphan.exists())
            assertTrue(directory.resolve("send-1.bin").exists())
            assertTrue(next.isUploaded(staged))
            next.clearUploadMarker(staged)
            assertFalse(next.isUploaded(staged))
            assertTrue(directory.resolve("send-1.bin").exists())
        }
    }

    @Test
    fun invalidReferencesCannotReadOrRemoveAnExternalFile() = runTest {
        withTempDirectory { temp ->
            val root = temp.toRealPath()
            val external = root.resolve("external.bin").also { it.writeBytes(bytes) }
            val coordinator = portableCoordinator(root)
            val prefix = "kg-upload:v1/send_uploads/account-1/"
            for (encoded in listOf(
                external.toString(),
                prefix + "../external.bin",
                prefix + "C:external.bin",
                prefix + "bad\\name.bin",
                prefix + "CON.bin",
                "kg-upload:v1/other/account-1/a.bin",
            )) {
                val upload = PendingUploadFile(PendingUploadRef(encoded), 1, 1)
                assertFailsWith<IllegalArgumentException> { coordinator.delete(upload) }
                assertFailsWith<IllegalArgumentException> { coordinator.markUploaded(upload) }
                assertFailsWith<IllegalArgumentException> {
                    coordinator.content(upload, send.scope)
                }
            }
            assertContentEquals(bytes, external.readBytes())
        }
    }

    @Test
    fun linkedRootIsRejectedBeforeCreatingTheVault() = runTest {
        withTempDirectory { temp ->
            val root = temp.toRealPath().resolve("profile")
            val outside = root.resolveSibling("external").createDirectory()
            linkDirectory(root, outside)
            try {
                assertFailsWith<IllegalArgumentException> {
                    portableCoordinator(root).stage(send, plaintext(), key)
                }
                assertFalse(outside.resolve("vault").exists())
            } finally {
                Files.delete(root)
            }
        }
    }

    @Test
    fun linkedDirectoryCannotRedirectStagingCleanupOrRetries() = runTest {
        withTempDirectory { temp ->
            val root = temp.toRealPath()
            val coordinator = portableCoordinator(root)
            val staged = coordinator.stage(send, plaintext(), key)
            val content = coordinator.content(staged, send.scope)
            val directory = root.resolve("vault/send_uploads/account-1")
            val outside = Files.move(directory, directory.resolveSibling("external"))
            linkDirectory(directory, outside)
            try {
                assertFails { content.openSource().close() }
                assertFails { coordinator.delete(staged) }
                assertFails { coordinator.stage(send, plaintext(), key) }
                assertFails {
                    coordinator.sweepOrphans(send.scope, emptySet(), Instant.DISTANT_FUTURE)
                }
                assertTrue(outside.resolve("send-1.bin").exists())
            } finally {
                Files.delete(directory)
            }
        }
    }

    @Test
    fun linkedArtifactsCannotStandInForTheFileOrMarker() = runTest {
        withTempDirectory { temp ->
            val root = temp.toRealPath()
            val coordinator = portableCoordinator(root)
            val staged = coordinator.stage(send, plaintext(), key)
            val content = coordinator.content(staged, send.scope)
            val file = root.resolve("vault/send_uploads/account-1/send-1.bin")
            val outside = Files.move(file, root.resolve("external.bin"))
            try {
                Files.createSymbolicLink(file, outside)
            } catch (e: java.nio.file.FileSystemException) {
                if (file.fileSystem.separator != "\\") throw e
                return@withTempDirectory // Windows may require symlink privileges.
            }
            assertFailsWith<IllegalArgumentException> { content.openSource().close() }
            Files.delete(file)
            Files.createSymbolicLink(file.resolveSibling("send-1.bin.uploaded"), outside)
            assertFailsWith<IllegalArgumentException> { coordinator.markUploaded(staged) }
            assertEquals(staged.encryptedSize, Files.size(outside))
        }
    }

    @Test
    fun validatesScopeAndRechecksTheFileOnEveryAttempt() = runTest {
        withTempDirectory { temp ->
            val root = temp.toRealPath()
            val coordinator = portableCoordinator(root)
            val staged = coordinator.stage(send, plaintext(), key)
            assertFailsWith<IllegalArgumentException> {
                coordinator.content(staged, send.scope.copy(accountId = "other"))
            }
            assertFailsWith<IllegalArgumentException> {
                coordinator.content(staged, attachment.scope)
            }
            val content = coordinator.content(staged, send.scope)
            val file = root.resolve("vault/send_uploads/account-1/send-1.bin")
            file.writeBytes(bytes)
            assertFailsWith<IllegalArgumentException> { content.openSource().close() }
            Files.delete(file)
            assertFails { coordinator.content(staged, send.scope) }
        }
    }

    @Test
    fun nativeAccountFilesSurviveMovingAndAreNotUploadReferences() = runTest {
        withTempDirectory { temp ->
            val root = temp.toRealPath()
            val before = root.resolve("old").createDirectory()
            val harness = NativeCommandsHarness()
            val account = harness.account.accountId

            fun blobs(profile: Path) = NativeBlobStore(
                db = harness.manager,
                dirProvider = PendingUploadDirProviderDesktop(DataDirectory(profile)),
                crypto = testNativeCrypto,
            )
            val sealed = blobs(before).seal(account, plaintext())
            val after = Files.move(before, root.resolve("new"))
            val directory = after.resolve("vault/native_blobs/$account")
            assertTrue(directory.resolve(sealed.id.toString()).exists())
            val next = blobs(after)
            val opened = next.open(account, sealed.id, sealed.fileKey).buffered().use { it.readByteArray() }
            assertContentEquals(bytes, opened)
            val upload = PendingUploadFile(PendingUploadRef("kg-upload:v1/native_blobs/$account/a.bin"), 1, 1)
            assertFailsWith<IllegalArgumentException> { portableCoordinator(after).delete(upload) }
            assertTrue(next.deleteBlobDirectory(account))
            assertFalse(directory.exists())
        }
    }

    private fun plaintext() = Buffer().apply { write(bytes) }

    private fun linkDirectory(
        link: Path,
        target: Path,
    ) {
        if (link.fileSystem.separator != "\\") {
            Files.createSymbolicLink(link, target)
            return
        }
        // Junctions need no symlink privilege and can pass isDirectory(NOFOLLOW_LINKS).
        val process = ProcessBuilder(
            "cmd.exe",
            "/d",
            "/c",
            "mklink",
            "/J",
            link.fileName.toString(),
            target.fileName.toString(),
        )
            .directory(link.parent.toFile())
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        assertEquals(0, process.waitFor(), output)
    }
}

internal fun portableCoordinator(root: Path) = PendingUploadCoordinatorImpl(
    EncryptedFilePendingUploadServiceJvm(
        dirProvider = PendingUploadDirProviderDesktop(DataDirectory(root)),
        fileService = FileServiceImpl(),
        fileEncryptionCodec = FileEncryptionCodecJvm(CryptoGeneratorJvm()),
    ),
)
