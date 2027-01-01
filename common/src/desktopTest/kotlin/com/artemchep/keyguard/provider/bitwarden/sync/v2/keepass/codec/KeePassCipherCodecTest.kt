package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec

import app.keemobile.kotpass.constants.BasicField
import app.keemobile.kotpass.constants.PredefinedIcon
import app.keemobile.kotpass.models.BinaryData
import app.keemobile.kotpass.models.BinaryReference
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.XmlExtension
import app.keemobile.kotpass.models.XmlExtensionContent
import app.keemobile.kotpass.models.XmlNamespace
import app.keemobile.kotpass.models.XmlQualifiedName
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.service.cipherlink.CipherLinkFields
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.crypto.GpgKeyMetadataResolver
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPublicKey
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.buildEntry
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.createTestCipherCodec
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testBase32Service
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testBase64Service
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testBitwardenCipher
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testCryptoGenerator
import com.artemchep.keyguard.provider.bitwarden.upload.FailingPendingUploadCoordinator
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadCoordinator
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadFile
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadRef
import com.artemchep.keyguard.provider.bitwarden.upload.assertKeyCleared
import kotlinx.coroutines.test.runTest
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

@Suppress("FunctionNaming")
class KeePassCipherCodecTest {
    private val codec = createCodec()

    @Test
    fun `unrelated edits keep the custom image but selecting a fallback or resetting replaces it`() = runTest {
        val remote = buildEntry(title = "Entry").copy(
            icon = PredefinedIcon.Warning,
            customIconUuid = Uuid.random(),
        )
        val local = codec.decode(
            accountId = "account",
            folderId = null,
            cipherId = "cipher",
            remote = remote,
            local = null,
            revisionDate = REVISION_DATE,
            binaries = emptyMap(),
        ).copy(name = "Edited")
        val unchanged = codec.encode(local, remote, emptyMap()).entry
        assertEquals(remote.icon, unchanged.icon)
        assertEquals(remote.customIconUuid, unchanged.customIconUuid)

        for (choice in listOf(KeePassIcon.Warning, KeePassIcon.World, null)) {
            val edited = local.copy(customIcon = choice, iconImage = EntryImage.None)
            val entry = codec.encode(edited, remote, emptyMap()).entry
            assertEquals(choice?.toPredefinedIcon() ?: PredefinedIcon.Key, entry.icon)
            assertNull(entry.customIconUuid)
            assertEquals(remote.customIconUuid, entry.history.last().customIconUuid)
            val decoded = codec.decode(
                accountId = local.accountId,
                folderId = null,
                cipherId = local.cipherId,
                remote = entry,
                local = edited,
                revisionDate = REVISION_DATE,
                binaries = emptyMap(),
            )
            assertEquals(choice, decoded.customIcon)
            assertEquals(EntryImage.None, decoded.iconImage)
        }
    }

    @Test
    fun `decode calculates password strength once`() = runTest {
        var calls = 0
        val countingGetPasswordStrength = object : GetPasswordStrength {
            override fun invoke(password: String) =
                UploadTestPasswordStrength(password).also { calls++ }
        }
        val codec = createCodec(
            getPasswordStrength = countingGetPasswordStrength,
        )

        val decoded = codec.decode(
            accountId = "account",
            folderId = null,
            cipherId = "cipher",
            remote = buildEntry(
                username = "alice",
                password = "password",
            ),
            local = null,
            revisionDate = REVISION_DATE,
            binaries = emptyMap(),
        )

        assertEquals(1, calls)
        assertEquals("password", decoded.login?.passwordStrength?.password)
    }

    @Test
    fun `decode resolves GPG metadata once`() = runTest {
        var calls = 0
        val countingResolver = object : GpgKeyMetadataResolver {
            override fun resolve(
                privateKeyArmored: String?,
                publicKeyArmored: String?,
                fingerprint: String?,
                candidateRevocationKeys: List<GpgOpenPgpPublicKey>,
            ) = null.also { calls++ }
        }
        val codec = createCodec(
            gpgKeyMetadataResolver = countingResolver,
        )

        codec.decode(
            accountId = "account",
            folderId = null,
            cipherId = "cipher",
            remote = buildEntry(
                extraFields = mapOf(
                    KeePassFieldKey.GPG_FINGERPRINT to EntryValue.Plain("fingerprint"),
                ),
            ),
            local = null,
            revisionDate = REVISION_DATE,
            binaries = emptyMap(),
        )

        assertEquals(1, calls)
    }

