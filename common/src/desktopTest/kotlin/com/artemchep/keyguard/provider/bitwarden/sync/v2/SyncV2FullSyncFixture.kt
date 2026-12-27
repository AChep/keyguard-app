package com.artemchep.keyguard.provider.bitwarden.sync.v2

import com.artemchep.keyguard.common.service.crypto.AsymmetricCryptoKey
import com.artemchep.keyguard.common.service.crypto.CipherEncryptor
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.copy.Base64ServiceJvm
import com.artemchep.keyguard.core.store.DatabaseSyncer
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.crypto.CipherEncryptorImpl
import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import com.artemchep.keyguard.crypto.NativeGpgCertificateMaterialReconciler
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.nativecrypto.NativeBitwardenContentFormat
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenAccountCrypto
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenKeyring
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import com.artemchep.keyguard.provider.bitwarden.crypto.EncStringCodec
import com.artemchep.keyguard.provider.bitwarden.entity.CipherEntity
import com.artemchep.keyguard.provider.bitwarden.entity.OrganizationEntity
import com.artemchep.keyguard.provider.bitwarden.entity.OrganizationUserStatusTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.OrganizationUserTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.ProfileEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SendEntity
import com.artemchep.keyguard.provider.bitwarden.entity.requireWrappedPrivateKey
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.SyncByBitwardenTokenV2Impl
import com.artemchep.keyguard.provider.bitwarden.transport.BitwardenHttpClientProvider
import com.artemchep.keyguard.test.sealedItemSendEntity
import kotlin.time.Instant

/**
 * A user of the fake [UploadTestServer] and what it takes to sync the account
 * into a database of its own.
 */
@Suppress("TooManyFunctions")
internal class FullSyncFixture(
    val sync: SyncByBitwardenTokenV2Impl,
    val database: Database,
    val user: BitwardenToken,
    val profile: ProfileEntity,
    val base64Service: Base64ServiceJvm,
    val logRepository: CapturingLogRepository,
    val cipherEncryptor: CipherEncryptor,
    private val cryptoGenerator: CryptoGenerator,
) {
    val codec = EncStringCodec(
        cipherEncryptor = cipherEncryptor,
        base64Service = base64Service,
    )

    /** The stretched master key of the user. */
    val masterKey: BitwardenSymmetricKey = BitwardenSymmetricKey.of(
        base64Service.decode(user.key.encryptionKeyBase64) +
            base64Service.decode(user.key.macKeyBase64),
    )

    private val organizationKeys = mutableMapOf<String, BitwardenSymmetricKey>()

    /** The keys of the user with those of the fixture's [profile]. */
    val crypto: BitwardenAccountCrypto get() = cryptoOf(profile)

    /** Lets the fixture encrypt with the key of an organization. */
    fun addOrganizationKey(
        id: String,
        keyData: ByteArray,
    ) {
        organizationKeys[id] = BitwardenSymmetricKey.of(keyData)
    }

    /**
     * The keys of the user with those of [profile]. The server may send a
     * profile other than the one the fixture was created with, such as the
     * one of the account after an upgrade.
     */
    fun cryptoOf(profile: ProfileEntity): BitwardenAccountCrypto {
        val userKey = codec
            .open(profile.key, masterKey, NativeBitwardenContentFormat.SYMMETRIC_KEY)
            .let(BitwardenSymmetricKey::of)
        val privateKey = codec
            .open(profile.requireWrappedPrivateKey(), userKey, NativeBitwardenContentFormat.PKCS8_PRIVATE_KEY)
            .let(::AsymmetricCryptoKey)
        return BitwardenAccountCrypto(
            codec = codec,
            keyring = BitwardenKeyring(
                userKey = userKey,
                privateKey = privateKey,
                organizationKeys = organizationKeys.toMap(),
                securityVersion = null,
            ),
        )
    }

    /** Saves a local cipher, in the place of the one with its id. */
    fun insertLocal(cipher: BitwardenCipher) {
        database.cipherQueries.insert(
            cipherId = cipher.cipherId,
            accountId = cipher.accountId,
            folderId = cipher.folderId,
            data = cipher,
            updatedAt = cipher.revisionDate,
        )
    }

    /** Saves a local folder, in the place of the one with its id. */
    fun insertLocal(folder: BitwardenFolder) {
        database.folderQueries.insert(
            folderId = folder.folderId,
            accountId = folder.accountId,
            data = folder,
        )
    }

    fun savedFolders(): List<BitwardenFolder> =
        database.folderQueries.getByAccountId(ACCOUNT_ID).executeAsList().map { it.data_ }

    fun savedCiphers(): List<BitwardenCipher> =
        database.cipherQueries.getByAccountId(ACCOUNT_ID).executeAsList().map { it.data_ }

    fun savedCipher(remoteId: String): BitwardenCipher =
        savedCiphers().single { it.service.remote?.id == remoteId }

    fun encryptUserString(value: String): String =
        codec.seal(
            plainText = value.encodeToByteArray(),
            key = crypto.keyring.userKey,
            contentFormat = NativeBitwardenContentFormat.UTF8,
        )

    fun decryptUserString(value: String): String =
        codec
            .open(value, crypto.keyring.userKey, NativeBitwardenContentFormat.UTF8)
            .decodeToString()

    fun encryptedCipherEntity(remoteId: String): CipherEntity =
        testCipher(
            localId = "cipher-local-ignored",
            remoteId = remoteId,
            localRevisionDate = T1,
            remoteRevisionDate = T1,
            attachments = emptyList(),
        )
            // Encrypt with the user key instead of an item key.
            .copy(keyBase64 = null)
            .toEncryptedCipherEntity(
                crypto = crypto,
                base64Service = base64Service,
            )

    /**
     * An item send of the user that copies [item], sealed with the key of
     * the send as the official clients seal it.
     */
    fun itemSendEntity(
        id: String,
        name: String,
        item: BitwardenCipher,
        revisionDate: Instant = T0,
    ): SendEntity = sealedItemSendEntity(
        codec = codec,
        cryptoGenerator = cryptoGenerator,
        userKey = crypto.keyring.userKey,
        id = id,
        name = name,
        item = item,
        revisionDate = revisionDate,
    )

    fun encryptOrganizationString(
        organizationId: String,
        value: String,
    ): String =
        codec.seal(
            plainText = value.encodeToByteArray(),
            key = crypto.keyring.keyFor(organizationId),
            contentFormat = NativeBitwardenContentFormat.UTF8,
        )

    fun organizationEntity(
        id: String,
        keyData: ByteArray,
        name: String,
    ): OrganizationEntity =
        OrganizationEntity(
            id = id,
            key =
                codec.seal(
                    plainText = keyData,
                    key = crypto.keyring.userKey,
                    contentFormat = NativeBitwardenContentFormat.SYMMETRIC_KEY,
                ),
            privateKey = null,
            name = name,
            avatarColor = null,
            status = OrganizationUserStatusTypeEntity.Confirmed,
            type = OrganizationUserTypeEntity.User,
            enabled = true,
        )

    fun savedUser(): BitwardenToken =
        database.accountQueries
            .getByAccountId(ACCOUNT_ID)
            .executeAsOne()
            .data_ as BitwardenToken
}

