package com.artemchep.keyguard.util.zip

import kotlinx.coroutines.test.runTest
import kotlinx.io.readString
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import net.lingala.zip4j.io.outputstream.ZipOutputStream as Zip4jOutputStream
import java.util.zip.ZipEntry as JdkZipEntry
import java.util.zip.ZipOutputStream as JdkZipOutputStream

/** The JDK's own reader lists what the writer produces. */
class ZipReaderJvmTest {
    @Test
    fun normalizesCorruptionWhenSkippingEntries() {
        for (bytes in corruptReaderArchives()) {
            assertFailsWith<ZipException> {
                ZipReader(bytes.source()).use { reader ->
                    while (reader.nextEntry() != null) {
                        // zip4j drains and validates the unread entry when advancing.
                    }
                }
            }
        }
    }

    @Test
    fun rejectsZipCryptoEvenWithTheCorrectPassword() {
        val archive = archiveWithEncryptionMethods(listOf(EncryptionMethod.ZIP_STANDARD))
        ZipReader(archive.source(), "password").use { reader ->
            assertFailsWith<ZipEncryptionRequiredException> { reader.nextEntry() }
        }
    }

    @Test
    fun mixedArchivesCannotSkipAnUnencryptedEntry() {
        for (encryptedFirst in listOf(false, true)) {
            val methods = if (encryptedFirst) {
                listOf(EncryptionMethod.AES, EncryptionMethod.NONE)
            } else {
                listOf(EncryptionMethod.NONE, EncryptionMethod.AES)
            }
            val archive = archiveWithEncryptionMethods(methods)
            ZipReader(archive.source(), "password").use { reader ->
                if (encryptedFirst) {
                    assertEquals("{}", reader.nextEntry()?.source?.readString())
                }
                repeat(2) {
                    assertFailsWith<ZipEncryptionRequiredException> { reader.nextEntry() }
                }
            }
        }
    }

    @Test
    fun readsANameWithoutTheUtf8FlagAsUtf8WhenItIsValidUtf8() {
        // As the `zip` of macOS writes names: UTF-8 bytes, no UTF-8 flag.
        val utf8 = "Persönlich/Bücherei.gpg"
        // Not valid UTF-8: CP437, as the ZIP format says.
        val cp437 = byteArrayOf(0x94.toByte()) + ".txt".encodeToByteArray()
        val archive = archiveWithRawNames(listOf(utf8.encodeToByteArray(), cp437), utf8Flag = false)
        ZipReader(archive.source()).use { reader ->
            assertEquals(utf8, reader.nextEntry()?.name)
            assertEquals("ö.txt", reader.nextEntry()?.name)
        }
    }

    @Test
    fun readsANameWithTheUtf8FlagAsUtf8EvenWhenItIsNotValidUtf8() {
        val utf8 = "Persönlich/Bücherei.gpg"
        val invalid = byteArrayOf(0x94.toByte()) + ".txt".encodeToByteArray()
        val archive = archiveWithRawNames(listOf(utf8.encodeToByteArray(), invalid), utf8Flag = true)
        ZipReader(archive.source()).use { reader ->
            assertEquals(utf8, reader.nextEntry()?.name)
            assertEquals("�.txt", reader.nextEntry()?.name)
        }
    }

    @Test
    fun readsAnAesArchiveWithANonAsciiPasswordAndName() = runTest {
        val name = "Persönlich/Bücherei.json"
        val archive = archive(NON_ASCII_PASSWORD, listOf(textEntry(name, "{}")))
        // The writer flags its names as UTF-8: bit 11 of the local header's flags.
        assertTrue(archive[7].toInt() and 0x08 != 0)
        ZipReader(archive.source(), NON_ASCII_PASSWORD).use { reader ->
            val entry = assertNotNull(reader.nextEntry())
            assertEquals(name, entry.name)
            assertEquals("{}", entry.source.readString())
        }
    }

    @Test
    fun derivesTheZipCryptoKeyFromANonAsciiPassword() {
        val archive = archiveWithEncryptionMethods(listOf(EncryptionMethod.ZIP_STANDARD), NON_ASCII_PASSWORD)
        ZipReader(archive.source(), NON_ASCII_PASSWORD).use { reader ->
            // A wrong key fails the header check first, as a password error.
            assertFailsWith<ZipEncryptionRequiredException> { reader.nextEntry() }
        }
    }

    @Test
    fun writesAPlainArchiveTheJdkCanList() = runTest {
        val archive = archive(
            password = null,
            entries = listOf(
                textEntry("a.txt", "a"),
                textEntry("nested/b.txt", "b"),
            ),
        )

        val names = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(archive)).use { zipStream ->
            while (true) {
                val entry = zipStream.nextEntry ?: break
                names += entry.name
            }
        }
        assertEquals(listOf("a.txt", "nested/b.txt"), names)
    }
}

private const val NON_ASCII_PASSWORD = "пароль-Größe-🔑"

/**
 * An archive whose entry names are the given bytes: Latin-1 writes every
 * character as the byte of the same value, and no UTF-8 flag. [utf8Flag]
 * then sets the flag in the local headers, which a streaming reader reads.
 */
private fun archiveWithRawNames(names: List<ByteArray>, utf8Flag: Boolean): ByteArray {
    val output = ByteArrayOutputStream()
    val localHeaders = mutableListOf<Int>()
    JdkZipOutputStream(output, Charsets.ISO_8859_1).use { zip ->
        names.forEach { name ->
            localHeaders += output.size()
            zip.putNextEntry(JdkZipEntry(String(name, Charsets.ISO_8859_1)))
            zip.write(1)
            zip.closeEntry()
        }
    }
    return output.toByteArray().apply {
        if (utf8Flag) {
            // Bit 11 of the general purpose flags, at offset 6.
            localHeaders.forEach { this[it + 7] = (this[it + 7].toInt() or 0x08).toByte() }
        }
    }
}

private fun archiveWithEncryptionMethods(
    methods: List<EncryptionMethod>,
    password: String = "password",
): ByteArray {
    val output = ByteArrayOutputStream()
    Zip4jOutputStream(output, password.toCharArray()).use { stream ->
        methods.forEachIndexed { index, method ->
            stream.putNextEntry(ZipParameters().apply {
                fileNameInZip = "$index.json"
                isEncryptFiles = method != EncryptionMethod.NONE
                encryptionMethod = method
            })
            stream.write("{}".encodeToByteArray())
            stream.closeEntry()
        }
    }
    return output.toByteArray()
}
