package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.model.icon.encodeIcon
import com.artemchep.keyguard.common.service.export.impl.JsonExportServiceImpl
import com.artemchep.keyguard.common.service.export.impl.transportFieldSecrets
import com.artemchep.keyguard.common.service.export.model.JsonExportTarget
import com.artemchep.keyguard.common.service.sshagent.TEST_ED25519_FINGERPRINT
import com.artemchep.keyguard.common.service.sshagent.TEST_ED25519_PRIVATE_KEY
import com.artemchep.keyguard.common.service.sshagent.TEST_ED25519_PUBLIC_KEY
import com.artemchep.keyguard.common.service.sshagent.TEST_ED25519_USER_CERTIFICATE
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.provider.bitwarden.codec.transport.BitwardenPasskeyFieldCodec
import com.artemchep.keyguard.provider.bitwarden.codec.transport.BitwardenSshCertificateFieldCodec
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.test.createSecret
import kotlin.io.encoding.Base64
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BitwardenMetadataImportTest {
    @Test
    fun `every transport field comes back from a keyguard export`() = runTest {
        val secrets = transportFieldSecrets()
        val plan = parseImportPlan(ImportFormatId.Bitwarden, exportMetadataSecrets(secrets))
        plan.assertVaultStorable()
        assertTrue(plan.skips.isEmpty, plan.skips.toString())
        val requests = plan.items.associate { it.request.title to it.request }
        val note = field("Note", "hello")

        val gpg = requests.getValue("gpg")
        assertEquals(DSecret.Type.GpgKey, gpg.type)
        assertEquals(CreateRequest.GpgKey("PRIVATE", "PUBLIC", "ABCD"), gpg.gpgKey)
        assertEquals(listOf("work", "keys"), gpg.tags)
        assertEquals(KeePassIcon.World, gpg.customIcon)
        assertEquals(listOf(note, field("Custom Icon Name", "user icon")), gpg.fields)

        val env = requests.getValue("env")
        assertEquals(DSecret.Type.Environment, env.type)
        assertEquals(secrets[1].environment, env.environment)
        assertEquals(KeePassIcon.Warning, env.customIcon)
        assertEquals(listOf(note), env.fields)

        val ssh = requests.getValue("ssh")
        assertEquals(secrets[2].sshKey?.certificate, ssh.sshKey.certificate)
        assertEquals(KeePassIcon.TerminalEncrypted, ssh.customIcon)
        assertEquals(listOf(note), ssh.fields)

        val login = requests.getValue("login")
        assertEquals(listOf("web", "field tag"), login.tags)
        assertEquals(listOf("b2xk", "bmV3"), login.fido2Credentials.map { it.prfSecret })
        assertNull(login.customIcon)
        assertEquals(listOf(note), login.fields)

        val large = requests.getValue("large")
        assertEquals(DSecret.Type.GpgKey, large.type)
        assertEquals(secrets[4].gpgKey?.privateKeyArmored, large.gpgKey.privateKeyArmored)
        assertEquals(secrets[4].gpgKey?.publicKeyArmored, large.gpgKey.publicKeyArmored)
        assertEquals(secrets[5].sshKey?.certificate, requests.getValue("large-ssh").sshKey.certificate)
        // The links point at items of the source account, so none comes back.
        assertTrue(plan.items.all { item -> item.request.fields.none { it.name.orEmpty().startsWith("keyguard.") } })
    }

    @Test
    fun `legacy exports with large single-field GPG keys still import`() = runTest {
        val privateKey = "P".repeat(5_000)
        val publicKey = "Q".repeat(4_000)
        val plan = parseImportPlan(
            format = ImportFormatId.Bitwarden,
            text = """
                {"encrypted":false,"items":[{"type":2,"name":"Key","fields":[
                    {"type":1,"name":"keyguard.gpg.private_key.armored","value":"$privateKey"},
                    {"type":0,"name":"keyguard.gpg.public_key.armored","value":"$publicKey"}
                ]}]}
            """.trimIndent(),
        )
        val request = plan.items.single().request
        assertEquals(DSecret.Type.GpgKey, request.type)
        assertEquals(privateKey, request.gpgKey.privateKeyArmored)
        assertEquals(publicKey, request.gpgKey.publicKeyArmored)
        assertTrue(request.fields.isEmpty())
    }

    @Test
    fun `large certificates and passkey documents survive chunking`() = runTest {
        val certificate = TEST_ED25519_USER_CERTIFICATE + "x".repeat(12_000)
        val credentials = (1..70).map { metadataPasskey("credential-$it") }
        val secrets = listOf(
            createSecret("ssh", type = DSecret.Type.SshKey, sshKey = DSecret.SshKey(certificate = certificate)),
            createSecret("login", login = DSecret.Login(fido2Credentials = credentials)),
        )
        val plan = parseImportPlan(ImportFormatId.Bitwarden, exportMetadataSecrets(secrets))
        assertEquals(certificate, plan.items[0].request.sshKey.certificate)
        assertEquals(credentials, plan.items[1].request.fido2Credentials)
        assertTrue(plan.items.all { it.request.fields.isEmpty() })
    }

    @Test
    fun `only ECDSA gets a default curve from Bitwarden JSON`() = runTest {
        val plan = parseImportPlan(
            ImportFormatId.Bitwarden,
            """
                {"encrypted":false,"items":[{"type":1,"name":"Login","login":{"fido2Credentials":[
                    {"credentialId":"a","keyValue":"key","rpId":"example.com"},
                    {"credentialId":"b","keyValue":"key","rpId":"example.com","keyAlgorithm":"ML-DSA-44"},
                    {"credentialId":"c","keyValue":"key","rpId":"example.com","keyAlgorithm":"ML-DSA-65","keyCurve":null},
                    {"credentialId":"d","keyValue":"key","rpId":"example.com","keyAlgorithm":"ML-DSA-44","keyCurve":" "}
                ]}}]}
            """.trimIndent(),
        )
        val credentials = plan.items.single().request.fido2Credentials
        assertEquals(listOf("P-256", "", "", ""), credentials.map { it.keyCurve })
    }

    @Test
    fun `ML-DSA passkeys preserve their empty curve through Bitwarden JSON`() = runTest {
        val credentials = listOf("ML-DSA-44", "ML-DSA-65", "ML-DSA-87").map { name ->
            metadataPasskey(name).copy(keyAlgorithm = name, keyCurve = "")
        }
        val login = createSecret("login", login = DSecret.Login(fido2Credentials = credentials))
        val plan = parseImportPlan(ImportFormatId.Bitwarden, exportMetadataSecrets(listOf(login)))
        assertEquals(credentials, plan.items.single().request.fido2Credentials)
    }

    @Test
    fun `PRF metadata follows credential IDs rather than array order`() = runTest {
        val fields = BitwardenPasskeyFieldCodec.encode(
            listOf(
                BitwardenPasskeyFieldCodec.Secrets("second", "second-secret", "second-without-uv"),
                BitwardenPasskeyFieldCodec.Secrets("first", "first-secret", "first-without-uv"),
            ),
            emptyList(),
        ).map(BitwardenCipher.Field::toDomain)
        val secret = createSecret(
            "login",
            login = DSecret.Login(fido2Credentials = listOf("first", "second", "third").map {
                metadataPasskey(it).copy(prfSecret = null, prfSecretWithoutUv = null)
            }),
            fields = fields,
        )
        // Simulate another client reordering native credentials without editing the hidden document.
        val root = Json.parseToJsonElement(exportMetadataSecrets(listOf(secret))).jsonObject
        val item = root.getValue("items").jsonArray.single().jsonObject
        val login = item.getValue("login").jsonObject
        val reordered = JsonObject(login + ("fido2Credentials" to JsonArray(
            login.getValue("fido2Credentials").jsonArray.reversed(),
        )))
        val text = JsonObject(root + ("items" to JsonArray(listOf(JsonObject(item + ("login" to reordered))))))
        val request = parseImportPlan(ImportFormatId.Bitwarden, text.toString()).items.single().request
        assertEquals(listOf(null, "second-secret", "first-secret"), request.fido2Credentials.map { it.prfSecret })
        assertEquals(
            listOf(null, "second-without-uv", "first-without-uv"),
            request.fido2Credentials.map { it.prfSecretWithoutUv },
        )
        assertTrue(request.fields.isEmpty())
    }

    @Test
    fun `credential metadata that is unsupported incomplete or on another type stays in custom fields`() = runTest {
        val certificate = BitwardenSshCertificateFieldCodec.encode("x".repeat(12_000))
        val passkeys = BitwardenPasskeyFieldCodec.encode(
            listOf(BitwardenPasskeyFieldCodec.Secrets("first", "x".repeat(12_000))),
            emptyList(),
        )
        val invalidDocuments = listOf(
            "not-json",
            """{"version":2,"credentials":[]}""",
        ).map { field("keyguard.passkeys", it, DSecret.Field.Type.Hidden) }
        val cases = listOf(
            DSecret.Type.SshKey to certificate.dropLast(1).map(BitwardenCipher.Field::toDomain),
            DSecret.Type.SshKey to listOf(field("keyguard.ssh.certificate", "cert", DSecret.Field.Type.Hidden)),
            DSecret.Type.Login to passkeys.dropLast(1).map(BitwardenCipher.Field::toDomain),
            DSecret.Type.Login to listOf(field("keyguard.passkeys", """{"version":1,"credentials":[]}""")),
            // Both are intact, but a note carries neither.
            DSecret.Type.SecureNote to (certificate + passkeys).map(BitwardenCipher.Field::toDomain),
        ) + invalidDocuments.map { DSecret.Type.Login to listOf(it) }
        cases.forEach { (type, fields) ->
            val text = exportMetadataSecrets(listOf(createSecret("item", type = type, fields = fields)))
            val request = parseImportPlan(ImportFormatId.Bitwarden, text).items.single().request
            assertEquals(fields, request.fields)
            assertNull(request.sshKey.certificate)
        }
    }

    @Test
    fun `tags survive a Bitwarden round trip without the Keyguard tags array`() = runTest {
        val tags = listOf("work", "personal, home", "日本語")
        val note = field("Note", "hello")
        val secret = createSecret("login", tags = tags, fields = listOf(note))
        val textWithTags = exportMetadataSecrets(listOf(secret), JsonExportTarget.Bitwarden)
        val root = Json.parseToJsonElement(textWithTags).jsonObject
        val item = root.getValue("items").jsonArray.single().jsonObject
        val items = JsonArray(listOf(JsonObject(item - "tags")))
        val text = JsonObject(root + ("items" to items)).toString()

        val request = parseImportPlan(ImportFormatId.Bitwarden, text).items.single().request
        assertEquals(tags, request.tags)
        assertEquals(listOf(note), request.fields)
    }

    @Test
    fun `tags merge in order while blank hidden and linked fields remain`() = runTest {
        val kept = listOf(
            field("Tag", " "),
            field("Tag", "hidden", DSecret.Field.Type.Hidden),
            field("Tag", "linked").copy(linkedId = DSecret.Field.LinkedId.Login_Username),
        )
        val secret = createSecret(
            "tags",
            tags = listOf("top", "shared"),
            fields = listOf(field("Tag", "shared"), field("Tag", "custom"), field("Tag", "custom")) + kept,
        )
        val request = parseImportPlan(ImportFormatId.Bitwarden, exportMetadataSecrets(listOf(secret)))
            .items.single().request
        assertEquals(listOf("top", "shared", "custom"), request.tags)
        assertEquals(kept, request.fields)
    }

    @Test
    fun `image export and import preserve the exact png and predefined fallback`() = runTest {
        val image = EntryImage(png = Base64.encode(requireNotNull(encodeIcon(intArrayOf(-1), 1, 1))))
        val secret = createSecret("image").copy(customIcon = KeePassIcon.World, iconImage = image)
        val text = exportMetadataSecrets(listOf(secret))
        val request = parseImportPlan(ImportFormatId.Bitwarden, text).items.single().request
        assertEquals(KeePassIcon.World, request.customIcon)
        assertEquals(image, request.iconImage)
        assertTrue(request.fields.isEmpty())
    }

    private fun field(name: String, value: String, type: DSecret.Field.Type = DSecret.Field.Type.Text) =
        DSecret.Field(name = name, value = value, type = type)
}

