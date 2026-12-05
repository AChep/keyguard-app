package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.common.service.attachment.offline.impl.OFFLINE_COPY_ASSOCIATED_DATA
import com.artemchep.keyguard.common.service.attachment.offline.impl.OfflineAttachmentFileStoreImpl
import com.artemchep.keyguard.common.service.download.writeBytes
import com.artemchep.keyguard.common.service.download.writeSource
import com.artemchep.keyguard.common.service.download.writeVerifiedSource
import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import com.artemchep.keyguard.crypto.FileEncryptionCodecJvm
import com.artemchep.keyguard.crypto.SealedPieceException
import com.artemchep.keyguard.crypto.containsSubsequence
import com.artemchep.keyguard.nativecrypto.SealedPieces
import com.artemchep.keyguard.test.MemoryStagingSpoolFactory
import com.artemchep.keyguard.test.withTempDirectory
import com.artemchep.keyguard.util.io.artifact.isReservedTemporaryArtifactName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.RawSource
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.uuid.Uuid

@Suppress("TooManyFunctions")
class OfflineAttachmentFileStoreTest {
    @Test
    fun `a copy reads back with its key`() = withStore { store, _ ->
        val plaintext = Random.nextBytes(96 * 1024 + 7)

        val copy = store.writeTestCopy(ACCOUNT, plaintext)

        assertEquals(plaintext.size.toLong(), copy.plainSize)
        assertTrue(store.exists(ACCOUNT, copy.fileId))
        assertContentEquals(plaintext, store.readBack(ACCOUNT, copy.fileId, copy.key))
    }

    @Test
    fun `an empty copy reads back`() = withStore { store, root ->
        val copy = store.writeTestCopy(ACCOUNT, ByteArray(0))

        assertEquals(0L, copy.plainSize)
        val bytes = root.resolve(ACCOUNT).resolve("${copy.fileId}.bin").readBytes()
        assertEquals(SealedPieces.TAG_SIZE, bytes.size)
        assertContentEquals(ByteArray(0), store.readBack(ACCOUNT, copy.fileId, copy.key))
    }

    @Test
    fun `a copy does not read with another key`() = withStore { store, _ ->
        val copy = store.writeTestCopy(ACCOUNT, PLAINTEXT)
        val other = store.writeTestCopy(ACCOUNT, PLAINTEXT)

        assertFailsWith<SealedPieceException> {
            store.readBack(ACCOUNT, copy.fileId, other.key)
        }
    }

    @Test
    fun `a write leaves only the sealed pieces of the copy`() = withStore { store, root ->
        val plaintext = pattern(3 * SealedPieces.PIECE_SIZE + 17)

        val copy = store.writeTestCopy(ACCOUNT, plaintext)

        assertEquals(listOf(ACCOUNT), root.entryNames())
        val directory = root.resolve(ACCOUNT)
        assertEquals(listOf("${copy.fileId}.bin"), directory.entryNames())
        val bytes = directory.resolve("${copy.fileId}.bin").readBytes()
        assertEquals(SealedPieces.storedSize(plaintext.size.toLong()), bytes.size.toLong())
        assertEquals(plaintext.size.toLong(), SealedPieces.plainSize(bytes.size.toLong()))
        assertFalse(bytes.containsAnyPieceOf(plaintext))
        // Every piece opens in its place, so the file holds nothing else.
        val opened = Buffer()
        val count = SealedPieces.pieceCount(bytes.size.toLong())
        for (index in 0 until count) {
            val offset = SealedPieces.pieceOffset(index).toInt()
            val size = SealedPieces.storedPieceSize(bytes.size.toLong(), index)
            val piece = SealedPieces().open(
                key = copy.key,
                index = index,
                last = index == count - 1,
                associatedData = OFFLINE_COPY_ASSOCIATED_DATA,
                sealed = bytes.copyOfRange(offset, offset + size),
            )
            opened.write(assertNotNull(piece, "Piece $index"))
        }
        assertContentEquals(plaintext, opened.readByteArray())
    }

