package com.artemchep.keyguard.common.service.imports

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.header.DatabaseHeader
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.database.modifiers.modifyBinaries
import app.keemobile.kotpass.database.modifiers.modifyMeta
import app.keemobile.kotpass.database.modifiers.modifyParentGroup
import app.keemobile.kotpass.models.BinaryData
import app.keemobile.kotpass.models.BinaryReference
import app.keemobile.kotpass.models.CustomIcon
import app.keemobile.kotpass.models.Group
import app.keemobile.kotpass.models.Meta
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.model.icon.encodeIcon
import com.artemchep.keyguard.common.service.credentialexchange.passkeyPkcs8
import com.artemchep.keyguard.common.util.useAndClear
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.buildEntry
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.createTestCipherCodec
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.keePassXcPasskeyFields
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testBitwardenCipher
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyProfile
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.toByteString

/**
 * The KeePass database as an import source: what unlocks it, and what its
 * groups and the entries Keyguard writes import as.
 */
class KdbxImportTest {
    private val service = importTestService()

    @Test
    fun `import carries portable images and reports unresolved icons`() = runTest {
        val id = Uuid.random()
        val png = requireNotNull(encodeIcon(intArrayOf(-1), 1, 1))
        val icons = mapOf(id to CustomIcon(png, null, null))
        val bytes = database(PASSWORD_CREDENTIALS, icons = icons) {
            copy(
                entries = listOf(
                    buildEntry(title = "Valid").copy(customIconUuid = id),
                    buildEntry(title = "Missing").copy(customIconUuid = Uuid.random()),
                ),
            )
        }
        val plan = parsePlan(bytes, password = PASSWORD)
        val requests = plan.items.map { it.request }.associateBy { it.title }
        assertEquals(EntryImage(Base64.encode(png)), requests.getValue("Valid").iconImage)
        assertEquals(EntryImage.None, requests.getValue("Missing").iconImage)
        assertEquals(mapOf("Missing" to 1), plan.skips.titlesOf(ImportSkipReason.ItemIcon))
    }

    @Test
    fun `a key file unlocks a database without a password`() = runTest {
        val keyFile = "synthetic key file".encodeToByteArray()
        val bytes = database(Credentials.from(keyFile)) {
            copy(entries = listOf(buildEntry(title = "Only entry", username = "user")))
        }

        assertEquals(ImportError.PasswordRequired, parseFailure(bytes))
        assertEquals(
            ImportError.WrongPassword,
            parseFailure(bytes, keyFile = "another key file".encodeToByteArray()),
        )
        val plan = parsePlan(bytes, keyFile = keyFile)
        assertEquals("user", plan.items.single().request.login.username)
    }

    @Test
    fun `a database of a password and a key file needs both`() = runTest {
        val keyFile = "synthetic key file".encodeToByteArray()
        val bytes = database(Credentials.from(EncryptedValue.fromString(PASSWORD), keyFile)) {
            copy(entries = listOf(buildEntry(title = "Only entry")))
        }

        assertEquals(ImportError.WrongPassword, parseFailure(bytes, password = PASSWORD))
        assertEquals(ImportError.WrongPassword, parseFailure(bytes, keyFile = keyFile))
        assertEquals(1, parsePlan(bytes, password = PASSWORD, keyFile = keyFile).items.size)
    }

    @Test
    fun `a KeePass 1 database is refused before its password is asked for`() = runTest {
        val bytes = byteArrayOf(
            0x03, 0xD9.toByte(), 0xA2.toByte(), 0x9A.toByte(),
            0x65, 0xFB.toByte(), 0x4B, 0xB5.toByte(),
        ) + ByteArray(120)

        assertEquals(ImportError.UnsupportedVersion, parseFailure(bytes))
    }

    @Test
    fun `groups become folders and the recycle bin goes to the trash`() = runTest {
        val recycleBin = Uuid.random()
        val bytes = database(PASSWORD_CREDENTIALS, recycleBin = recycleBin) {
            copy(
                entries = listOf(buildEntry(title = "Root entry")),
                groups = listOf(
                    Group(
                        uuid = Uuid.random(),
                        name = "Work",
                        entries = listOf(buildEntry(title = "Work entry")),
                        groups = listOf(
                            Group(uuid = Uuid.random(), name = "Empty"),
                        ),
                    ),
                    Group(
                        uuid = recycleBin,
                        name = "Recycle Bin",
                        entries = listOf(buildEntry(title = "Deleted entry")),
                        groups = listOf(
                            Group(
                                uuid = Uuid.random(),
                                name = "Deleted group",
                                entries = listOf(buildEntry(title = "Deleted with its group")),
                            ),
                        ),
                    ),
                ),
            )
        }

        val plan = parsePlan(bytes, password = PASSWORD)
        plan.assertVaultStorable()
        // The root group is the database itself; an empty group still is a folder.
        assertEquals(listOf("Work", "Work/Empty"), plan.folderPaths())
        val byTitle = plan.items.associateBy { it.request.title }
        assertNull(byTitle.getValue("Root entry").folderKey)
        assertEquals(plan.folders.first().key, byTitle.getValue("Work entry").folderKey)
        listOf("Deleted entry", "Deleted with its group").forEach { title ->
            val item = byTitle.getValue(title)
            assertTrue(item.trashed, title)
            assertNull(item.folderKey, title)
        }
    }

