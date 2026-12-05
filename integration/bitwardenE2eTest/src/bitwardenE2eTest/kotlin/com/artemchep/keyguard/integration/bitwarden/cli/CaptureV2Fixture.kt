package com.artemchep.keyguard.integration.bitwarden.cli

import com.artemchep.keyguard.integration.bitwarden.VaultwardenApi
import com.artemchep.keyguard.integration.bitwarden.requireJson
import com.artemchep.keyguard.integration.bitwarden.setJsonBody
import com.artemchep.keyguard.nativecrypto.NativeBitwardenContentFormat
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import io.ktor.client.request.post
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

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
fun main(args: Array<String>) = runCapture(args) { email, password ->
    captureV2Fixture(email = email, password = password)
}

private suspend fun VaultwardenApi.captureV2Fixture(
    email: String,
    password: String,
): JsonObject {
    val (sync, codec, keyring) = captureAccount(email = email, password = password)
    check(keyring.sealsOwnCiphers) { "The account is not an account of encryption v2." }
    val prelogin = httpClient
        .post("$baseUrl/identity/accounts/prelogin") {
            setJsonBody(buildJsonObject { put("email", email) })
        }
        .requireJson("Prelogin")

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
