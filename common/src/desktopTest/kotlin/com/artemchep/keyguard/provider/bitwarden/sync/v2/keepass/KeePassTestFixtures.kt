package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass

import app.keemobile.kotpass.constants.BasicField
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Meta
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.crypto.GpgKeyMetadataResolver
import com.artemchep.keyguard.common.service.text.Base32Service
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.copy.Base32ServiceJvm
import com.artemchep.keyguard.copy.Base64ServiceJvm
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.bitwarden.sync.v2.ACCOUNT_ID
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestCryptoGenerator
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestUnusedFileService
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec.KeePassCipherCodec
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestServer
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestVaultDatabaseManager
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.bitwarden.upload.FailingPendingUploadCoordinator
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadCoordinator
import com.artemchep.keyguard.util.webauthn.PasskeyBase64
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyProfile
import kotlin.io.encoding.Base64
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.serialization.json.Json

internal val testBase32Service: Base32Service = Base32ServiceJvm()
internal val testBase64Service: Base64Service = Base64ServiceJvm()
internal val testCryptoGenerator = UploadTestCryptoGenerator
internal val testJson: Json = UploadTestServer.json

internal typealias TestVaultDatabaseManager = UploadTestVaultDatabaseManager

private val TEST_REVISION_DATE = Instant.parse("2024-01-01T00:00:00Z")

internal fun createTestDatabase(): Database = createUploadTestDatabase()

internal fun createTestKeePassDatabase(): KeePassDatabase =
    KeePassDatabase.Ver3x.create(
        rootName = "Root",
        meta = Meta(),
        credentials = Credentials.from(EncryptedValue.fromString("password")),
    )

internal fun createTestCipherCodec(
    cryptoGenerator: CryptoGenerator = testCryptoGenerator,
    pendingUploadCoordinator: PendingUploadCoordinator = FailingPendingUploadCoordinator,
    getPasswordStrength: GetPasswordStrength = UploadTestPasswordStrength,
    gpgKeyMetadataResolver: GpgKeyMetadataResolver? = null,
) = KeePassCipherCodec(
    cryptoGenerator = cryptoGenerator,
    base32Service = testBase32Service,
    base64Service = testBase64Service,
    fileService = UploadTestUnusedFileService,
    pendingUploadCoordinator = pendingUploadCoordinator,
    getPasswordStrength = getPasswordStrength,
    json = testJson,
    gpgKeyMetadataResolver = gpgKeyMetadataResolver,
)

internal fun insertAccount(
    db: Database,
    accountId: String = ACCOUNT_ID,
    fileName: String = "vault.kdbx",
    uri: String = "file:///$fileName",
): KeePassToken {
    val token = KeePassToken(
        id = accountId,
        key = KeePassToken.Key(
            passwordBase64 = testBase64Service.encodeToString("password"),
        ),
        database = KeePassToken.Database(
            fileName = fileName,
            location = FileLocation.Local(
                uri = uri,
                accessToken = null,
                managedByApp = false,
                displayName = fileName,
            ),
        ),
    )
    db.accountQueries.insert(accountId = accountId, data = token)
    return token
}

internal fun insertLocalCipher(
    db: Database,
    cipher: BitwardenCipher,
) {
    db.cipherQueries.insert(
        cipherId = cipher.cipherId,
        accountId = cipher.accountId,
        folderId = cipher.folderId,
        data = cipher,
        updatedAt = cipher.revisionDate,
    )
}

internal fun testBitwardenCipher(
    cipherId: String,
    name: String = "Cipher",
    accountId: String = ACCOUNT_ID,
) = BitwardenCipher(
    accountId = accountId,
    cipherId = cipherId,
    revisionDate = TEST_REVISION_DATE,
    service = BitwardenService(version = BitwardenService.VERSION),
    keyBase64 = "cipher-key",
    name = name,
    notes = "",
    favorite = false,
    reprompt = BitwardenCipher.RepromptType.None,
    type = BitwardenCipher.Type.SecureNote,
    secureNote = BitwardenCipher.SecureNote(),
)

internal fun testBitwardenFolder(
    folderId: String,
    name: String = "Folder",
    accountId: String = ACCOUNT_ID,
) = BitwardenFolder(
    accountId = accountId,
    folderId = folderId,
    revisionDate = TEST_REVISION_DATE,
    service = BitwardenService(version = BitwardenService.VERSION),
    name = name,
)

/** The fields KeePassXC and other apps write for a passkey. */
internal fun keePassXcPasskeyFields(
    privateKeyPkcs8: ByteArray,
): Map<String, EntryValue> = linkedMapOf(
    "KPEX_PASSKEY_USERNAME" to EntryValue.Plain("alice"),
    "KPEX_PASSKEY_CREDENTIAL_ID" to EntryValue.Encrypted(EncryptedValue.fromString("AQID")),
    "KPEX_PASSKEY_PRIVATE_KEY_PEM" to EntryValue.Encrypted(EncryptedValue.fromString(pem(privateKeyPkcs8))),
    "KPEX_PASSKEY_RELYING_PARTY" to EntryValue.Plain("example.com"),
    "KPEX_PASSKEY_USER_HANDLE" to EntryValue.Encrypted(EncryptedValue.fromString("dXNlcg")),
)

/** The passkey that [keePassXcPasskeyFields] of the same key hold, as Keyguard stores it. */
internal fun testPasskey(
    profile: PasskeyKeyProfile,
    privateKeyPkcs8: ByteArray,
) = BitwardenCipher.Login.Fido2Credentials(
    credentialId = "AQID",
    keyType = "public-key",
    keyAlgorithm = profile.keyAlgorithm,
    keyCurve = profile.keyCurve,
    keyValue = PasskeyBase64.encodeToString(privateKeyPkcs8),
    rpId = "example.com",
    rpName = null,
    counter = "0",
    userHandle = "dXNlcg",
    userName = "alice",
    userDisplayName = "alice",
    discoverable = "true",
    creationDate = TEST_REVISION_DATE,
)

internal fun pem(privateKeyPkcs8: ByteArray): String = Base64.encode(privateKeyPkcs8)
    .chunked(64)
    .joinToString("\n", prefix = "-----BEGIN PRIVATE KEY-----\n", postfix = "\n-----END PRIVATE KEY-----")

internal fun buildEntry(
    uuid: Uuid = Uuid.random(),
    title: String = "",
    username: String = "",
    password: String = "",
    url: String = "",
    notes: String = "",
    extraFields: Map<String, EntryValue> = emptyMap(),
): Entry = Entry(
    uuid = uuid,
    fields = EntryFields.createDefault() +
            linkedMapOf(
                BasicField.Title() to EntryValue.Plain(title),
                BasicField.UserName() to EntryValue.Plain(username),
                BasicField.Password() to EntryValue.Encrypted(EncryptedValue.fromString(password)),
                BasicField.Url() to EntryValue.Plain(url),
                BasicField.Notes() to EntryValue.Plain(notes),
            ) +
            extraFields,
)

private val ED25519_SEED = ByteArray(32) { it.toByte() }

/** The same Ed25519 key as [ED25519_PKCS8_WITH_PUBLIC_KEY], in the form Keyguard writes. */
internal val ED25519_PKCS8 = "302e020100300506032b657004220420".hexToByteArray() + ED25519_SEED

internal val ED25519_PKCS8_WITH_PUBLIC_KEY =
    "3051020101300506032b657004220420".hexToByteArray() + ED25519_SEED +
        "81210003a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b8".hexToByteArray()
