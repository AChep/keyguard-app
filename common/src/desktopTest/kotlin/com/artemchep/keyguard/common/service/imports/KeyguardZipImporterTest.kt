package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.exception.NativeFileUnreadableException
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.provider.nativeaccount.withNativeImportTarget
import com.artemchep.keyguard.util.zip.ZipConfig
import com.artemchep.keyguard.util.zip.ZipEntry
import com.artemchep.keyguard.util.zip.createZipService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.Source
import kotlinx.io.readByteArray
import kotlinx.io.writeString
import kotlinx.io.readString

class KeyguardZipImporterTest {
    private val now = Instant.fromEpochSeconds(1_700_000_000)

    private val service = importTestService()

    @Test
    fun `an export imports with its attachments`() = runTest {
        val archive = zip(
            password = PASSWORD,
            entries = mapOf(
                "vault.json" to VAULT,
                "attachments/a1/note.txt" to "hello",
            ),
        )

        assertEquals(
            ImportResult.Failure(ImportError.PasswordRequired),
            parse(archive, password = null),
        )
        assertEquals(
            ImportResult.Failure(ImportError.WrongPassword),
            parse(archive, password = "wrong"),
        )

        val plan = assertIs<ImportResult.Success>(parse(archive, PASSWORD)).plan
        // Read through the Bitwarden JSON reader, but reported as Keyguard.
        assertEquals("Keyguard", plan.source.displayName)
        val item = plan.items.single()
        assertEquals("Doc", item.request.title)
        assertEquals(
            listOf(
                ImportPlan.Attachment(
                    ref = "attachments/a1/note.txt",
                    name = "note.txt",
                    size = 5,
                ),
            ),
            item.attachments,
        )
        // Listed by the vault but missing from the archive.
        assertEquals(1, plan.skips[ImportSkipReason.Attachment])

        val files = service.extractAttachments(
            format = ImportFormatId.KeyguardZip,
            input = BytesImportInput(archive),
            password = Password(PASSWORD),
            refs = item.attachments.map { it.ref }.toSet(),
        ) { _, source -> source.readString() }
        assertEquals(mapOf("attachments/a1/note.txt" to "hello"), files)
    }

    @Test
    fun `an encrypted export restores available attachments into a native account`() = runTest {
        val archive = zip(PASSWORD, mapOf("vault.json" to VAULT, "attachments/a1/note.txt" to "hello"))
        service.open(ImportFormatId.KeyguardZip, BytesImportInput(archive), Password(PASSWORD))
            .assertNativeFiles("note.txt" to "hello")
    }

    @Test
    fun `empty custom fields and a skipped OTP do not prevent a private vault import`() = runTest {
        val vault = """
            {"items": [
              {"id": "i1", "type": 1, "name": "Steam", "login": {"username": "alice", "totp": "steam://invalid!"}},
              {"id": "i2", "type": 2, "name": "Doc",
               "fields": [
                 {"name": "Text", "type": 0, "value": null},
                 {"name": "Hidden", "type": 1},
                 {"name": "Enabled", "type": 2, "value": "TRUE"},
                 {"name": "Other", "type": 2, "value": "yes"}
               ],
               "attachments": [{"id": "a1", "fileName": "note.txt", "size": 5}]}
            ]}
        """.trimIndent()
        val archive = zip(PASSWORD, mapOf("vault.json" to vault, "attachments/a1/note.txt" to "hello"))
        val source = service.open(ImportFormatId.KeyguardZip, BytesImportInput(archive), Password(PASSWORD))
        withNativeImportTarget { target ->
            try {
                val plan = assertIs<ImportResult.Success>(source.parse(null, now)).plan
                assertEquals(1, plan.skips[ImportSkipReason.Otp])
                assertEquals(2, target.write(plan, source).itemCount)
            } finally {
                source.close()
            }
            val items = target.items().associateBy { it.name }
            val login = items.getValue("Steam").login
            assertEquals("alice", login?.username)
            assertNull(login?.totp)
            val fields = items.getValue("Doc").fields
            assertEquals(listOf("Text", "Hidden", "Enabled", "Other"), fields.map { it.name })
            assertEquals(listOf("", "", "true", "yes"), fields.map { it.value })
            assertEquals(BitwardenCipher.Field.Type.Hidden, fields[1].type)
            assertEquals(BitwardenCipher.Field.Type.Boolean, fields[2].type)
            assertEquals(BitwardenCipher.Field.Type.Text, fields[3].type)
            assertEquals("hello", target.read(items.getValue("Doc").attachments.single()).decodeToString())
        }
    }

    @Test
    fun `an attachment gone from the archive since the review fails the extract`() = runTest {
        // The file the review planned from no longer holds the attachment.
        val archive = zip(
            password = PASSWORD,
            entries = mapOf("vault.json" to VAULT),
        )

        assertFailsWith<IllegalStateException> {
            service.extractAttachments(
                format = ImportFormatId.KeyguardZip,
                input = BytesImportInput(archive),
                password = Password(PASSWORD),
                refs = setOf("attachments/a1/note.txt"),
            ) { _, source -> source.readString() }
        }
    }

    @Test
    fun `a missing ZIP file identifies the owning item without exposing its path`() = runTest {
        val original = zip(PASSWORD, mapOf("vault.json" to VAULT, "attachments/a1/note.txt" to "hello"))
        val plan = assertIs<ImportResult.Success>(parse(original, PASSWORD)).plan
        val doc = plan.items.single()
        val changed = zip(PASSWORD, mapOf("vault.json" to VAULT))
        val source = service.open(ImportFormatId.KeyguardZip, BytesImportInput(changed), Password(PASSWORD))
        withNativeImportTarget { target ->
            try {
                val failure = assertFailsWith<NativeFileUnreadableException> {
                    target.write(plan.copy(items = listOf(doc.copy(attachments = emptyList()), doc)), source)
                }
                assertNull(failure.cause)
                assertEquals(listOf(1), target.failedItems)
                target.assertEmpty()
            } finally {
                source.close()
            }
        }
    }

    @Test
    fun `an archive without a vault fails the import`() = runTest {
        val archive = zip(
            password = PASSWORD,
            entries = mapOf("other.txt" to "x"),
        )
        assertEquals(
            ImportResult.Failure(ImportError.Parse),
            parse(archive, PASSWORD),
        )
    }

    private suspend fun parse(
        archive: ByteArray,
        password: String?,
    ) = service.parse(
        format = ImportFormatId.KeyguardZip,
        input = BytesImportInput(archive),
        password = password?.let(::Password),
        now = now,
    )

    private suspend fun zip(
        password: String,
        entries: Map<String, String>,
    ): ByteArray {
        val buffer = Buffer()
        createZipService().zip(
            outputStream = buffer,
            config = ZipConfig(
                encryption = ZipConfig.Encryption(password),
            ),
            entries = entries.map { (name, text) ->
                ZipEntry(
                    name = name,
                    data = ZipEntry.Data.In {
                        Buffer().apply { writeString(text) } as Source
                    },
                )
            },
        )
        return buffer.readByteArray()
    }
}

private const val PASSWORD = "archive password"

private val VAULT = """
    {
      "encrypted": false,
      "items": [{
        "id": "i1", "type": 2, "name": "Doc", "secureNote": {"type": 0},
        "attachments": [
          {"id": "a1", "fileName": "note.txt", "size": 5},
          {"id": "missing", "fileName": "gone.txt", "size": 1}
        ]
      }]
    }
""".trimIndent()
