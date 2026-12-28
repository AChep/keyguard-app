package com.artemchep.keyguard.crypto

import com.artemchep.keyguard.common.service.crypto.CipherEncryptor
import com.artemchep.keyguard.common.service.crypto.decryptToPath
import com.artemchep.keyguard.common.service.crypto.encryptToPath
import com.artemchep.keyguard.platform.LocalPath
import com.artemchep.keyguard.util.io.atomic.AtomicFileDestination
import com.artemchep.keyguard.util.io.atomic.AtomicPathComponent
import com.artemchep.keyguard.util.io.atomic.AtomicRelativePath
import com.artemchep.keyguard.util.io.atomic.SyncLevel
import com.artemchep.keyguard.util.io.atomic.SynchronizationPolicy
import com.artemchep.keyguard.util.io.resolve
import com.artemchep.keyguard.util.io.toKotlinxIoPath
import kotlinx.io.Buffer
import kotlinx.io.buffered
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class FileEncryptionCodecIosTest {
    private val codec = FileEncryptionCodecApple(
        cryptoGenerator = CryptoGeneratorApple(),
    )

    @Test
    fun `streaming decode writes large payload`() {
        val data = ByteArray(100_000) { index ->
            (index % 251).toByte()
        }
        val key = ByteArray(64) { index ->
            index.toByte()
        }
        val encryptedBytes = codec.encrypt(
            data = data,
            key = key,
        )

        assertContentEquals(data, decode(encryptedBytes, key))
    }

    @Test
    fun `streaming decode supports empty payload`() {
        val data = ByteArray(0)
        val key = ByteArray(64) { index ->
            index.toByte()
        }
        val encryptedBytes = codec.encrypt(
            data = data,
            key = key,
        )

        assertContentEquals(data, decode(encryptedBytes, key))
    }

    @Test
    fun `streaming encode writes a native frame on iOS`() {
        val data = ByteArray(100_000) { index ->
            (index % 251).toByte()
        }
        val key = ByteArray(64) { index ->
            index.toByte()
        }
        val output = tempFile()

        try {
            val result = codec.encryptToPath(
                input = Buffer().apply { write(data) },
                output = output.atomicDestination(),
                key = key,
                synchronization = SynchronizationPolicy.Required(
                    SyncLevel.FileSynchronized,
                ),
            )
            val encryptedBytes = output.readBytes()

            assertEquals(data.size.toLong(), result.value.plainSize)
            assertEquals(encryptedBytes.size.toLong(), result.value.encryptedSize)
            assertEquals(CipherEncryptor.Type.AesCbc256_HmacSha256_B64.byte, encryptedBytes.first())
            assertContentEquals(data, codec.decrypt(encryptedBytes, key))
        } finally {
            output.deleteIfExists()
        }
    }

    private fun decode(
        encryptedBytes: ByteArray,
        key: ByteArray,
    ): ByteArray {
        val output = tempFile()
        try {
            val source = Buffer().apply {
                write(encryptedBytes)
            }
            codec.decryptToPath(
                input = source,
                output = output.atomicDestination(),
                key = key,
                synchronization = SynchronizationPolicy.Required(
                    SyncLevel.FileSynchronized,
                ),
            )
            return output.readBytes()
        } finally {
            output.deleteIfExists()
        }
    }
}

private fun tempFile(): LocalPath {
    val dir = LocalPath(NSTemporaryDirectory())
        .resolve("keyguard-ios-tests")
    SystemFileSystem.createDirectories(dir.toKotlinxIoPath())
    return dir.resolve("${NSUUID().UUIDString}.bin")
}

private fun LocalPath.readBytes(): ByteArray =
    SystemFileSystem.source(toKotlinxIoPath())
        .buffered()
        .use { source ->
            source.readByteArray()
        }

private fun LocalPath.atomicDestination(): AtomicFileDestination =
    AtomicFileDestination(
        root = LocalPath(value.substringBeforeLast('/')),
        relativePath = AtomicRelativePath.fromComponents(
            AtomicPathComponent.parse(value.substringAfterLast('/')),
        ),
    )

private fun LocalPath.deleteIfExists() {
    val path = toKotlinxIoPath()
    if (SystemFileSystem.exists(path)) {
        SystemFileSystem.delete(path)
    }
}