    @Test
    fun `during a write the directory holds only sealed pieces and temporaries`() = withStore { store, root ->
        val existing = store.writeTestCopy(ACCOUNT, OTHER_PLAINTEXT)
        val directory = root.resolve(ACCOUNT)
        // Larger than a chunk of the native write, so pieces reach the disk.
        val plaintext = pattern(8 * SealedPieces.PIECE_SIZE + 5)
        val observed = mutableListOf<Pair<String, ByteArray>>()
        val source = ChunkedRawSource(plaintext, chunkSize = 40_000) {
            directory.listDirectoryEntries().forEach { path ->
                observed += path.name to path.readBytes()
            }
        }.buffered()

        val copy = store.newCopy(ACCOUNT).use { copy ->
            withContext(Dispatchers.IO) { copy.writer.writeVerifiedSource(source) }
            TestCopy(copy.fileId, copy.key.copyOf(), checkNotNull(copy.writer.plainSize))
        }

        val temporaries = observed.filter { (name, _) -> name != "${existing.fileId}.bin" }
        assertTrue(temporaries.isNotEmpty())
        temporaries.forEach { (name, bytes) ->
            assertTrue(isReservedTemporaryArtifactName(name), name)
            assertFalse(bytes.containsAnyPieceOf(plaintext), name)
            // What reached the temporary file are sealed pieces, none the last.
            for (index in 0 until bytes.size / SealedPieces.STORED_PIECE_SIZE) {
                val offset = index * SealedPieces.STORED_PIECE_SIZE
                val piece = SealedPieces().open(
                    key = copy.key,
                    index = index.toLong(),
                    last = false,
                    associatedData = OFFLINE_COPY_ASSOCIATED_DATA,
                    sealed = bytes.copyOfRange(offset, offset + SealedPieces.STORED_PIECE_SIZE),
                )
                assertNotNull(piece, "$name, piece $index")
            }
        }
        // A sealed piece reached the temporary file while it was written.
        assertTrue(temporaries.any { (_, bytes) -> bytes.size >= SealedPieces.STORED_PIECE_SIZE })
        assertEquals(
            listOf("${existing.fileId}.bin", "${copy.fileId}.bin").sorted(),
            directory.entryNames(),
        )
        assertContentEquals(plaintext, store.readBack(ACCOUNT, copy.fileId, copy.key))
    }

    @Test
    fun `a failed write leaves no file`() = withStore { store, root ->
        val plaintext = FailingRawSource(pattern(2 * SealedPieces.PIECE_SIZE)).buffered()

        store.newCopy(ACCOUNT).use { copy ->
            assertFailsWith<IOException> {
                withContext(Dispatchers.IO) { copy.writer.writeVerifiedSource(plaintext) }
            }
            assertEquals(null, copy.writer.plainSize)
        }

        assertEquals(emptyList(), root.resolve(ACCOUNT).entryNames())
    }

    @Test
    fun `a Bitwarden ciphertext is decrypted into the sealed copy`() = withStore { store, root ->
        val plaintext = pattern(2 * SealedPieces.PIECE_SIZE + 3)
        val attachmentKey = Random.nextBytes(64)
        val ciphertext = BITWARDEN_CODEC.encrypt(plaintext, attachmentKey)

        val copy = store.newCopy(ACCOUNT).use { copy ->
            withContext(Dispatchers.IO) {
                Buffer().apply { write(ciphertext) }.use { source ->
                    copy.writer.writeSource(source, attachmentKey, BITWARDEN_CODEC, MemoryStagingSpoolFactory())
                }
            }
            TestCopy(copy.fileId, copy.key.copyOf(), checkNotNull(copy.writer.plainSize))
        }

        assertEquals(plaintext.size.toLong(), copy.plainSize)
        val bytes = root.resolve(ACCOUNT).resolve("${copy.fileId}.bin").readBytes()
        assertFalse(bytes.containsAnyPieceOf(plaintext))
        assertContentEquals(plaintext, store.readBack(ACCOUNT, copy.fileId, copy.key))
    }

    @Test
    fun `a Bitwarden ciphertext that does not verify leaves no file`() = withStore { store, root ->
        val attachmentKey = Random.nextBytes(64)
        val ciphertext = BITWARDEN_CODEC.encrypt(pattern(SealedPieces.PIECE_SIZE + 3), attachmentKey)
        ciphertext[ciphertext.size - 1] = (ciphertext.last().toInt() xor 1).toByte()

        store.newCopy(ACCOUNT).use { copy ->
            assertFails {
                withContext(Dispatchers.IO) {
                    Buffer().apply { write(ciphertext) }.use { source ->
                        copy.writer.writeSource(source, attachmentKey, BITWARDEN_CODEC, MemoryStagingSpoolFactory())
                    }
                }
            }
            assertEquals(null, copy.writer.plainSize)
        }

        assertEquals(emptyList(), root.resolve(ACCOUNT).entryNames())
    }

    @Test
    fun `a writer takes one write`() = withStore { store, _ ->
        store.newCopy(ACCOUNT).use { copy ->
            withContext(Dispatchers.IO) { copy.writer.writeBytes(PLAINTEXT) }

            assertFailsWith<IllegalStateException> {
                withContext(Dispatchers.IO) { copy.writer.writeBytes(OTHER_PLAINTEXT) }
            }
            assertContentEquals(PLAINTEXT, store.readBack(ACCOUNT, copy.fileId, copy.key))
        }
    }

