package com.artemchep.keyguard.common.service.serialization

import com.artemchep.keyguard.common.service.gpmprivapps.PrivilegedAppListEntity
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.ServiceToken
import kotlinx.serialization.encodeToString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull

class ApplicationJsonTest {
    private val json = createApplicationJson()

    @Test
    fun `legacy attachments without a discriminator remain readable`() {
        val attachment = json.decodeFromString<BitwardenCipher.Attachment>(
            """{id:legacy,url:null,fileName:file,size:12,ignored:true}""",
        )
        assertEquals(BitwardenCipher.Attachment.Remote("legacy", null, "file", size = 12), attachment)
    }

    @Test
    fun `local and remote attachments retain their discriminator`() {
        val attachments = mapOf<String, BitwardenCipher.Attachment>(
            """{"type":"remote","id":"1","url":"https://example.com","fileName":"remote.txt","size":12}""" to
                BitwardenCipher.Attachment.Remote("1", "https://example.com", "remote.txt", size = 12),
            """{"type":"local","id":"2","url":"file:///local.txt","fileName":"local.txt"}""" to
                BitwardenCipher.Attachment.Local("2", "file:///local.txt", "local.txt"),
        )
        attachments.forEach { (stored, attachment) ->
            assertEquals(attachment, json.decodeFromString<BitwardenCipher.Attachment>(stored))
            // An unknown discriminator reads as a remote attachment, so
            // reading alone does not pin the name of that one.
            val encoded = json.encodeToString<BitwardenCipher.Attachment>(attachment)
            assertEquals(json.parseToJsonElement(stored), json.parseToJsonElement(encoded))
        }
    }

    @Test
    fun `legacy accounts fall back to Bitwarden and coerce unknown regions`() {
        val account = json.decodeFromString<ServiceToken>(
            """{
                "id":"legacy",
                "key":{"masterKeyBase64":"a","passwordKeyBase64":"b","encryptionKeyBase64":"c","macKeyBase64":"d"},
                "user":{"email":"user@example.com"},
                "env":{"region":"future-region"},
                "ignored":true
            }""",
        )
        assertIs<BitwardenToken>(account)
        assertEquals("legacy", account.id)
        assertEquals(BitwardenToken.Environment.Region.US, account.env.region)
        assertEquals(account, json.decodeFromString<ServiceToken>(json.encodeToString<ServiceToken>(account)))
    }

    @Test
    fun `sync metadata accepts legacy records and round trips KeePass data`() {
        val legacy = json.decodeFromString<BitwardenMeta>(
            """{"accountId":"legacy","lastSyncResult":{"type":"success"}}""",
        )
        assertEquals(BitwardenMeta(accountId = "legacy", lastSyncResult = BitwardenMeta.LastSyncResult.Success), legacy)

        val updated = legacy.copy(providerData = BitwardenMeta.ProviderData.KeePass(databaseSizeBytes = 4_294_967_296L))
        assertEquals(updated, json.decodeFromString<BitwardenMeta>(json.encodeToString(updated)))
    }

    @Test
    fun `KeePass accounts retain their type and legacy location migration`() {
        val account: ServiceToken = KeePassToken(
            id = "keepass",
            key = KeePassToken.Key(passwordBase64 = "password"),
            files = KeePassToken.Files(databaseUri = "file:///vault.kdbx"),
        )
        assertEquals(account, json.decodeFromString<ServiceToken>(json.encodeToString(account)))

        // Stored before the `database` field existed.
        val legacy = json.decodeFromString<ServiceToken>(
            """{
                "__type":"keepass",
                "id":"legacy",
                "key":{"passwordBase64":"password"},
                "files":{"databaseUri":"file:///dir/vault.kdbx"}
            }""",
        )
        assertIs<KeePassToken>(legacy)
        val database = KeePassToken.Database(
            fileName = "vault.kdbx",
            location = FileLocation.Local(uri = "file:///dir/vault.kdbx", displayName = "vault.kdbx"),
        )
        assertEquals(database, legacy.database)
    }