    @Test
    fun `decode stores a one-level canonical remote snapshot`() = runTest {
        val remote = buildEntry(
            title = "Canonical name",
            username = "alice",
            password = "password",
        )

        val decoded = codec.decode(
            accountId = "account",
            folderId = null,
            cipherId = "cipher",
            remote = remote,
            local = null,
            revisionDate = REVISION_DATE,
            binaries = emptyMap(),
        )

        val snapshot = assertNotNull(decoded.remoteEntity)
        assertNull(snapshot.remoteEntity)
        assertEquals(decoded.copy(remoteEntity = null), snapshot)
    }

    @Test
    fun `decode preserves the local cipher key outside the remote snapshot`() = runTest {
        val local = testBitwardenCipher(cipherId = TARGET_REMOTE_ID).copy(
            keyBase64 = "local-cipher-key",
        )
        val remote = buildEntry(
            title = "Canonical name",
        )

        val decoded = codec.decode(
            accountId = local.accountId,
            folderId = null,
            cipherId = local.cipherId,
            remote = remote,
            local = local,
            revisionDate = REVISION_DATE,
            binaries = emptyMap(),
        )

        assertEquals(local.keyBase64, decoded.keyBase64)
        assertNull(assertNotNull(decoded.remoteEntity).keyBase64)
    }

    @Test
    fun `encode does not materialize local password history in a new KDBX entry`() = runTest {
        val local = testBitwardenCipher(cipherId = TARGET_REMOTE_ID).copy(
            revisionDate = REVISION_DATE,
            type = BitwardenCipher.Type.Login,
            secureNote = null,
            login = BitwardenCipher.Login(
                password = "current-password",
                uris = emptyList(),
            ),
            passwordHistory = listOf(
                BitwardenCipher.Login.PasswordHistory(
                    password = "older-password",
                    lastUsedDate = Instant.parse("2023-12-01T00:00:00Z"),
                ),
                BitwardenCipher.Login.PasswordHistory(
                    password = "newer-password",
                    lastUsedDate = Instant.parse("2023-12-02T00:00:00Z"),
                ),
            ),
        )

        val encoded = codec.encode(
            local = local,
            remote = null,
            existingBinaries = emptyMap(),
        )
        val decoded = codec.decode(
            accountId = local.accountId,
            folderId = null,
            cipherId = local.cipherId,
            remote = encoded.entry,
            local = null,
            revisionDate = REVISION_DATE,
            binaries = encoded.binaryAdditions,
        )

        assertEquals(emptyList(), encoded.entry.history)
        assertEquals(emptyList(), decoded.passwordHistory)
    }

    @Test
    fun `encode preserves KDBX history and current remote snapshot but ignores local history`() = runTest {
        val historicEntry = buildEntry(password = "historic-password")
        val remote = buildEntry(password = "remote-password").copy(
            history = listOf(historicEntry),
        )
        val local = testBitwardenCipher(cipherId = remote.uuid.toString()).copy(
            revisionDate = REVISION_DATE,
            type = BitwardenCipher.Type.Login,
            secureNote = null,
            login = BitwardenCipher.Login(
                password = "current-password",
                uris = emptyList(),
            ),
            passwordHistory = listOf(
                BitwardenCipher.Login.PasswordHistory(
                    password = "local-only-password",
                    lastUsedDate = REVISION_DATE,
                ),
            ),
        )

        val encoded = codec.encode(
            local = local,
            remote = remote,
            existingBinaries = emptyMap(),
        )

        assertEquals(
            listOf("historic-password", "remote-password"),
            encoded.entry.history.map { it.fields.password?.content },
        )
        assertEquals(historicEntry, encoded.entry.history.first())
        assertEquals(remote.copy(history = emptyList()), encoded.entry.history.last())
    }

    @Test
    fun `encode preserves remote XML extensions on current and historical entries`() = runTest {
        val extension = XmlExtension(
            name = XmlQualifiedName(
                localName = "PluginData",
                namespaceUri = "urn:keyguard:test-plugin",
                prefix = "plugin",
            ),
            namespaces = listOf(
                XmlNamespace(
                    prefix = "plugin",
                    namespaceUri = "urn:keyguard:test-plugin",
                ),
            ),
            content = listOf(
                XmlExtensionContent.Text(EntryValue.Plain("plugin-value")),
            ),
        )
        val remote = buildEntry(title = "Before edit").copy(
            extensions = listOf(extension),
        )

        val encoded = codec.encode(
            local = testBitwardenCipher(
                cipherId = remote.uuid.toString(),
                name = "After edit",
            ),
            remote = remote,
            existingBinaries = emptyMap(),
        )

        assertEquals(remote.extensions, encoded.entry.extensions)
        assertEquals(remote.extensions, encoded.entry.history.single().extensions)
    }

