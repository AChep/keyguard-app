package com.artemchep.keyguard.util.zip

import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.RawSink
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val ZIP_SIGNATURE_PREFIX = byteArrayOf(0x50, 0x4b)

private val LOCAL_FILE_HEADER_SIGNATURE = byteArrayOf(0x50, 0x4b, 0x03, 0x04)

private val END_OF_CENTRAL_DIRECTORY_SIGNATURE = byteArrayOf(0x50, 0x4b, 0x05, 0x06)

/** The extra field id of WinZip AE encryption. */
private const val AES_EXTRA_FIELD_ID = 0x9901

/** The WinZip AE strength of a 256-bit key. */
private const val AES_256_STRENGTH = 3

private const val LARGE_ENTRY_SIZE = 200 * 1024

class ZipServiceTest {
    @Test
    fun writesAPlainArchiveWithoutClosingTheSink() = runTest {
        val destination = RecordingSink()
        val sink = destination.buffered()

        createZipService().zip(
            outputStream = sink,
            config = ZipConfig(),
            entries = listOf(
                textEntry("hello.txt", "hello world"),
                ZipEntry(
                    name = "nested/dir/data.bin",
                    data = ZipEntry.Data.Out { entrySink ->
                        entrySink.write(largePayload(LARGE_ENTRY_SIZE))
                    },
                ),
            ),
        )

        val archive = destination.snapshot()
        assertTrue(archive.startsWith(ZIP_SIGNATURE_PREFIX), "archive starts with PK")
        assertTrue(
            archive.containsSequence(LOCAL_FILE_HEADER_SIGNATURE),
            "archive holds local file headers",
        )
        assertTrue(
            archive.containsSequence(END_OF_CENTRAL_DIRECTORY_SIGNATURE),
            "archive ends with a central directory",
        )
        assertTrue(
            archive.containsSequence("hello.txt".encodeToByteArray()),
            "archive names the first entry",
        )
        assertTrue(
            archive.containsSequence("nested/dir/data.bin".encodeToByteArray()),
            "archive names the second entry",
        )

        assertFalse(destination.closed, "the sink stays open")
        sink.writeByte(0x7f)
        sink.flush()
        assertContentEquals(
            byteArrayOf(0x7f),
            destination.snapshot().copyOfRange(archive.size, archive.size + 1),
        )
    }

    @Test
    fun encryptsEveryEntryOfAnEncryptedArchive() = runTest {
        val plaintexts = mapOf(
            "secret.bin" to ByteArray(64) { index -> (index * 7 + 11).toByte() },
            "other.bin" to ByteArray(64) { index -> (index * 5 + 3).toByte() },
        )
        val destination = RecordingSink()
        val sink = destination.buffered()

        createZipService().zip(
            outputStream = sink,
            config = ZipConfig(
                encryption = ZipConfig.Encryption("correct horse"),
            ),
            entries = plaintexts.map { (name, plaintext) -> bytesEntry(name, plaintext) },
        )

        val archive = destination.snapshot()
        assertEquals(
            plaintexts.mapValues { AES_256_STRENGTH },
            archive.aesStrengths(),
            "every entry carries the AES extra field",
        )
        plaintexts.forEach { (name, plaintext) ->
            assertFalse(
                archive.containsSequence(plaintext),
                "archive does not carry the plaintext of $name",
            )
        }
    }

    @Test
    fun writesAnEmptyArchiveWithoutEntries() = runTest {
        val destination = RecordingSink()
        val sink = destination.buffered()

        createZipService().zip(
            outputStream = sink,
            config = ZipConfig(),
            entries = emptyList(),
        )

        val archive = destination.snapshot()
        assertTrue(
            archive.containsSequence(END_OF_CENTRAL_DIRECTORY_SIGNATURE),
            "archive has a central directory",
        )
        assertFalse(
            archive.containsSequence(LOCAL_FILE_HEADER_SIGNATURE),
            "archive has no entries",
        )
    }
}

/** A plain [Buffer] cannot report a `close`; this sink does. */
private class RecordingSink : RawSink {
    private val buffer = Buffer()

    var closed: Boolean = false
        private set

    override fun write(source: Buffer, byteCount: Long) {
        check(!closed) { "The sink is closed" }
        buffer.write(source, byteCount)
    }

    override fun flush() {
        check(!closed) { "The sink is closed" }
    }

    override fun close() {
        closed = true
    }

    fun snapshot(): ByteArray = buffer.copy().readByteArray()
}

/**
 * The WinZip AE strength of every entry in the central directory, by name;
 * `null` for an entry without the AES extra field. The archive has no comment.
 */
private fun ByteArray.aesStrengths(): Map<String, Int?> {
    fun u8(at: Int) = this[at].toInt() and 0xff

    fun u16(at: Int) = u8(at) or (u8(at + 1) shl 8)

    fun u32(at: Int) = u16(at) or (u16(at + 2) shl 16)

    val end = size - 22
    var header = u32(end + 16)
    return (0 until u16(end + 10)).associate {
        val nameStart = header + 46
        val extraStart = nameStart + u16(header + 28)
        val extraEnd = extraStart + u16(header + 30)
        header = extraEnd + u16(header + 32)

        var field = extraStart
        while (field < extraEnd && u16(field) != AES_EXTRA_FIELD_ID) {
            field += 4 + u16(field + 2)
        }
        val strength = if (field < extraEnd) u8(field + 8) else null
        decodeToString(nameStart, extraStart) to strength
    }
}

private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
    size >= prefix.size && prefix.indices.all { index -> this[index] == prefix[index] }

private fun ByteArray.containsSequence(needle: ByteArray): Boolean = when {
    needle.isEmpty() -> true
    needle.size > size -> false
    else -> (0..size - needle.size).any { start ->
        needle.indices.all { index -> this[start + index] == needle[index] }
    }
}
