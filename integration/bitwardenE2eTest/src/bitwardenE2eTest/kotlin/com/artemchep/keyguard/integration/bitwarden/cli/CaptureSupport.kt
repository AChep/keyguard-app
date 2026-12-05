package com.artemchep.keyguard.integration.bitwarden.cli

import com.artemchep.keyguard.integration.bitwarden.VaultwardenApi
import com.artemchep.keyguard.integration.bitwarden.requireJson
import com.artemchep.keyguard.provider.bitwarden.api.builder.headers
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenKeyring
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import com.artemchep.keyguard.provider.bitwarden.crypto.EncStringCodec
import com.artemchep.keyguard.provider.bitwarden.crypto.unwrap
import com.artemchep.keyguard.provider.bitwarden.entity.SyncEntity
import io.ktor.client.request.get
import io.ktor.client.request.header
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory

/**
 * Runs a fixture capture tool: reads `--url`, `--email`, `--password`, the
 * optional `--ca` and `--out` from [args], captures the account with
 * [capture] and writes the result to the `--out` file.
 */
internal fun runCapture(
    args: Array<String>,
    capture: suspend VaultwardenApi.(email: String, password: String) -> JsonObject,
) {
    val options = args.toList().chunked(2).associate { (name, value) -> name.removePrefix("--") to value }
    options["ca"]?.let(::trustCertificate)
    val result = VaultwardenApi(options.getValue("url")).use { api ->
        runBlocking {
            api.capture(options.getValue("email"), options.getValue("password"))
        }
    }
    File(options.getValue("out")).writeText(result.toString())
}

/** An account that Keyguard's own client logged in to, with the keys it unwrapped. */
internal data class CapturedAccount(
    val sync: JsonObject,
    val codec: EncStringCodec,
    val keyring: BitwardenKeyring,
)

/** Logs in to the account with Keyguard's own client, syncs it and unwraps its keys. */
internal suspend fun VaultwardenApi.captureAccount(
    email: String,
    password: String,
): CapturedAccount {
    val (secrets, login) = keyguardPasswordLogin(email = email, password = password)
    val sync = httpClient
        .get("$baseUrl/api/sync") {
            // The server sends the newer item types only to clients that name their version.
            headers(env)
            header("Authorization", "Bearer ${login.accessToken}")
        }
        .requireJson("Sync")
        .jsonObject
    val profile = json.decodeFromJsonElement(SyncEntity.serializer(), sync).profile
    val codec = EncStringCodec(cipherEncryptor = cipherEncryptor, base64Service = base64Service)
    val keyring = BitwardenKeyring.unwrap(
        codec = codec,
        masterKey = BitwardenSymmetricKey.of(secrets.encryptionKey + secrets.macKey),
        profile = profile,
    )
    return CapturedAccount(
        sync = sync,
        codec = codec,
        keyring = keyring,
    )
}

/** The string member [name] of this JSON object, or `null` if there is none. */
internal fun JsonElement.text(name: String): String? = jsonObject[name]
    ?.takeUnless { it is JsonNull }
    ?.jsonPrimitive
    ?.content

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