    @Test
    fun `encode uses the local cipher id for a new entry uuid`() = runTest {
        val cipherId = "b0eebc99-9c0b-4ef8-bb6d-6bb9bd380a12"

        val encoded = codec.encode(
            local = testBitwardenCipher(cipherId = cipherId),
            remote = null,
            existingBinaries = emptyMap(),
        )

        assertEquals(cipherId, encoded.entry.uuid.toString())
    }

    @Test
    fun `decode reads a Bank Account entry and keeps the other fields`() = runTest {
        val remote = buildEntry(
            title = "Savings",
            extraFields = linkedMapOf(
                "Keyguard: Entry Type" to EntryValue.Plain("Bank Account"),
                KeePassFieldKey.BANK_ACCOUNT_BANK_NAME to EntryValue.Plain("Bank"),
                KeePassFieldKey.BANK_ACCOUNT_ACCOUNT_NUMBER to
                    EntryValue.Encrypted(EncryptedValue.fromString("000123")),
                KeePassFieldKey.BANK_ACCOUNT_ROUTING_NUMBER to EntryValue.Plain("021000021"),
                "Branch hours" to EntryValue.Plain("9-5"),
            ),
        )

        val decoded = codec.decode(
            accountId = "account",
            folderId = null,
            cipherId = "cipher",
            remote = remote,
            local = null,
            revisionDate = REVISION_DATE,
            binaries = emptyMap(),
        )

        assertEquals(BitwardenCipher.Type.BankAccount, decoded.type)
        assertEquals(
            BitwardenCipher.BankAccount(
                bankName = "Bank",
                accountNumber = "000123",
                routingNumber = "021000021",
            ),
            decoded.bankAccount,
        )
        assertNull(decoded.secureNote)
        assertNull(decoded.login)
        assertEquals(
            listOf(
                BitwardenCipher.Field(
                    name = "Branch hours",
                    value = "9-5",
                    type = BitwardenCipher.Field.Type.Text,
                ),
            ),
            decoded.fields,
        )
    }

    @Test
    fun `a bank account round-trips with its secrets protected`() = runTest {
        val local = bankAccountCipher()

        val encoded = codec.encode(
            local = local,
            remote = null,
            existingBinaries = emptyMap(),
        )
        val fields = encoded.entry.fields
        assertEquals("Bank Account", fields["Keyguard: Entry Type"]?.content)
        listOf(
            KeePassFieldKey.BANK_ACCOUNT_ACCOUNT_NUMBER,
            KeePassFieldKey.BANK_ACCOUNT_PIN,
            KeePassFieldKey.BANK_ACCOUNT_SWIFT_CODE,
            KeePassFieldKey.BANK_ACCOUNT_IBAN,
        ).forEach { key ->
            assertIs<EntryValue.Encrypted>(fields[key], key)
        }
        assertIs<EntryValue.Plain>(fields[KeePassFieldKey.BANK_ACCOUNT_BANK_NAME])
        assertIs<EntryValue.Plain>(fields[KeePassFieldKey.BANK_ACCOUNT_BRANCH_NUMBER])
        assertNull(fields[KeePassFieldKey.BANK_ACCOUNT_ROUTING_NUMBER])

        val decoded = codec.decode(
            accountId = local.accountId,
            folderId = null,
            cipherId = local.cipherId,
            remote = encoded.entry,
            local = null,
            revisionDate = REVISION_DATE,
            binaries = encoded.binaryAdditions,
        )
        assertEquals(BitwardenCipher.Type.BankAccount, decoded.type)
        assertEquals(local.bankAccount, decoded.bankAccount)
        assertEquals(local.fields, decoded.fields)

        // Organizing the item writes it again through the same codec.
        val reencoded = codec.encode(
            local = decoded,
            remote = encoded.entry,
            existingBinaries = emptyMap(),
        )
        assertEquals(
            fields.entries.associate { (key, value) -> key to value.content },
            reencoded.entry.fields.entries.associate { (key, value) -> key to value.content },
        )
    }
}