internal fun createFullSyncFixture(
    server: UploadTestServer,
    transformUser: (BitwardenToken) -> BitwardenToken = { it },
): FullSyncFixture {
    val database = createUploadTestDatabase()
    val cryptoGenerator = CryptoGeneratorJvm()
    val base64Service = Base64ServiceJvm()
    val cipherEncryptor = CipherEncryptorImpl(
        cryptoGenerator = cryptoGenerator,
        base64Service = base64Service,
    )
    val (createdUser, profile) = createUploadTestUserAndProfile(
        server = server,
        cipherEncryptor = cipherEncryptor,
        base64Service = base64Service,
    )
    val user = transformUser(createdUser)
    database.accountQueries.insert(
        accountId = user.id,
        data = user,
    )
    val logRepository = CapturingLogRepository()
    val sync = SyncByBitwardenTokenV2Impl(
        logRepository = logRepository,
        cipherEncryptor = cipherEncryptor,
        cryptoGenerator = cryptoGenerator,
        base64Service = base64Service,
        getPasswordStrength = UploadTestPasswordStrength,
        json = UploadTestServer.json,
        httpClientProvider = BitwardenHttpClientProvider { server.client },
        db = UploadTestVaultDatabaseManager(database),
        dbSyncer = DatabaseSyncer(cryptoGenerator),
        pendingUploadCoordinator = UploadTestPendingUploadCoordinator(),
        watchdog = UploadTestWatchdog,
        markBackupAsDirty = UploadTestMarkBackupAsDirty,
        gpgCertificateMaterialReconciler = NativeGpgCertificateMaterialReconciler,
    )
    return FullSyncFixture(
        sync = sync,
        database = database,
        user = user,
        profile = profile,
        base64Service = base64Service,
        logRepository = logRepository,
        cipherEncryptor = cipherEncryptor,
        cryptoGenerator = cryptoGenerator,
    )
}

internal class CapturingLogRepository : LogRepository {
    private val lock = Any()

    private val entries = mutableListOf<LogEntry>()

    fun messages(): List<String> = synchronized(lock) {
        entries.map { it.message }
    }

    override fun post(
        tag: String,
        message: String,
        level: LogLevel,
    ) {
        record(
            tag = tag,
            message = message,
            level = level,
        )
    }

    override suspend fun add(
        tag: String,
        message: String,
        level: LogLevel,
    ) {
        record(
            tag = tag,
            message = message,
            level = level,
        )
    }

    private fun record(
        tag: String,
        message: String,
        level: LogLevel,
    ) {
        synchronized(lock) {
            entries += LogEntry(
                tag = tag,
                message = message,
                level = level,
            )
        }
    }

    private data class LogEntry(
        val tag: String,
        val message: String,
        val level: LogLevel,
    )
}