    @Test
    fun `a closed writer takes no write`() = withStore { store, root ->
        val copy = store.newCopy(ACCOUNT)
        copy.close()

        assertFailsWith<IllegalStateException> {
            withContext(Dispatchers.IO) { copy.writer.writeBytes(PLAINTEXT) }
        }
        assertTrue(copy.key.all { it == 0.toByte() })
        assertEquals(emptyList(), root.resolve(ACCOUNT).entryNames())
    }

    @Test
    fun `copies get their own files and keys and stay readable until deleted`() = withStore { store, _ ->
        val first = store.writeTestCopy(ACCOUNT, PLAINTEXT)
        val second = store.writeTestCopy(ACCOUNT, OTHER_PLAINTEXT)

        assertNotEquals(first.fileId, second.fileId)
        assertFalse(first.key.contentEquals(second.key))
        assertContentEquals(PLAINTEXT, store.readBack(ACCOUNT, first.fileId, first.key))
        assertContentEquals(OTHER_PLAINTEXT, store.readBack(ACCOUNT, second.fileId, second.key))

        store.delete(ACCOUNT, first.fileId)

        assertFalse(store.exists(ACCOUNT, first.fileId))
        assertContentEquals(OTHER_PLAINTEXT, store.readBack(ACCOUNT, second.fileId, second.key))
    }

    @Test
    fun `ids that are not a single path component are rejected`() = withStore { store, root ->
        assertFailsWith<IllegalArgumentException> {
            store.newCopy("../escape")
        }
        assertFailsWith<IllegalArgumentException> {
            store.openPlaintext(ACCOUNT, "../escape", ByteArray(SealedPieces.KEY_SIZE))
        }
        assertFalse(root.exists())
    }

    @Test
    fun `sweep deletes unreferenced files and leftovers`() = withStore { store, root ->
        val referenced = store.writeTestCopy(ACCOUNT, PLAINTEXT)
        val orphan = store.writeTestCopy(ACCOUNT, OTHER_PLAINTEXT)
        val other = store.writeTestCopy(OTHER_ACCOUNT, PLAINTEXT)
        val directory = root.resolve(ACCOUNT)
        // The name a native atomic write gives its temporary.
        val leftover = directory
            .resolve(".kg-tmp-v1f-n-${Uuid.random()}.tmp")
            .apply { writeBytes(ARTIFACT) }
            .makeStale()
        val unknown = directory.resolve("keep-me.txt")
            .apply { writeBytes(ARTIFACT) }
            .makeStale()

        store.sweep(ACCOUNT, referencedFileIds = setOf(referenced.fileId), gracePeriod = Duration.ZERO)

        assertTrue(store.exists(ACCOUNT, referenced.fileId))
        assertFalse(store.exists(ACCOUNT, orphan.fileId))
        assertFalse(leftover.exists())
        assertTrue(unknown.exists())
        assertTrue(store.exists(OTHER_ACCOUNT, other.fileId))
    }

    @Test
    fun `sweep deletes the other files when one fails to delete`() = withStore { store, root ->
        val orphans = List(4) { store.writeTestCopy(ACCOUNT, PLAINTEXT) }
        val directory = root.resolve(ACCOUNT)
        // A directory with entries does not delete as a file does.
        val stuck = directory.resolve("${Uuid.random()}.bin")
        Files.createDirectories(stuck)
        stuck.resolve("entry").writeBytes(ARTIFACT)
        stuck.makeStale()
        val leftover = directory
            .resolve(".kg-tmp-v1f-n-${Uuid.random()}.tmp")
            .apply { writeBytes(ARTIFACT) }
            .makeStale()

        assertFailsWith<IOException> {
            store.sweep(ACCOUNT, referencedFileIds = emptySet(), gracePeriod = Duration.ZERO)
        }

        orphans.forEach { orphan ->
            assertFalse(store.exists(ACCOUNT, orphan.fileId))
        }
        assertFalse(leftover.exists())
        assertTrue(stuck.exists())
    }

    @Test
    fun `sweep keeps a file younger than the grace period`() = withStore { store, _ ->
        val copy = store.writeTestCopy(ACCOUNT, PLAINTEXT)

        store.sweep(ACCOUNT, referencedFileIds = emptySet())

        assertTrue(store.exists(ACCOUNT, copy.fileId))
    }

    @Test
    fun `sweep of an account without files does nothing`() = withStore { store, root ->
        store.sweep(ACCOUNT, referencedFileIds = emptySet(), gracePeriod = Duration.ZERO)

        assertFalse(root.exists())
    }

