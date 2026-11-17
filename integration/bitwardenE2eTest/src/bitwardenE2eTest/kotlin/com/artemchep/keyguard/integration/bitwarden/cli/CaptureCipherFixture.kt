package com.artemchep.keyguard.integration.bitwarden.cli

import com.artemchep.keyguard.integration.bitwarden.VaultwardenApi
import com.artemchep.keyguard.nativecrypto.NativeBitwardenContentFormat
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Captures the ciphers of a test account on a local Bitwarden Lite server, whose items
 * Bitwarden's web vault created, see `server/bw/lite/README.md`. Unlike `captureBitwardenV2Fixture`,
 * it takes an account of any encryption. Keyguard's own client logs in and unwraps the keys.
 * Writes, for every cipher, the cipher as the server sends it and the key of its fields: its own
 * cipher key if it has one, the key of its organization or the user key otherwise.
 *
 * ```
 * ./gradlew :integration:bitwardenE2eTest:captureBitwardenCipherFixture --args="\
 *   --url https://127.0.0.1:8001 --email <email> --password <password> \
 *   --ca $PWD/server/bw/lite/.session/tls/server.pem --out <file>"
 * ```
 */
fun main(args: Array<String>) = runCapture(args) { email, password ->
    captureCipherFixture(email = email, password = password)
}

private suspend fun VaultwardenApi.captureCipherFixture(
    email: String,
    password: String,
): JsonObject {
    val (sync, codec, keyring) = captureAccount(email = email, password = password)
    return buildJsonObject {
        put("email", email)
        put("securityVersion", keyring.securityVersion)
        putJsonArray("ciphers") {
            for (cipher in sync.getValue("ciphers").jsonArray) {
                val ownerKey = keyring.keyFor(cipher.text("organizationId"))
                val cipherKey = cipher.text("key")?.let { wrapped ->
                    codec.open(wrapped, ownerKey, NativeBitwardenContentFormat.SYMMETRIC_KEY)
                }
                val key = cipherKey?.let(BitwardenSymmetricKey::of) ?: ownerKey
                add(
                    buildJsonObject {
                        put("id", cipher.text("id"))
                        put("hasCipherKey", cipherKey != null)
                        put("key", base64Service.encodeToString(key.encoded))
                        put("cipher", cipher)
                    },
                )
            }
        }
    }
}