    @Test
    fun `a binary shared by KeePass entries imports as two native files`() = runTest {
        val binary = BinaryData.Uncompressed(false, "shared".encodeToByteArray())
        val bytes = database(PASSWORD_CREDENTIALS, binaries = listOf(binary)) {
            copy(
                entries = listOf("one", "two").map { name ->
                    buildEntry(title = name).copy(
                        binaries = listOf(BinaryReference(binary.hash, "$name.txt")),
                    )
                },
            )
        }
        service.open(ImportFormatId.KeePass, BytesImportInput(bytes), Password(PASSWORD))
            .assertNativeFiles("one.txt" to "shared", "two.txt" to "shared")
    }

    @Test
    fun `an entry Keyguard writes imports as the item it was`() = runTest {
        val card = testBitwardenCipher(cipherId = Uuid.random().toString(), name = "Debit card").copy(
            type = BitwardenCipher.Type.Card,
            secureNote = null,
            notes = "Card notes",
            favorite = true,
            card = BitwardenCipher.Card(
                cardholderName = "Alex Doe",
                brand = "Visa",
                number = "4111111111111111",
                expMonth = "12",
                expYear = "2030",
                code = "123",
            ),
            fields = listOf(
                BitwardenCipher.Field(
                    name = "Branch",
                    value = "Main street",
                    type = BitwardenCipher.Field.Type.Text,
                ),
            ),
        )
        val entry = createTestCipherCodec()
            .encode(local = card, remote = null, existingBinaries = emptyMap())
            .entry
        val bytes = database(PASSWORD_CREDENTIALS) {
            copy(entries = listOf(entry))
        }

        val item = parsePlan(bytes, password = PASSWORD).items.single()
        with(item.request) {
            assertEquals(DSecret.Type.Card, type)
            assertEquals("Debit card", title)
            assertEquals("Card notes", note)
            assertEquals(true, favorite)
            assertEquals("Alex Doe", this.card.cardholderName)
            assertEquals("4111111111111111", this.card.number)
            assertEquals("123", this.card.code)
            assertEquals(listOf("Branch" to "Main street"), fields.map { it.name to it.value })
        }
    }

    @Test
    fun `an entry with only an EdDSA passkey imports as a login`() = runTest {
        val fields = passkeyPkcs8(PasskeyKeyProfile.ED25519).useAndClear(::keePassXcPasskeyFields)
        val bytes = database(PASSWORD_CREDENTIALS) {
            copy(entries = listOf(buildEntry(title = "Login", extraFields = fields)))
        }

        val request = parsePlan(bytes, password = PASSWORD).items.single().request
        assertEquals(DSecret.Type.Login, request.type)
        val passkey = request.fido2Credentials.single()
        assertEquals("EdDSA" to "Ed25519", passkey.keyAlgorithm to passkey.keyCurve)
    }

    private suspend fun parseFailure(
        bytes: ByteArray,
        password: String? = null,
        keyFile: ByteArray? = null,
    ): ImportError {
        val result = parse(bytes, password, keyFile)
        return assertIs<ImportResult.Failure>(result, "$result").error
    }

    private suspend fun parsePlan(
        bytes: ByteArray,
        password: String? = null,
        keyFile: ByteArray? = null,
    ): ImportPlan {
        val result = parse(bytes, password, keyFile)
        return assertIs<ImportResult.Success>(result, "$result").plan
    }

    private suspend fun parse(
        bytes: ByteArray,
        password: String?,
        keyFile: ByteArray?,
    ): ImportResult = service
        .open(
            format = ImportFormatId.KeePass,
            input = BytesImportInput(bytes),
            password = password?.let(::Password),
            keyFile = keyFile?.let { BytesImportInput(it) },
        )
        .parse(snapshotId = null, now = IMPORT_TEST_NOW)

    private companion object {
        const val PASSWORD = "kdbx-import-test-password"

        val PASSWORD_CREDENTIALS = Credentials.from(EncryptedValue.fromString(PASSWORD))

        /**
         * A KDBX 4 database of [credentials] whose root group [root] fills
         * in, with a KDF cheap enough for a test.
         */
        fun database(
            credentials: Credentials,
            recycleBin: Uuid? = null,
            icons: Map<Uuid, CustomIcon> = emptyMap(),
            binaries: List<BinaryData> = emptyList(),
            root: Group.() -> Group,
        ): ByteArray {
            val database = KeePassDatabase.Ver4x.create(
                rootName = "Root",
                meta = Meta(name = "KDBX import test"),
                credentials = credentials,
            )
            return database
                .copy(
                    header = database.header.copy(
                        compression = DatabaseHeader.Compression.None,
                        kdfParameters = KdfParameters.Aes(
                            rounds = 1U,
                            seed = ByteArray(32) { index -> index.toByte() }.toByteString(),
                        ),
                    ),
                )
                .modifyMeta {
                    copy(
                        customIcons = icons,
                        recycleBinEnabled = recycleBin != null,
                        recycleBinUuid = recycleBin,
                    )
                }
                .modifyParentGroup(root)
                .modifyBinaries { binaries.associateByTo(linkedMapOf()) { it.hash } }
                .encode()
        }
    }
}