@Suppress("FunctionNaming")
class KeePassCipherCodecNoteTypeTest {
    private val codec = createCodec()

    @Test
    fun `decode keeps an empty KeePass note`() = runTest {
        val decoded = decode(
            remote = buildEntry(
                notes = "remember the gate code",
            ),
        )

        assertEquals(BitwardenCipher.Type.SecureNote, decoded.type)
        assertNull(decoded.login)
        assertStandardCredentialsAreNotCustomFields(decoded)
    }

    @Test
    fun `decode promotes a stored KeePass note once standard credentials appear`() = runTest {
        val decoded = decode(
            remote = buildEntry(
                notes = "remember the gate code",
                username = "alice",
                password = "secret",
                extraFields = noteTypeMarker(),
            ),
            local = testBitwardenCipher(cipherId = "cipher"),
        )

        assertEquals(BitwardenCipher.Type.Login, decoded.type)
        assertEquals("alice", decoded.login?.username)
        assertEquals("secret", decoded.login?.password)
        assertNull(decoded.secureNote)
        assertStandardCredentialsAreNotCustomFields(decoded)
    }

    @Test
    fun `decode promotes a KeePass note when one standard credential is set`() = runTest {
        val storedNote = testBitwardenCipher(cipherId = "cipher")
        val usernameOnly = decode(
            remote = buildEntry(
                notes = "remember the gate code",
                username = "alice",
                extraFields = noteTypeMarker(),
            ),
            local = storedNote,
        )
        val passwordOnly = decode(
            remote = buildEntry(
                notes = "remember the gate code",
                password = "secret",
                extraFields = noteTypeMarker(),
            ),
            local = storedNote,
        )
        val unmarkedLocal = decode(
            remote = buildEntry(
                notes = "remember the gate code",
                username = "alice",
                extraFields = noteTypeMarker(),
            ),
        )

        assertEquals(BitwardenCipher.Type.Login, usernameOnly.type)
        assertEquals("alice", usernameOnly.login?.username)
        assertNull(usernameOnly.login?.password)
        assertNull(usernameOnly.secureNote)
        assertStandardCredentialsAreNotCustomFields(usernameOnly)

        assertEquals(BitwardenCipher.Type.Login, passwordOnly.type)
        assertNull(passwordOnly.login?.username)
        assertEquals("secret", passwordOnly.login?.password)
        assertNull(passwordOnly.secureNote)
        assertStandardCredentialsAreNotCustomFields(passwordOnly)

        assertEquals(BitwardenCipher.Type.Login, unmarkedLocal.type)
        assertEquals("alice", unmarkedLocal.login?.username)
        assertNull(unmarkedLocal.secureNote)
        assertStandardCredentialsAreNotCustomFields(unmarkedLocal)
    }

    @Test
    fun `decode keeps an explicit KeePass type when a username is present`() = runTest {
        listOf(
            BitwardenCipher.Type.Card,
            BitwardenCipher.Type.Identity,
            BitwardenCipher.Type.SshKey,
            BitwardenCipher.Type.GpgKey,
        ).forEach { type ->
            val decoded = decode(
                remote = buildEntry(
                    username = "alice",
                    extraFields = entryTypeMarker(type),
                ),
            )

            assertEquals(type, decoded.type)
        }
    }

    @Test
    fun `decode keeps an explicit or stored KeePass login without credentials`() = runTest {
        val explicitLogin = decode(
            remote = buildEntry(
                notes = "remember the gate code",
                extraFields = entryTypeMarker(BitwardenCipher.Type.Login),
            ),
        )
        val storedLogin = decode(
            remote = buildEntry(
                notes = "remember the gate code",
            ),
            local = testBitwardenCipher(cipherId = "cipher").copy(
                type = BitwardenCipher.Type.Login,
                secureNote = null,
                login = BitwardenCipher.Login(
                    uris = emptyList(),
                ),
            ),
        )

        assertEquals(BitwardenCipher.Type.Login, explicitLogin.type)
        assertEquals(BitwardenCipher.Type.Login, storedLogin.type)
    }

