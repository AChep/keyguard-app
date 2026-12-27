package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.service.serialization.createApplicationJson
import com.artemchep.keyguard.core.store.bitwarden.OAuthAccount
import com.artemchep.keyguard.core.store.bitwarden.OAuthGrant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Instant
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class BackupModelsSerializationTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `local access token is optional serialized and redacted`() {
        val old = json.decodeFromString<BackupStoreConfig.Local>("""{"path":"/tmp/backup"}""")
        assertEquals(null, old.accessToken)
        val current = old.copy(
            accessToken = com.artemchep.keyguard.common.service.file.FileAccessToken("secret-bookmark"),
        )
        assertEquals(current, json.decodeFromString<BackupStoreConfig.Local>(json.encodeToString(current)))
        assertFalse(current.toString().contains("secret-bookmark"))
    }

    @Test
    fun `backup config can run without password`() {
        assertEquals(
            true,
            BackupConfig(
                enabled = true,
                store = BackupStoreConfig.Local(
                    path = "/tmp/keyguard-backups",
                ),
                password = null,
            ).canRun(),
        )
        assertEquals(
            false,
            BackupConfig(
                enabled = true,
                store = BackupStoreConfig.Local(),
                password = Password("password"),
            ).canRun(),
        )
        assertEquals(
            true,
            BackupConfig(
                enabled = true,
                store = BackupStoreConfig.WebDav(
                    url = "https://example.com/dav/",
                ),
            ).canRun(),
        )
        assertEquals(
            false,
            BackupConfig(
                enabled = true,
                store = BackupStoreConfig.WebDav(
                    url = "",
                ),
            ).canRun(),
        )
    }

    @Test
    fun `backup config network requirement follows store and attachments`() {
        assertEquals(
            false,
            BackupConfig(
                store = BackupStoreConfig.Local(),
                includeAttachments = false,
            ).requiresNetwork(),
        )
        assertEquals(
            true,
            BackupConfig(
                store = BackupStoreConfig.Local(),
                includeAttachments = true,
            ).requiresNetwork(),
        )
        assertEquals(
            true,
            BackupConfig(
                store = BackupStoreConfig.WebDav(),
                includeAttachments = false,
            ).requiresNetwork(),
        )
    }

    @Test
    fun `backup config password round trips as json string`() {
        val model = BackupConfig(
            enabled = true,
            store = BackupStoreConfig.Local(
                path = "/tmp/keyguard-backups",
            ),
            password = Password("super-secret"),
        )
        val encoded = json.encodeToString(model)
        val passwordElement = json.parseToJsonElement(encoded)
            .jsonObject
            .getValue("password")
            .jsonPrimitive

        assertEquals(true, passwordElement.isString)
        assertEquals("super-secret", passwordElement.content)
        assertEquals(
            model,
            json.decodeFromString<BackupConfig>(encoded),
        )
    }

    @Test
    fun `backup config web dav settings round trip through json`() {
        val model = BackupConfig(
            enabled = true,
            store = BackupStoreConfig.WebDav(
                url = "https://example.com/dav/",
                username = "alice",
                password = Password("secret"),
            ),
        )
        val encoded = json.encodeToString(model)
        val root = json.parseToJsonElement(encoded)
            .jsonObject
        val store = root
            .getValue("store")
            .jsonObject

        assertEquals("web_dav", store.getValue("type").jsonPrimitive.content)
        assertEquals("https://example.com/dav/", store.getValue("url").jsonPrimitive.content)
        assertEquals(
            "secret",
            store
                .getValue("password")
                .jsonPrimitive
                .content,
        )
        assertEquals(
            model,
            json.decodeFromString<BackupConfig>(encoded),
        )
    }

    @Test
    fun `backup config never clear retention round trips through json`() {
        val model = BackupConfig(
            enabled = true,
            store = BackupStoreConfig.Local(
                path = "/tmp/keyguard-backups",
            ),
            retention = BackupRetention(
                maxSnapshots = BackupRetention.NEVER_CLEAR_MAX_SNAPSHOTS,
            ),
        )
        val encoded = json.encodeToString(model)
        val root = json.parseToJsonElement(encoded)
            .jsonObject

        // The saved settings hold this number.
        assertEquals(
            "0",
            root
                .getValue("retention")
                .jsonObject
                .getValue("maxSnapshots")
                .jsonPrimitive
                .content,
        )
        assertEquals(
            model,
            json.decodeFromString<BackupConfig>(encoded),
        )
    }

    @Test
    fun `backup password toString is redacted`() {
        val secret = "super-secret"
        val password = Password(secret)
        val webDavPassword = Password(secret)
        val config = BackupConfig(
            enabled = true,
            store = BackupStoreConfig.WebDav(
                url = "https://example.com/dav/",
                username = "alice",
                password = webDavPassword,
            ),
            password = password,
        )

        assertFalse(password.toString().contains(secret))
        assertFalse(webDavPassword.toString().contains(secret))
        assertFalse(config.toString().contains(secret))
    }

    @Test
    fun `repository metadata round trips through json`() {
        val model = BackupRepositoryMetadata(
            formatVersion = 1,
            repoId = "repo-1",
            createdAt = Instant.fromEpochMilliseconds(1L),
            app = "keyguard",
            features = listOf(
                "encrypted-zip-metadata",
                "generational-index-zips",
                "authoritative-index",
                "index-snapshot-catalog",
                "index-object-keys",
                "snapshot-vault-json",
                "attachment-blob-zips",
                "random-blob-ids",
            ),
            crypto = BackupRepositoryCrypto(
                archive = "zip-aes-256",
                objectArchive = "zip-aes-256",
                indexArchive = null,
                attachmentFingerprint = "hmac-sha256",
            ),
            layout = BackupRepositoryLayout(
                repo = "repo.zip",
                indexes = "indexes/",
                snapshots = "snapshots/",
                blobs = "blobs/",
            ),
            keys = null,
        )

        // The app omits default values, so the defaults are part of the format.
        assertStoredAs(
            expected = """
            {
              "repoId": "repo-1",
              "createdAt": "1970-01-01T00:00:00.001Z"
            }
            """,
            model = model,
        )
    }

    @Test
    fun `age repository metadata round trips through json`() {
        val features = listOf(
            "generational-index-zips",
            "authoritative-index",
            "index-snapshot-catalog",
            "index-object-keys",
            "snapshot-vault-json",
            "attachment-blob-zips",
            "random-blob-ids",
            "age-encrypted-metadata",
            "age-index-key",
        )
        val model = BackupRepositoryMetadata(
            formatVersion = 2,
            repoId = "repo-1",
            createdAt = Instant.fromEpochMilliseconds(1L),
            features = features,
            crypto = BackupRepositoryCrypto(
                archive = "zip-age-scrypt",
                objectArchive = "zip-aes-256",
                indexArchive = "zip-age-x25519",
            ),
            layout = BackupRepositoryLayout(
                repo = "repo.zip.age",
            ),
            keys = BackupRepositoryKeys(
                index = BackupSecretKey("AGE-SECRET-KEY-1TEST"),
            ),
        )

        assertStoredAs(
            expected = """
            {
              "formatVersion": 2,
              "repoId": "repo-1",
              "createdAt": "1970-01-01T00:00:00.001Z",
              "features": [
                "generational-index-zips",
                "authoritative-index",
                "index-snapshot-catalog",
                "index-object-keys",
                "snapshot-vault-json",
                "attachment-blob-zips",
                "random-blob-ids",
                "age-encrypted-metadata",
                "age-index-key"
              ],
              "crypto": {
                "archive": "zip-age-scrypt",
                "indexArchive": "zip-age-x25519"
              },
              "layout": {
                "repo": "repo.zip.age"
              },
              "keys": {
                "index": "AGE-SECRET-KEY-1TEST"
              }
            }
            """,
            model = model,
        )
    }

    @Test
    fun `index round trips through json`() {
        val now = Instant.fromEpochMilliseconds(2L)
        val snapshotEncryption = BackupObjectEncryption(
            method = BackupObjectEncryptionMethod.ZipAes256,
            keyBase64 = "snapshot-key",
        )
        val blobEncryption = BackupObjectEncryption(
            method = BackupObjectEncryptionMethod.ZipAes256,
            keyBase64 = "blob-key",
        )
        val model = BackupIndex(
            indexId = "index-1",
            generation = 7L,
            parentIndexIds = setOf("index-0"),
            updatedAt = now,
            snapshots = mapOf(
                "snapshot-1" to BackupIndexSnapshot(
                    path = "snapshots/snapshot-1.zip",
                    createdAt = now,
                    vaultSize = 123L,
                    blobIds = setOf("blob-1"),
                    encryption = snapshotEncryption,
                    stats = BackupSnapshotStats(
                        cipherCount = 5,
                        attachmentCount = 4,
                        skippedAttachmentCount = 3,
                        newBlobCount = 2,
                        reusedBlobCount = 1,
                    ),
                ),
            ),
            attachments = mapOf(
                "fingerprint-1" to BackupIndexAttachment(
                    blobId = "blob-1",
                    plainSize = 12L,
                    createdAt = Instant.fromEpochMilliseconds(3L),
                    lastSeenAt = Instant.fromEpochMilliseconds(4L),
                ),
            ),
            blobs = mapOf(
                "blob-1" to BackupIndexBlob(
                    path = "blobs/bl/ob/blob-1.zip",
                    plainSize = 12L,
                    encryptedSize = 34L,
                    createdAt = Instant.fromEpochMilliseconds(5L),
                    lastSeenAt = Instant.fromEpochMilliseconds(6L),
                    lastValidatedAt = Instant.fromEpochMilliseconds(7L),
                    encryption = blobEncryption,
                ),
            ),
        )

        assertStoredAs(
            expected = """
            {
              "indexId": "index-1",
              "generation": 7,
              "parentIndexIds": ["index-0"],
              "updatedAt": "1970-01-01T00:00:00.002Z",
              "snapshots": {
                "snapshot-1": {
                  "path": "snapshots/snapshot-1.zip",
                  "createdAt": "1970-01-01T00:00:00.002Z",
                  "vaultSize": 123,
                  "blobIds": ["blob-1"],
                  "encryption": {
                    "method": "zip_aes_256",
                    "keyBase64": "snapshot-key"
                  },
                  "stats": {
                    "cipherCount": 5,
                    "attachmentCount": 4,
                    "skippedAttachmentCount": 3,
                    "newBlobCount": 2,
                    "reusedBlobCount": 1
                  }
                }
              },
              "attachments": {
                "fingerprint-1": {
                  "blobId": "blob-1",
                  "plainSize": 12,
                  "createdAt": "1970-01-01T00:00:00.003Z",
                  "lastSeenAt": "1970-01-01T00:00:00.004Z"
                }
              },
              "blobs": {
                "blob-1": {
                  "path": "blobs/bl/ob/blob-1.zip",
                  "plainSize": 12,
                  "encryptedSize": 34,
                  "createdAt": "1970-01-01T00:00:00.005Z",
                  "lastSeenAt": "1970-01-01T00:00:00.006Z",
                  "lastValidatedAt": "1970-01-01T00:00:00.007Z",
                  "encryption": {
                    "method": "zip_aes_256",
                    "keyBase64": "blob-key"
                  }
                }
              }
            }
            """,
            model = model,
        )
    }

    @Test
    fun `index blob decodes missing validation timestamp as null`() {
        val encoded = """
            {
              "blobs": {
                "blob-1": {
                  "path": "blobs/bl/ob/blob-1.zip",
                  "plainSize": 12,
                  "encryptedSize": 34,
                  "createdAt": "1970-01-01T00:00:00.002Z",
                  "lastSeenAt": "1970-01-01T00:00:00.002Z"
                }
              }
            }
        """.trimIndent()

        val model = json.decodeFromString<BackupIndex>(encoded)

        assertEquals(
            null,
            model.blobs.getValue("blob-1").lastValidatedAt,
        )
    }

    @Test
    fun `snapshot manifest round trips through json`() {
        val now = Instant.fromEpochMilliseconds(3L)
        val model = BackupSnapshotManifest(
            snapshotId = "snapshot-1",
            createdAt = now,
            options = BackupSnapshotOptions(
                includeAttachments = true,
            ),
            vault = BackupSnapshotVault(
                size = 123L,
            ),
            attachments = listOf(
                BackupSnapshotAttachment(
                    accountId = "account-1",
                    localCipherId = "local-cipher-1",
                    remoteCipherId = "remote-cipher-1",
                    attachmentId = "attachment-1",
                    fileName = "file.txt",
                    plainSize = 12L,
                    fingerprint = "fingerprint-1",
                    blobId = "blob-1",
                    blobPath = "blobs/bl/ob/blob-1.zip",
                    exportPath = "attachments/attachment-1/file.txt",
                ),
            ),
            stats = BackupSnapshotStats(
                cipherCount = 5,
                attachmentCount = 4,
                skippedAttachmentCount = 3,
                newBlobCount = 2,
                reusedBlobCount = 1,
            ),
        )

        assertStoredAs(
            expected = """
            {
              "snapshotId": "snapshot-1",
              "createdAt": "1970-01-01T00:00:00.003Z",
              "options": {
                "includeAttachments": true
              },
              "vault": {
                "size": 123
              },
              "attachments": [
                {
                  "accountId": "account-1",
                  "localCipherId": "local-cipher-1",
                  "remoteCipherId": "remote-cipher-1",
                  "attachmentId": "attachment-1",
                  "fileName": "file.txt",
                  "plainSize": 12,
                  "fingerprint": "fingerprint-1",
                  "blobId": "blob-1",
                  "blobPath": "blobs/bl/ob/blob-1.zip",
                  "exportPath": "attachments/attachment-1/file.txt"
                }
              ],
              "stats": {
                "cipherCount": 5,
                "attachmentCount": 4,
                "skippedAttachmentCount": 3,
                "newBlobCount": 2,
                "reusedBlobCount": 1
              }
            }
            """,
            model = model,
        )
    }

    @Test
    fun `backup status round trips with no current run`() {
        val model = BackupStatus(
            lastStartedAt = Instant.fromEpochMilliseconds(4L),
            lastFinishedAt = Instant.fromEpochMilliseconds(5L),
            lastSnapshotId = "snapshot-1",
            lastSkippedReason = "vault_locked",
            lastErrorMessage = "Storage unavailable",
            lastStats = BackupSnapshotStats(
                cipherCount = 5,
                attachmentCount = 4,
                skippedAttachmentCount = 3,
                newBlobCount = 2,
                reusedBlobCount = 1,
            ),
            changeGeneration = 3L,
            lastChangedAt = Instant.fromEpochMilliseconds(6L),
            lastSuccessfulBackupAt = Instant.fromEpochMilliseconds(7L),
            lastSuccessfulBackupChangeGeneration = 2L,
            repositoryEncryption = BackupRepositoryEncryption.ZipAes,
            currentRun = null,
        )

        assertStoredAs(
            expected = """
            {
              "lastStartedAt": "1970-01-01T00:00:00.004Z",
              "lastFinishedAt": "1970-01-01T00:00:00.005Z",
              "lastSnapshotId": "snapshot-1",
              "lastSkippedReason": "vault_locked",
              "lastErrorMessage": "Storage unavailable",
              "lastStats": {
                "cipherCount": 5,
                "attachmentCount": 4,
                "skippedAttachmentCount": 3,
                "newBlobCount": 2,
                "reusedBlobCount": 1
              },
              "changeGeneration": 3,
              "lastChangedAt": "1970-01-01T00:00:00.006Z",
              "lastSuccessfulBackupAt": "1970-01-01T00:00:00.007Z",
              "lastSuccessfulBackupChangeGeneration": 2,
              "repositoryEncryption": "zip_aes"
            }
            """,
            model = model,
        )
    }

    @Test
    fun `old backup status json decodes with no current run`() {
        val model = json.decodeFromString<BackupStatus>(
            """
            {
              "lastSkippedReason": "vault_locked"
            }
            """.trimIndent(),
        )

        assertEquals("vault_locked", model.lastSkippedReason)
        assertEquals(null, model.currentRun)
    }

    @Test
    fun `legacy backup status json decodes with missing optional fields`() {
        val model = json.decodeFromString<BackupStatus>(
            """
            {
              "lastStartedAt": "1970-01-01T00:00:00.004Z",
              "lastFinishedAt": "1970-01-01T00:00:00.005Z",
              "lastSnapshotId": "snapshot-1"
            }
            """.trimIndent(),
        )

        assertEquals(Instant.fromEpochMilliseconds(4L), model.lastStartedAt)
        assertEquals(Instant.fromEpochMilliseconds(5L), model.lastFinishedAt)
        assertEquals("snapshot-1", model.lastSnapshotId)
        assertEquals(null, model.lastSkippedReason)
        assertEquals(null, model.lastErrorMessage)
        assertEquals(null, model.lastStats)
        assertEquals(0L, model.changeGeneration)
        assertEquals(null, model.lastChangedAt)
        assertEquals(null, model.lastSuccessfulBackupAt)
        assertEquals(0L, model.lastSuccessfulBackupChangeGeneration)
        assertEquals(null, model.currentRun)
    }

    @Test
    fun `s3 store round trips sanitizes and redacts the secret`() {
        val store = BackupStoreConfig.S3(
            endpoint = " https://minio.lan:9000/ ",
            region = " ",
            bucket = " backups ",
            prefix = "/keyguard//daily",
            accessKeyId = " AKID ",
            secretAccessKey = Password("top-secret"),
            pathStyle = false,
        )
        val encoded = json.encodeToString<BackupStoreConfig>(store)
        assertEquals("s3", json.parseToJsonElement(encoded).jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals(store, json.decodeFromString<BackupStoreConfig>(encoded))
        assertFalse(store.toString().contains("top-secret"))

        val sanitized = BackupConfig(store = store).sanitized().store
        assertEquals(
            BackupStoreConfig.S3(
                endpoint = "https://minio.lan:9000",
                region = null,
                bucket = "backups",
                prefix = "keyguard/daily/",
                accessKeyId = "AKID",
                secretAccessKey = Password("top-secret"),
                pathStyle = false,
            ),
            sanitized,
        )
        assertEquals(BackupStoreKind.S3, sanitized.kind)
        assertEquals(true, BackupConfig(enabled = true, store = sanitized).canRun())
        assertEquals(false, BackupConfig(enabled = true, store = BackupStoreConfig.S3(bucket = "backups")).canRun())
    }

    @Test
    fun `google drive store round trips and redacts the refresh token`() {
        val store = BackupStoreConfig.GoogleDrive(
            account = OAuthAccount(
                providerAccountId = "p1",
                email = "user@example.com",
                grant = OAuthGrant.RefreshToken(
                    clientId = "client1",
                    refreshToken = Password("refresh-secret"),
                ),
                scopes = setOf("https://www.googleapis.com/auth/drive.file"),
            ),
            folderId = "folder1",
            folderName = "Keyguard backups",
        )
        val encoded = json.encodeToString<BackupStoreConfig>(store)

        assertEquals("google_drive", json.parseToJsonElement(encoded).jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals(store, json.decodeFromString<BackupStoreConfig>(encoded))
        assertFalse(store.toString().contains("refresh-secret"))
        assertEquals(store, BackupConfig(store = store).sanitized().store)
        assertEquals(BackupStoreKind.GoogleDrive, store.kind)
        assertEquals(true, BackupConfig(enabled = true, store = store).canRun())
        assertEquals(true, BackupConfig(enabled = true, store = store).requiresNetwork())
        val signedOut = BackupStoreConfig.GoogleDrive(folderId = "folder1")
        assertEquals(false, BackupConfig(enabled = true, store = signedOut).canRun())
    }

    /** Reads and writes [model] with the settings of the app, as existing backups and settings have it. */
    private inline fun <reified T> assertStoredAs(expected: String, model: T) {
        val appJson = createApplicationJson()
        assertEquals(model, appJson.decodeFromString<T>(expected))
        assertEquals(
            appJson.parseToJsonElement(expected),
            appJson.parseToJsonElement(appJson.encodeToString(model)),
        )
    }
}
