package com.artemchep.keyguard.provider.bitwarden.sync.v2

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.provider.bitwarden.entity.CollectionEntity
import com.artemchep.keyguard.provider.bitwarden.entity.FolderEntity
import io.ktor.http.HttpMethod
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class SyncByBitwardenTokenV2IntegrationTest {
    @Test
    fun `full sync orchestrates folders ciphers collections organizations and sends in one run`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-all-entities"
        val fixture = createFullSyncFixture(server)
        val organizationKey = ByteArray(64) { index -> (index + 31).toByte() }
        val organization =
            fixture.organizationEntity(
                id = "organization-remote-1",
                keyData = organizationKey,
                name = "Engineering",
            )
        fixture.addOrganizationKey(
            id = organization.id,
            keyData = organizationKey,
        )
        server.profile = fixture.profile.copy(organizations = listOf(organization))
        server.seedFolder(
            FolderEntity(
                id = "folder-remote-1",
                name = fixture.encryptUserString("Remote folder"),
                revisionDate = T1,
            ),
        )
        server.seedCollection(
            CollectionEntity(
                id = "collection-remote-1",
                organizationId = organization.id,
                name = fixture.encryptOrganizationString(
                    organizationId = organization.id,
                    value = "Engineering vault",
                ),
                externalId = null,
                readOnly = true,
                hidePasswords = false,
            ),
        )

        fixture.sync.invoke(fixture.user).invoke()

        val logMessages = fixture.logRepository.messages()
        assertTrue(
            listOf(
                "Syncing folder entities.",
                "Syncing cipher entities.",
                "Syncing collection entities.",
                "Syncing organization entities.",
                "Syncing send entities.",
            ).all { it in logMessages },
        )
        assertTrue(logMessages.any { it.contains("sync_response_received account_id=$ACCOUNT_ID") })
        assertTrue(logMessages.any { it.contains("entity_plan_built entity=folders") })
        assertTrue(logMessages.any { it.contains("entity_plan_built entity=ciphers") })
        assertEquals(
            listOf(HttpMethod.Get to "/api/accounts/revision-date", HttpMethod.Get to "/api/sync"),
            server.requests.map { it.method to it.path },
        )
        assertEquals(
            listOf("no-cache, no-store", "no-cache, no-store"),
            server.requests
                .filter { it.path == "/api/accounts/revision-date" || it.path == "/api/sync" }
                .map { it.cacheControl },
        )
        assertEquals(
            listOf("Remote folder"),
            fixture.database.folderQueries
                .getByAccountId(ACCOUNT_ID)
                .executeAsList()
                .map { it.data_.name },
        )
        assertEquals(
            listOf("Engineering vault"),
            fixture.database.collectionQueries
                .getByAccountId(ACCOUNT_ID)
                .executeAsList()
                .map { it.data_.name },
        )
        val savedOrganization =
            fixture.database.organizationQueries
                .getByAccountId(ACCOUNT_ID)
                .executeAsList()
                .single()
                .data_
        assertEquals("Engineering", savedOrganization.name)
        assertEquals(fixture.base64Service.encodeToString(organizationKey), savedOrganization.keyBase64)
        val meta =
            fixture.database.metaQueries
                .getByAccountId(ACCOUNT_ID)
                .executeAsOne()
                .data_
        assertIs<BitwardenMeta.LastSyncResult.Success>(meta.lastSyncResult)
        assertEquals("rev-all-entities", meta.lastServerRevisionDate)
    }

    @Test
    fun `full sync resolves cipher folder references to local folders and converges`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-foldered-ciphers-1"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        server.seedFolder(
            FolderEntity(
                id = "folder-remote-1",
                name = fixture.encryptUserString("Remote folder"),
                revisionDate = T1,
            ),
        )
        server.seedCipher(
            fixture.encryptedCipherEntity(remoteId = "cipher-remote-1")
                .copy(folderId = "folder-remote-1"),
        )
        server.seedCipher(
            fixture.encryptedCipherEntity(remoteId = "cipher-remote-2")
                .copy(folderId = "folder-remote-missing"),
        )

        fixture.sync.invoke(fixture.user).invoke()

        val localFolder =
            fixture.database.folderQueries
                .getByAccountId(ACCOUNT_ID)
                .executeAsList()
                .single()
                .data_
        assertEquals("folder-remote-1", localFolder.service.remote?.id)
        assertNotEquals("folder-remote-1", localFolder.folderId)
        val ciphersByRemoteId =
            fixture.database.cipherQueries
                .getByAccountId(ACCOUNT_ID)
                .executeAsList()
                .map { it.data_ }
                .associateBy { it.service.remote?.id }
        assertEquals(
            localFolder.folderId,
            ciphersByRemoteId.getValue("cipher-remote-1").folderId,
        )
        assertNull(ciphersByRemoteId.getValue("cipher-remote-2").folderId)

        // A repeated sync with unchanged server content must not plan
        // any cipher work: an unresolvable server folder reference used
        // to re-trigger a local refresh on every sync.
        server.revisionDate = "rev-foldered-ciphers-2"
        fixture.sync.invoke(fixture.user).invoke()

        val cipherPlans =
            fixture.logRepository.messages()
                .filter { it.contains("entity_plan_built entity=ciphers") }
        assertEquals(2, cipherPlans.size)
        assertTrue(
            cipherPlans.last().contains("total_actions=0"),
            "Expected a no-op cipher plan, got: ${cipherPlans.last()}",
        )
    }

    @Test
    fun `sync skips unknown cipher types and preserves existing local copies`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-unknown-ciphers"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        val preservedCipher =
            testCipher(
                localId = "cipher-local-preserved",
                remoteId = "cipher-unknown-existing",
                localRevisionDate = T0,
                remoteRevisionDate = T0,
                attachments = emptyList(),
            ).copy(
                name = "Preserved Cipher",
                notes = "Local content",
            )
        fixture.database.cipherQueries.insert(
            cipherId = preservedCipher.cipherId,
            accountId = preservedCipher.accountId,
            folderId = preservedCipher.folderId,
            data = preservedCipher,
            updatedAt = preservedCipher.revisionDate,
        )
        val profileJson = UploadTestServer.json.encodeToString(server.profile)
        server.syncResponseOverride =
            """
            {
              "profile": $profileJson,
              "folders": [],
              "ciphers": [
                {
                  "id": "cipher-unknown-new",
                  "type": 999,
                  "revisionDate": "2024-01-01T00:00:01Z",
                  "name": "Ignored new cipher"
                },
                {
                  "id": "cipher-unknown-existing",
                  "type": 999,
                  "revisionDate": "2024-01-01T00:00:02Z",
                  "name": "Ignored existing cipher"
                }
              ],
              "collections": [],
              "sends": []
            }
            """.trimIndent()

        fixture.sync.invoke(fixture.user).invoke()

        assertEquals(
            listOf(HttpMethod.Get to "/api/accounts/revision-date", HttpMethod.Get to "/api/sync"),
            server.requests.map { it.method to it.path },
        )
        val savedCiphers =
            fixture.database.cipherQueries
                .getByAccountId(ACCOUNT_ID)
                .executeAsList()
                .map { it.data_ }
        assertEquals(listOf("cipher-local-preserved"), savedCiphers.map { it.cipherId })
        val savedCipher = savedCiphers.single()
        assertEquals("Preserved Cipher", savedCipher.name)
        assertEquals("Local content", savedCipher.notes)
        assertEquals("cipher-unknown-existing", savedCipher.service.remote?.id)

        val logMessages = fixture.logRepository.messages()
        assertTrue(
            logMessages.any { message ->
                message.contains("unknown_cipher_types_skipped") &&
                    message.contains("count=2") &&
                    message.contains("cipher-unknown-existing") &&
                    message.contains("cipher-unknown-new")
            },
        )
        assertTrue(
            logMessages.any { message ->
                message.contains("entity_plan_built entity=ciphers") &&
                    message.contains("local_count=0") &&
                    message.contains("server_count=0") &&
                    message.contains("total_actions=0")
            },
        )
    }

    @Test
    fun `sync skips unknown send types and preserves existing local copies`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-unknown-sends"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        val preservedSend =
            testSend(
                localId = "send-local-preserved",
                remoteId = "send-unknown-existing",
                localRevisionDate = T0,
                remoteRevisionDate = T0,
                file = BitwardenSend.File(
                    id = "unused",
                    fileName = "unused",
                ),
            ).copy(
                name = "Preserved Send",
                type = BitwardenSend.Type.Text,
                file = null,
                text = BitwardenSend.Text(text = "Local content"),
            )
        fixture.database.sendQueries.insert(
            accountId = preservedSend.accountId,
            sendId = preservedSend.sendId,
            data = preservedSend,
        )
        server.syncResponseOverride = unknownSendsSyncResponse(
            profileJson = UploadTestServer.json.encodeToString(server.profile),
        )

        fixture.sync.invoke(fixture.user).invoke()

        assertEquals(
            listOf(HttpMethod.Get to "/api/accounts/revision-date", HttpMethod.Get to "/api/sync"),
            server.requests.map { it.method to it.path },
        )
        val savedSends =
            fixture.database.sendQueries
                .getByAccountId(ACCOUNT_ID)
                .executeAsList()
                .map { it.data_ }
        assertEquals(listOf(preservedSend), savedSends)

        val logMessages = fixture.logRepository.messages()
        assertTrue(
            logMessages.any { message ->
                message.contains("unknown_send_types_skipped") &&
                    message.contains("count=2") &&
                    message.contains("send-unknown-existing") &&
                    message.contains("send-unknown-new")
            },
        )
        assertTrue(
            logMessages.any { message ->
                message.contains("entity_plan_built entity=sends") &&
                    message.contains("local_count=0") &&
                    message.contains("server_count=0") &&
                    message.contains("total_actions=0")
            },
        )
    }

    @Test
    fun `sync stores item sends with their item and never pushes them`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-item-sends"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        val item = sharedLogin()
        val readable = fixture.itemSendEntity(
            id = "send-item",
            name = "Readable item send",
            item = item,
        )
        val unreadable = fixture.itemSendEntity(
            id = "send-item-unreadable",
            name = "Unreadable item send",
            item = item,
        ).let { entity ->
            entity.copy(
                data = entity.data?.copy(
                    data = JsonPrimitive("""{"format_version":99}"""),
                ),
            )
        }
        server.seedSend(readable)
        server.seedSend(unreadable)

        fixture.sync.invoke(fixture.user).invoke()
        // A second sync finds nothing to change.
        server.revisionDate = "rev-item-sends-2"
        fixture.sync.invoke(fixture.user).invoke()

        assertTrue(server.requests.all { it.method == HttpMethod.Get })
        val savedSends =
            fixture.database.sendQueries
                .getByAccountId(ACCOUNT_ID)
                .executeAsList()
                .map { it.data_ }
                .associateBy { it.service.remote?.id }
        val savedReadable = savedSends.getValue("send-item")
        assertEquals(BitwardenSend.Type.Item, savedReadable.type)
        assertEquals("Readable item send", savedReadable.name)
        assertEquals("cipher-shared", savedReadable.item?.itemId)
        assertEquals("Shared login", savedReadable.item?.cipher?.name)
        assertEquals("shared-password", savedReadable.item?.cipher?.login?.password)
        val savedUnreadable = savedSends.getValue("send-item-unreadable")
        assertEquals(BitwardenSend.Type.Item, savedUnreadable.type)
        assertEquals("Unreadable item send", savedUnreadable.name)
        assertEquals("cipher-shared", savedUnreadable.item?.itemId)
        assertNull(savedUnreadable.item?.cipher)
    }

    @Test
    fun `a locally changed item send is never pushed`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-item-send-changed"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        server.seedSend(
            fixture.itemSendEntity(
                id = "send-item",
                name = "Item send",
                item = sharedLogin(),
            ),
        )
        fixture.sync.invoke(fixture.user).invoke()
        val synced = fixture.database.sendQueries
            .getByAccountId(ACCOUNT_ID)
            .executeAsList()
            .single()
            .data_
        // A local change makes the sync push the send.
        val changed = synced.copy(
            revisionDate = T1,
            name = "Changed locally",
        )
        fixture.database.sendQueries.insert(
            accountId = changed.accountId,
            sendId = changed.sendId,
            data = changed,
        )
        server.requests.clear()

        server.revisionDate = "rev-item-send-changed-2"
        // The refused push fails the sync, nothing reaches the server.
        assertFailsWith<IllegalStateException> {
            fixture.sync.invoke(fixture.user).invoke()
        }

        assertTrue(server.requests.all { it.method == HttpMethod.Get })
        val saved = fixture.database.sendQueries
            .getByAccountId(ACCOUNT_ID)
            .executeAsList()
            .single()
            .data_
        assertEquals(synced.item, saved.item)
        // The sync tried to push the send, and the guard refused it.
        assertTrue(saved.service.error != null)
    }

    @Test
    fun `expired access token is refreshed before sync requests`() = runTest {
        val server = UploadTestServer()
        server.refreshedAccessToken = "access-token-refreshed-before-sync"
        val fixture =
            createFullSyncFixture(server) { user ->
                user.copy(
                    token =
                        requireNotNull(user.token).copy(
                            accessToken = "access-token-expired",
                            refreshToken = "refresh-token-expired",
                            expirationDate = Instant.parse("2000-01-01T00:00:00Z"),
                        ),
                )
            }
        server.profile = fixture.profile

        fixture.sync.invoke(fixture.user).invoke()

        assertEquals(
            listOf(
                HttpMethod.Post to "/identity/connect/token",
                HttpMethod.Get to "/api/accounts/revision-date",
                HttpMethod.Get to "/api/sync",
            ),
            server.requests.map { it.method to it.path },
        )
        assertEquals(
            listOf(
                "Bearer ${server.refreshedAccessToken}",
                "Bearer ${server.refreshedAccessToken}",
            ),
            server.requests
                .filter { it.path != "/identity/connect/token" }
                .map { it.authorization },
        )
        assertEquals(server.refreshedAccessToken, fixture.savedUser().token?.accessToken)
    }

    @Test
    fun `unauthorized response during sync refreshes token and retries full sync`() = runTest {
        val server = UploadTestServer()
        server.refreshedAccessToken = "access-token-refreshed-after-401"
        server.syncUnauthorizedTokens += "access-token-stale"
        val fixture =
            createFullSyncFixture(server) { user ->
                user.copy(
                    token =
                        requireNotNull(user.token).copy(
                            accessToken = "access-token-stale",
                            refreshToken = "refresh-token-stale",
                        ),
                )
            }
        server.profile = fixture.profile

        fixture.sync.invoke(fixture.user).invoke()

        assertEquals(
            listOf(
                HttpMethod.Get to "/api/accounts/revision-date",
                HttpMethod.Get to "/api/sync",
                HttpMethod.Post to "/identity/connect/token",
                HttpMethod.Get to "/api/accounts/revision-date",
                HttpMethod.Get to "/api/sync",
            ),
            server.requests.map { it.method to it.path },
        )
        assertEquals(
            listOf(
                "Bearer access-token-stale",
                "Bearer ${server.refreshedAccessToken}",
            ),
            server.requests
                .filter { it.path == "/api/sync" }
                .map { it.authorization },
        )
        assertEquals(server.refreshedAccessToken, fixture.savedUser().token?.accessToken)
    }
}