    @Test
    fun `decode keeps a marked note and a stored note that only carries a GPG payload`() = runTest {
        val markedNote = decode(
            remote = buildEntry(
                notes = "remember the gate code",
                url = "https://example.com",
                extraFields = noteTypeMarker(),
            ),
        )
        val storedNote = decode(
            remote = buildEntry(
                username = "alice",
                extraFields = noteTypeMarker() + mapOf(
                    KeePassFieldKey.GPG_FINGERPRINT to EntryValue.Plain("fingerprint"),
                ),
            ),
            local = testBitwardenCipher(cipherId = "cipher"),
        )

        assertEquals(BitwardenCipher.Type.SecureNote, markedNote.type)
        assertNull(markedNote.login)
        assertEquals(BitwardenCipher.Type.SecureNote, storedNote.type)
        assertNull(storedNote.login)
    }

    private suspend fun decode(
        remote: Entry,
        local: BitwardenCipher? = null,
    ) = codec.decode(
        accountId = "account",
        folderId = null,
        cipherId = "cipher",
        remote = remote,
        local = local,
        revisionDate = REVISION_DATE,
        binaries = emptyMap(),
    )

    private fun noteTypeMarker() = entryTypeMarker(BitwardenCipher.Type.SecureNote)

    private fun entryTypeMarker(type: BitwardenCipher.Type) = mapOf(
        "Keyguard: Entry Type" to EntryValue.Plain(type.verboseKey),
    )

    private fun assertStandardCredentialsAreNotCustomFields(decoded: BitwardenCipher) {
        assertEquals(
            emptyList(),
            decoded.fields.filter { field ->
                field.name == BasicField.UserName() || field.name == BasicField.Password()
            },
        )
    }
}

class KeePassCipherCodecPasskeyTest {
    @Test
    fun `a passkey's element id goes neither into the file nor out of it`() = runTest {
        val codec = createCodec()
        val local = testBitwardenCipher(cipherId = TARGET_REMOTE_ID).copy(
            revisionDate = REVISION_DATE,
            type = BitwardenCipher.Type.Login,
            secureNote = null,
            login = BitwardenCipher.Login(
                uris = emptyList(),
                fido2Credentials = listOf(
                    BitwardenCipher.Login.Fido2Credentials(
                        credentialId = "credential",
                        keyType = "public-key",
                        keyAlgorithm = "ECDSA",
                        keyCurve = "P-256",
                        keyValue = "not a key",
                        rpId = "example.com",
                        rpName = null,
                        counter = "0",
                        userHandle = null,
                        discoverable = "true",
                        creationDate = REVISION_DATE,
                        elementId = ElementId("native-element-id"),
                    ),
                ),
            ),
        )

        val encoded = codec.encode(
            local = local,
            remote = null,
            existingBinaries = emptyMap(),
        )
        val written = encoded.entry.fields.values.flatMap { value ->
            val text = value.content
            val decoded = runCatching { String(java.util.Base64.getDecoder().decode(text)) }.getOrNull()
            listOfNotNull(text, decoded)
        }
        assertTrue(written.none { "native-element-id" in it || "elementId" in it })
        val decoded = codec.decode(
            accountId = local.accountId,
            folderId = null,
            cipherId = local.cipherId,
            remote = encoded.entry,
            local = null,
            revisionDate = REVISION_DATE,
            binaries = encoded.binaryAdditions,
        )
        assertEquals(listOf("credential"), decoded.login!!.fido2Credentials.map { it.credentialId })
        assertTrue(decoded.login!!.fido2Credentials.all { it.elementId.isEmpty() })
    }
}

class KeePassCipherCodecAttachmentTest {

    @Test
    fun `decode preserves compressed text and raw gzip with the same stored bytes`() = runTest {
        val text = "compressed text attachment".encodeToByteArray()
        val compressed = BinaryData.Uncompressed(false, text).toCompressed()
        val raw = BinaryData.Uncompressed(false, compressed.rawContent)
        val attachments = listOf(
            remoteAttachment("text-id", "document.txt", text),
            remoteAttachment("gzip-id", "document.txt.gz", raw.getContent()),
        )
        val remote = buildEntry().copy(
            binaries = listOf(
                BinaryReference(compressed.hash, "document.txt"),
                BinaryReference(raw.hash, "document.txt.gz"),
            ),
        )
        val local = testBitwardenCipher(cipherId = remote.uuid.toString()).copy(
            attachments = attachments,
        )

        for (binaries in listOf(listOf(compressed, raw), listOf(raw, compressed))) {
            val decoded = createCodec().decode(
                accountId = local.accountId,
                folderId = null,
                cipherId = local.cipherId,
                remote = remote,
                local = local,
                revisionDate = REVISION_DATE,
                binaries = binaries.associateBy { it.hash },
            )

            // Existing IDs and hashref URLs belong to logical contents, while
            // KDBX references use the distinct storage identities.
            assertEquals(attachments, decoded.attachments)
        }
    }