    @Test
    fun `accounts with a discriminator read as their kind`() {
        val bitwarden = json.decodeFromString<ServiceToken>(
            """{
                "__type":"bitwarden",
                "id":"bitwarden",
                "key":{"masterKeyBase64":"a","passwordKeyBase64":"b","encryptionKeyBase64":"c","macKeyBase64":"d"},
                "user":{"email":"user@example.com"},
                "env":{}
            }""",
        )
        assertIs<BitwardenToken>(bitwarden)
        assertEquals("bitwarden", bitwarden.id)

        val keePass = json.decodeFromString<ServiceToken>(
            """{
                "__type":"keepass",
                "id":"keepass",
                "key":{"passwordBase64":"password"},
                "database":{"fileName":"vault.kdbx","location":{"__type":"local","uri":"file:///vault.kdbx","displayName":"vault.kdbx"}}
            }""",
        )
        assertIs<KeePassToken>(keePass)
        assertEquals("keepass", keePass.id)
        assertIs<FileLocation.Local>(keePass.database.location)
    }

    @Test
    fun `native accounts retain their type`() {
        val account: ServiceToken = NativeAccountToken(
            id = "native",
            account = "a".repeat(64),
            type = NativeAccountToken.Type.Shareable,
            person = "b".repeat(64),
            device = "c".repeat(64),
            format = 1uL,
            sealingSecret = "sealing-secret",
            signingSeed = wrappedSecret(hardwareKey = "hardware-key"),
            kitCode = wrappedSecret(hardwareKey = null),
            deviceKeys = NativeAccountToken.DeviceKeys.InVault(
                signingSeed = "device-signing-seed",
                sessionSecret = "device-session-secret",
            ),
        )
        val encoded = json.encodeToString(account)
        assertEquals(account, json.decodeFromString<ServiceToken>(encoded))
    }

    @Test
    fun `an unmarked native token stays identifiable without assuming format one`() {
        val token = json.decodeFromString<ServiceToken>(
            """{
                "__type":"native",
                "id":"native",
                "account":"account",
                "type":"Private",
                "person":"person",
                "labels":"unknown",
                "sealingSecret":"sealing-secret",
                "signingSeed":{"salt":"salt","memoryKib":65536,"passes":3,"lanes":4,"wrapped":"wrapped"}
            }""",
        )
        assertIs<NativeAccountToken>(token)
        assertNull(token.format)
    }

    @Test
    fun `a restored native account can lack local device keys and a pending kit`() {
        val account = json.decodeFromString<ServiceToken>(
            """{
                "__type":"native",
                "id":"native",
                "account":"${"a".repeat(64)}",
                "type":"Private",
                "person":"${"b".repeat(64)}",
                "format":1,
                "sealingSecret":"sealing-secret",
                "signingSeed":{"salt":"salt","memoryKib":65536,"passes":3,"lanes":4,"wrapped":"wrapped"}
            }""",
        )
        assertIs<NativeAccountToken>(account)
        assertEquals(NativeAccountToken.Type.Private, account.type)
        assertNull(account.device)
        assertNull(account.kitCode)
        assertNull(account.deviceKeys)
        assertNull(account.signingSeed.hardwareKey)
    }

    @Test
    fun `native accounts do not print their secrets`() {
        val account = NativeAccountToken(
            account = "account",
            type = NativeAccountToken.Type.Private,
            person = "person",
            format = 1uL,
            sealingSecret = "sealing-secret",
            signingSeed = wrappedSecret(hardwareKey = "hardware-key"),
            kitCode = wrappedSecret(hardwareKey = null),
            deviceKeys = NativeAccountToken.DeviceKeys.InVault(
                signingSeed = "device-signing-seed",
                sessionSecret = "device-session-secret",
            ),
        )
        val text = account.toString()
        listOf(
            "sealing-secret",
            "wrapped-secret",
            "secret-salt",
            "hardware-key",
            "device-signing-seed",
            "device-session-secret",
        ).forEach { secret ->
            assertFalse(secret in text, "The token prints $secret: $text")
        }
    }

    private fun wrappedSecret(
        hardwareKey: String?,
    ) = NativeAccountToken.WrappedSecret(
        salt = "secret-salt",
        memoryKib = 65536,
        passes = 3,
        lanes = 4,
        wrapped = "wrapped-secret",
        hardwareKey = hardwareKey,
    )

    @Test
    fun `unknown privileged apps do not prevent reading Android entries`() {
        val catalog = json.decodeFromString<PrivilegedAppListEntity>(
            """{"apps":[
                {"type":"future","unexpected":true},
                {"type":"android","info":{"package_name":"test.app","signatures":[]}}
            ]}""",
        )
        assertEquals(PrivilegedAppListEntity.App.Unknown, catalog.apps[0])
        val android = assertIs<PrivilegedAppListEntity.App.AndroidApp>(catalog.apps[1])
        assertEquals("test.app", android.info.packageName)
    }
}