    @Test
    fun `purge deletes the directory of the account`() = withStore { store, root ->
        store.writeTestCopy(ACCOUNT, PLAINTEXT)
        val other = store.writeTestCopy(OTHER_ACCOUNT, PLAINTEXT)

        store.purge(ACCOUNT)

        assertFalse(root.resolve(ACCOUNT).exists())
        assertContentEquals(PLAINTEXT, store.readBack(OTHER_ACCOUNT, other.fileId, other.key))
        // Purging what is gone is not an error.
        store.purge(ACCOUNT)
    }

    @Test
    fun `purge deletes a link but not what it points to`() = withStore { store, root ->
        val outside = root.resolveSibling("outside").also { Files.createDirectories(it) }
        val outsideFile = outside.resolve("keep.bin").also { it.writeBytes(PLAINTEXT) }
        Files.createDirectories(root)
        Files.createSymbolicLink(root.resolve(ACCOUNT), outside)

        store.purge(ACCOUNT)

        assertFalse(Files.exists(root.resolve(ACCOUNT), LinkOption.NOFOLLOW_LINKS))
        assertTrue(outsideFile.exists())
    }

    @Test
    fun `every new copy prepares the directory first`() = withTempDirectory { directory ->
        val provider = OfflineTestDirProvider(directory)
        val store = store(provider)

        runTest {
            repeat(2) {
                store.writeTestCopy(ACCOUNT, PLAINTEXT)
            }
        }

        assertEquals(2, provider.prepareCount)
    }

    @Test
    fun `keys are random and 32 bytes long`() = withStore { store, _ ->
        val first = store.newCopy(ACCOUNT).use { it.key.copyOf() }
        val second = store.newCopy(ACCOUNT).use { it.key.copyOf() }

        assertEquals(SealedPieces.KEY_SIZE, first.size)
        assertFalse(first.contentEquals(second))
    }

    private suspend fun OfflineAttachmentFileStore.readBack(
        accountId: String,
        fileId: String,
        key: ByteArray,
    ): ByteArray = openPlaintext(accountId, fileId, key).use { source ->
        withContext(Dispatchers.IO) { source.readByteArray() }
    }

    private fun withStore(
        block: suspend (OfflineAttachmentFileStore, Path) -> Unit,
    ) = withTempDirectory { directory ->
        val provider = OfflineTestDirProvider(directory)
        runTest {
            block(store(provider), provider.rootPath)
        }
    }

    private fun store(
        provider: OfflineAttachmentDirProvider,
    ) = OfflineAttachmentFileStoreImpl(
        dirProvider = provider,
        cryptoGenerator = CryptoGeneratorJvm(),
    )
}

private const val ACCOUNT = "account-1"
private const val OTHER_ACCOUNT = "account-2"

private val PLAINTEXT = "offline attachment that must never reach the disk".encodeToByteArray()
private val OTHER_PLAINTEXT = "another offline attachment".encodeToByteArray()

private val ARTIFACT = "artifact".encodeToByteArray()

/** Decrypts the attachments a Bitwarden server sends. */
private val BITWARDEN_CODEC = FileEncryptionCodecJvm(CryptoGeneratorJvm())

/** Content that is easy to find on disk: no two pieces alike, and no piece random. */
private fun pattern(
    size: Int,
) = ByteArray(size) { index -> (index * 7 + index / 251).toByte() }

/** Whether the start of any piece of the [plaintext] is in these bytes. */
private fun ByteArray.containsAnyPieceOf(
    plaintext: ByteArray,
): Boolean = (plaintext.indices step SealedPieces.PIECE_SIZE).any { offset ->
    val end = minOf(offset + PROBE_SIZE, plaintext.size)
    containsSubsequence(plaintext.copyOfRange(offset, end))
}

private const val PROBE_SIZE = 32

/** Yields the [bytes], then fails as a broken download would. */
private class FailingRawSource(
    private val bytes: ByteArray,
) : RawSource {
    private var read = false

    override fun readAtMostTo(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        if (read) throw IOException("The source broke")
        read = true
        sink.write(bytes)
        return bytes.size.toLong()
    }

    override fun close() = Unit
}

/** Yields the [bytes] in chunks, and calls [onRead] before each read after the first. */
private class ChunkedRawSource(
    private val bytes: ByteArray,
    private val chunkSize: Int,
    private val onRead: () -> Unit,
) : RawSource {
    private var offset = 0

    override fun readAtMostTo(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        if (offset > 0) onRead()
        if (offset == bytes.size) return -1L
        val end = minOf(offset + chunkSize, offset + byteCount.toInt(), bytes.size)
        sink.write(bytes, offset, end)
        val count = end - offset
        offset = end
        return count.toLong()
    }

    override fun close() = Unit
}