    @Test
    fun `encode keeps compressed text when uploading its raw gzip bytes`() = runTest {
        val text = "compressed text attachment".encodeToByteArray()
        val compressed = BinaryData.Uncompressed(false, text).toCompressed()
        val gzip = compressed.rawContent
        val existingAttachment = remoteAttachment("text-id", "document.txt", text)
        val pendingUpload = PendingUploadFile(
            ref = PendingUploadRef("/private/pending/document.txt.gz"),
            plainSize = gzip.size.toLong(),
            encryptedSize = gzip.size.toLong() + 49L,
        )
        val staged = stagedAttachmentCipher(
            pendingUpload = pendingUpload,
            attachmentKey = "attachment-key".encodeToByteArray(),
        )
        val upload = (staged.attachments.single() as BitwardenCipher.Attachment.Local).copy(
            fileName = "document.txt.gz",
        )
        val local = staged.copy(attachments = listOf(existingAttachment, upload))
        val remote = buildEntry().copy(
            binaries = listOf(BinaryReference(compressed.hash, existingAttachment.fileName)),
        )
        val existingBinaries = mapOf(compressed.hash to compressed)
        val codec = createCodec(ReadingPendingUploadCoordinator(gzip))

        val encoded = codec.encode(
            local = local,
            remote = remote,
            existingBinaries = existingBinaries,
        )

        val expectedAttachments = listOf(
            existingAttachment,
            remoteAttachment(upload.id, upload.fileName, gzip),
        )
        val binaries = existingBinaries + encoded.binaryAdditions
        assertEquals(expectedAttachments, encoded.attachments)
        assertEquals(1, encoded.binaryAdditions.size)
        assertEquals(2, binaries.size)
        assertEquals(expectedAttachments.map { it.fileName }, encoded.entry.binaries.map { it.name })
        val references = encoded.entry.binaries.associateBy { it.name }
        assertEquals(compressed.hash, references.getValue("document.txt").hash)
        assertContentEquals(text, binaries.getValue(references.getValue("document.txt").hash).getContent())
        assertContentEquals(gzip, binaries.getValue(references.getValue("document.txt.gz").hash).getContent())

        val decoded = codec.decode(
            accountId = local.accountId,
            folderId = null,
            cipherId = local.cipherId,
            remote = encoded.entry,
            local = local.copy(attachments = encoded.attachments),
            revisionDate = REVISION_DATE,
            binaries = binaries,
        )
        assertEquals(expectedAttachments, decoded.attachments)
    }

    @Test
    fun `encode reads a staged attachment when the original uri is unavailable`() = runTest {
        val data = "staged attachment".encodeToByteArray()
        val pendingUpload = PendingUploadFile(
            ref = PendingUploadRef("/private/pending/attachment.bin"),
            plainSize = data.size.toLong(),
            encryptedSize = data.size.toLong() + 49L,
        )
        val pendingUploadCoordinator = ReadingPendingUploadCoordinator(data)
        val attachmentKey = "attachment-key".encodeToByteArray()
        val local = stagedAttachmentCipher(pendingUpload, attachmentKey)

        val encoded = createCodec(pendingUploadCoordinator).encode(
            local = local,
            remote = null,
            existingBinaries = emptyMap(),
        )

        assertEquals(
            listOf(pendingUpload to attachmentKey.toList()),
            pendingUploadCoordinator.readCalls,
        )
        assertKeyCleared(pendingUploadCoordinator.readFileKeyRefs.single())
        assertEquals(
            listOf("document.txt"),
            encoded.attachments.map { it.fileName },
        )
        assertEquals(data.size.toLong(), encoded.attachments.single().size)
    }

    @Test
    fun `encode clears attachment key when staged read fails`() = runTest {
        assertEncodeClearsAttachmentKey<IllegalStateException>(
            readFailure = IllegalStateException("read failed"),
        )
    }

    @Test
    fun `encode keeps attachment key cleared when staged size does not match`() = runTest {
        assertEncodeClearsAttachmentKey<IllegalArgumentException>(
            plainSizeDelta = 1L,
        )
    }