/** A login that an item send copies. */
private fun sharedLogin() = BitwardenCipher(
    accountId = ACCOUNT_ID,
    cipherId = "cipher-shared",
    revisionDate = T0,
    service = BitwardenService(),
    name = "Shared login",
    notes = "Shared notes",
    favorite = false,
    reprompt = BitwardenCipher.RepromptType.None,
    type = BitwardenCipher.Type.Login,
    login = BitwardenCipher.Login(
        username = "shared-user",
        password = "shared-password",
        uris = emptyList(),
    ),
)

/**
 * A sync response with two Sends of types from the future.
 */
private fun unknownSendsSyncResponse(
    profileJson: String,
) = """
    {
      "profile": $profileJson,
      "folders": [],
      "ciphers": [],
      "collections": [],
      "sends": [
        {
          "id": "send-unknown-new",
          "accessId": "access-send-unknown-new",
          "type": 998,
          "authType": 0,
          "name": "Ignored new send",
          "data": {
            "encryptionVersion": 1,
            "data": "sealed",
            "metadata": { "itemId": "cipher-1" }
          },
          "key": "send-key",
          "accessCount": 0,
          "emails": "a@example.com",
          "disabled": false,
          "revisionDate": "2024-01-01T00:00:01Z",
          "deletionDate": "2024-01-08T00:00:00Z"
        },
        {
          "id": "send-unknown-existing",
          "accessId": "access-send-unknown-existing",
          "type": 999,
          "name": "Ignored existing send",
          "key": "send-key",
          "accessCount": 0,
          "disabled": false,
          "revisionDate": "2024-01-01T00:00:02Z",
          "deletionDate": "2024-01-08T00:00:00Z"
        }
      ]
    }
""".trimIndent()