internal fun metadataPasskey(id: String) = DSecret.Login.Fido2Credentials(
    credentialId = id,
    keyType = "public-key",
    keyAlgorithm = "ECDSA",
    keyCurve = "P-256",
    keyValue = "test-key",
    rpId = "example.com",
    rpName = null,
    counter = 0,
    userHandle = null,
    userName = null,
    userDisplayName = null,
    discoverable = true,
    creationDate = IMPORT_TEST_NOW,
    prfSecret = "c2VjcmV0",
    prfSecretWithoutUv = "b3RoZXI",
)

internal fun metadataExport(): String = exportMetadataSecrets(
    listOf(
        createSecret(
            "ssh",
            type = DSecret.Type.SshKey,
            sshKey = DSecret.SshKey(
                privateKey = TEST_ED25519_PRIVATE_KEY,
                publicKey = TEST_ED25519_PUBLIC_KEY,
                fingerprint = TEST_ED25519_FINGERPRINT,
                certificate = TEST_ED25519_USER_CERTIFICATE,
            ),
            tags = listOf("native"),
            fields = listOf(DSecret.Field(name = "Tag", value = "transport", type = DSecret.Field.Type.Text)),
        ).copy(customIcon = KeePassIcon.TerminalEncrypted),
        createSecret("login", login = DSecret.Login(fido2Credentials = listOf(metadataPasskey("first")))),
    ),
)

internal fun exportMetadataSecrets(
    secrets: List<DSecret>,
    target: JsonExportTarget = JsonExportTarget.Keyguard,
): String = JsonExportServiceImpl(Json).export(
    target = target,
    organizations = emptyList(),
    collections = emptyList(),
    folders = emptyList(),
    ciphers = secrets,
)