    /**
     * Asserts that a failing `encode` of a staged attachment still zeroes the
     * attachment key, whether the read itself fails or its result is rejected.
     */
    private suspend inline fun <reified E : Throwable> assertEncodeClearsAttachmentKey(
        readFailure: Throwable? = null,
        plainSizeDelta: Long = 0L,
    ) {
        val data = "staged attachment".encodeToByteArray()
        val pendingUploadCoordinator = ReadingPendingUploadCoordinator(
            data = data,
            readFailure = readFailure,
        )
        val local = stagedAttachmentCipher(
            pendingUpload = PendingUploadFile(
                ref = PendingUploadRef("/private/pending/attachment.bin"),
                plainSize = data.size.toLong() + plainSizeDelta,
                encryptedSize = data.size.toLong() + 49L,
            ),
            attachmentKey = "attachment-key".encodeToByteArray(),
        )

        assertFailsWith<E> {
            createCodec(pendingUploadCoordinator).encode(
                local = local,
                remote = null,
                existingBinaries = emptyMap(),
            )
        }

        assertKeyCleared(pendingUploadCoordinator.readFileKeyRefs.single())
    }

    private fun remoteAttachment(
        id: String,
        name: String,
        content: ByteArray,
    ): BitwardenCipher.Attachment.Remote {
        val hash = AttachmentCryptoGenerator.hashSha256(content)
        val encodedHash = testBase32Service.encodeToString(hash).trimEnd('=')
        return BitwardenCipher.Attachment.Remote(
            id = id,
            url = "hashref://$encodedHash",
            fileName = name,
            keyBase64 = "",
            size = content.size.toLong(),
        )
    }

}

class KeePassCipherCodecLinkTest {
    private val codec = createCodec()

    @Test
    fun `decode collapses duplicate cipher links by canonical target`() = runTest {
        val remote = buildEntry(
            extraFields = linkedMapOf(
                CipherLinkFields.fieldName(2) to EntryValue.Plain(
                    "keyguard://cipher/${TARGET_REMOTE_ID.uppercase()}",
                ),
                CipherLinkFields.fieldName(1) to EntryValue.Plain(
                    "keyguard://cipher/$TARGET_REMOTE_ID",
                ),
            ),
        )

        val decoded = codec.decode(
            accountId = "account",
            folderId = null,
            cipherId = "cipher",
            remote = remote,
            local = testBitwardenCipher(cipherId = "cipher"),
            revisionDate = Instant.parse("2024-01-01T00:00:00Z"),
            binaries = emptyMap(),
        )

        assertEquals(
            listOf(BitwardenCipher.Link(TARGET_REMOTE_ID)),
            decoded.links,
        )
        assertEquals(emptyList(), decoded.fields)
    }

    @Test
    fun `SSH bookmarks round-trip as plain fields after the user fields`() = runTest {
        val userField = BitwardenCipher.Field(
            name = "Host",
            value = "example.com",
            type = BitwardenCipher.Field.Type.Text,
        )
        val local = testBitwardenCipher(cipherId = TARGET_REMOTE_ID).copy(
            revisionDate = REVISION_DATE,
            type = BitwardenCipher.Type.SshKey,
            secureNote = null,
            fields = listOf(userField),
            sshKey = BitwardenCipher.SshKey(
                publicKey = "ssh-ed25519 AAAA",
                bookmarks = listOf(
                    BitwardenCipher.SshKey.Bookmark(name = "GitHub", url = "ssh://git@github.com"),
                    BitwardenCipher.SshKey.Bookmark(name = null, url = "ssh://one.example.com"),
                    BitwardenCipher.SshKey.Bookmark(name = null, url = "ssh://two.example.com"),
                ),
            ),
        )

        val encoded = codec.encode(
            local = local,
            remote = null,
            existingBinaries = emptyMap(),
        )
        val decoded = codec.decode(
            accountId = local.accountId,
            folderId = null,
            cipherId = local.cipherId,
            remote = encoded.entry,
            local = null,
            revisionDate = REVISION_DATE,
            binaries = encoded.binaryAdditions,
        )

        // KeePass has no field without a key, nor two with one key.
        assertEquals(
            listOf(
                BitwardenCipher.SshKey.Bookmark(name = "GitHub", url = "ssh://git@github.com"),
                BitwardenCipher.SshKey.Bookmark(name = "SSH bookmark", url = "ssh://one.example.com"),
                BitwardenCipher.SshKey.Bookmark(name = "SSH bookmark #1", url = "ssh://two.example.com"),
            ),
            decoded.sshKey?.bookmarks,
        )
        assertEquals(listOf(userField), decoded.fields)
    }

