package com.artemchep.keyguard.integration.bitwarden.cli

import com.artemchep.keyguard.integration.bitwarden.VaultwardenApi
import com.artemchep.keyguard.integration.bitwarden.requireJson
import com.artemchep.keyguard.integration.bitwarden.setJsonBody
import com.artemchep.keyguard.nativecrypto.NativeBitwardenContentFormat
import com.artemchep.keyguard.provider.bitwarden.api.builder.headers
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenKeyring
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import com.artemchep.keyguard.provider.bitwarden.crypto.EncStringCodec
import com.artemchep.keyguard.provider.bitwarden.crypto.unwrap
import com.artemchep.keyguard.provider.bitwarden.entity.SyncEntity
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory

/**
 * Captures the test fixture of Bitwarden account encryption v2 from a test account that the
 * official web vault created on a local Bitwarden Lite server, see `server/bw/lite/README.md`.
 * Keyguard's own client logs in, and its keyring unwraps and verifies the account keys, so a
 * capture of an account that is not v2 fails. Writes the sync of the account and the keys that
 * Keyguard unwrapped from it as JSON.
 *
 * ```
 * ./gradlew :integration:bitwardenE2eTest:captureBitwardenV2Fixture --args="\
 *   --url https://127.0.0.1:8001 --email <email> --password <password> \
 *   --ca $PWD/server/bw/lite/.session/tls/server.pem --out <file>"
 * ```
 */
fun main(args: Array<String>) {
    val options = args.toList().chunked(2).associate { (name, value) -> name.removePrefix("--") to value }
    options["ca"]?.let(::trustCertificate)
    val capture = VaultwardenApi(options.getValue("url")).use { api ->
        runBlocking {
            api.captureV2Fixture(
                email = options.getValue("email"),
                password = options.getValue("password"),
            )
        }
    }
    File(options.getValue("out")).writeText(capture.toString())
}

/** Trusts the self-signed certificate of the local server, and only it. */
private fun trustCertificate(path: String) {
    val certificate = File(path).inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
    val store = KeyStore.getInstance("PKCS12").apply {
        load(null, null)
        setCertificateEntry("bitwarden-lite", certificate)
    }
    val file = File.createTempFile("bitwarden-lite", ".p12").apply { deleteOnExit() }
    val password = "changeit".toCharArray()
    file.outputStream().use { store.store(it, password) }
    System.setProperty("javax.net.ssl.trustStore", file.absolutePath)
    System.setProperty("javax.net.ssl.trustStoreType", "PKCS12")
    System.setProperty("javax.net.ssl.trustStorePassword", String(password))
}

private suspend fun VaultwardenApi.captureV2Fixture(
    email: String,
    password: String,
): JsonObject {
    val (secrets, login) = keyguardPasswordLogin(email = email, password = password)
    val sync = httpClient
        .get("$baseUrl/api/sync") {
            // The server sends the newer item types only to clients that name their version.
            headers(env)
            header("Authorization", "Bearer ${login.accessToken}")
        }
        .requireJson("Sync")
        .jsonObject
    val prelogin = httpClient
        .post("$baseUrl/identity/accounts/prelogin") {
            setJsonBody(buildJsonObject { put("email", email) })
        }
        .requireJson("Prelogin")
    val profile = json.decodeFromJsonElement(SyncEntity.serializer(), sync).profile
    val codec = EncStringCodec(cipherEncryptor = cipherEncryptor, base64Service = base64Service)
    val keyring = BitwardenKeyring.unwrap(
        codec = codec,
        masterKey = BitwardenSymmetricKey.of(secrets.encryptionKey + secrets.macKey),
        profile = profile,
    )
    check(keyring.sealsOwnCiphers) { "The account is not an account of encryption v2." }

    fun JsonElement.text(name: String) = jsonObject[name]?.takeUnless { it is JsonNull }
        ?.jsonPrimitive?.content

    fun open(cipherText: String, key: BitwardenSymmetricKey) =
        codec.open(cipherText, key, NativeBitwardenContentFormat.SYMMETRIC_KEY)

    return buildJsonObject {
        put("email", email)
        put("password", password)
        put("prelogin", prelogin)
        put("userKey", base64Service.encodeToString(keyring.userKey.encoded))
        put("securityVersion", keyring.securityVersion)
        put("sync", sync)
        putJsonArray("ciphers") {
            for (cipher in sync.getValue("ciphers").jsonArray) {
                val cipherKey = cipher.text("key")?.let { open(it, keyring.userKey) }
                val data = cipher.text("data")
                    ?.let(json::parseToJsonElement)
                    ?.takeIf { it is JsonObject && "format_version" in it.jsonObject }
                val contentEncryptionKey = data?.text("wrapped_cek")?.let { wrapped ->
                    open(wrapped, cipherKey?.let(BitwardenSymmetricKey::of) ?: keyring.userKey)
                }
                add(
                    buildJsonObject {
                        put("id", cipher.text("id"))
                        put("cipherKey", cipherKey?.let(base64Service::encodeToString))
                        put("contentEncryptionKey", contentEncryptionKey?.let(base64Service::encodeToString))
                    },
                )
            }
        }
    }
}