    @Test
    fun `decode takes the plain ssh fields of an SSH key that nothing else reads`() = runTest {
        val remote = buildEntry(
            title = "ssh://title.example.com",
            url = "ssh://deploy@example.com",
            extraFields = linkedMapOf(
                "Secret host" to EntryValue.Encrypted(EncryptedValue.fromString("ssh://secret.example.com")),
            ),
        )

        val decoded = codec.decode(
            accountId = "account",
            folderId = null,
            cipherId = "cipher",
            remote = remote,
            local = testBitwardenCipher(cipherId = "cipher").copy(type = BitwardenCipher.Type.SshKey),
            revisionDate = REVISION_DATE,
            binaries = emptyMap(),
        )

        assertEquals("ssh://title.example.com", decoded.name)
        assertEquals(
            listOf(BitwardenCipher.SshKey.Bookmark(name = "URL", url = "ssh://deploy@example.com")),
            decoded.sshKey?.bookmarks,
        )
        assertEquals(listOf("Secret host"), decoded.fields.map { it.name })
    }
}

private fun createCodec(
    pendingUploadCoordinator: PendingUploadCoordinator = FailingPendingUploadCoordinator,
    getPasswordStrength: GetPasswordStrength = UploadTestPasswordStrength,
    gpgKeyMetadataResolver: GpgKeyMetadataResolver? = null,
) = createTestCipherCodec(
    cryptoGenerator = AttachmentCryptoGenerator,
    pendingUploadCoordinator = pendingUploadCoordinator,
    getPasswordStrength = getPasswordStrength,
    gpgKeyMetadataResolver = gpgKeyMetadataResolver,
)

private const val TARGET_REMOTE_ID = "b0eebc99-9c0b-4ef8-bb6d-6bb9bd380a12"
private val REVISION_DATE = Instant.parse("2024-01-01T00:00:00Z")

/** A bank account with an empty plain and an empty concealed member, leading zeros and a field of the user. */
private fun bankAccountCipher() = testBitwardenCipher(cipherId = TARGET_REMOTE_ID).copy(
    revisionDate = REVISION_DATE,
    type = BitwardenCipher.Type.BankAccount,
    secureNote = null,
    bankAccount = BitwardenCipher.BankAccount(
        bankName = "Bank",
        nameOnAccount = "",
        accountNumber = "000123",
        branchNumber = "007",
        pin = "0042",
        swiftCode = "",
        iban = "DE89370400440532013000",
    ),
    fields = listOf(
        BitwardenCipher.Field(
            name = "Branch hours",
            value = "9-5",
            type = BitwardenCipher.Field.Type.Text,
        ),
    ),
)

private fun stagedAttachmentCipher(
    pendingUpload: PendingUploadFile,
    attachmentKey: ByteArray,
) = testBitwardenCipher(
    cipherId = "b0eebc99-9c0b-4ef8-bb6d-6bb9bd380a12",
).copy(
    attachments = listOf(
        BitwardenCipher.Attachment.Local(
            id = "attachment-id",
            url = "content://revoked/original",
            fileName = "document.txt",
            size = pendingUpload.plainSize,
            keyBase64 = testBase64Service.encodeToString(attachmentKey),
            pendingUpload = pendingUpload,
        ),
    ),
)

private object AttachmentCryptoGenerator : CryptoGenerator by testCryptoGenerator {
    override fun hashSha256(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data)
}

private class ReadingPendingUploadCoordinator(
    private val data: ByteArray,
    private val readFailure: Throwable? = null,
) : PendingUploadCoordinator by FailingPendingUploadCoordinator {
    val readCalls = mutableListOf<Pair<PendingUploadFile, List<Byte>>>()
    val readFileKeyRefs = mutableListOf<ByteArray>()

    override suspend fun readPlaintext(
        pendingUpload: PendingUploadFile,
        fileKey: ByteArray,
    ): ByteArray {
        readCalls += pendingUpload to fileKey.toList()
        readFileKeyRefs += fileKey
        readFailure?.let { failure -> throw failure }
        return data
    }
}
