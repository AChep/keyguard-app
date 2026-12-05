package com.artemchep.keyguard.integration.bitwarden.cli

import com.artemchep.keyguard.integration.bitwarden.VaultwardenApi
import com.artemchep.keyguard.nativecrypto.NativeBitwardenContentFormat
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import com.artemchep.keyguard.provider.bitwarden.crypto.makeSendCryptoKey
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Captures the item send test fixture from a test account on a local Bitwarden Lite server,
 * whose item sends the official web vault created, see `server/bw/lite/README.md`. Keyguard's
 * own client logs in and unwraps the keys. Writes the sync of the account, its user key and,
 * for every send, the key material and the content-encryption key of its sealed item as JSON.
 *
 * ```
 * ./gradlew :integration:bitwardenE2eTest:captureBitwardenItemSendFixture --args="\
 *   --url https://127.0.0.1:8001 --email <email> --password <password> \
 *   --ca $PWD/server/bw/lite/.session/tls/server.pem --out <file>"
 * ```
 */
fun main(args: Array<String>) = runCapture(args) { email, password ->
    captureItemSendFixture(email = email, password = password)
}

private suspend fun VaultwardenApi.captureItemSendFixture(
    email: String,
    password: String,
): JsonObject {
    val (sync, codec, keyring) = captureAccount(email = email, password = password)
    val sends = sync.getValue("sends").jsonArray
    check(sends.any { it.text("type") == "2" }) { "The account has no item sends." }
    return buildJsonObject {
        put("email", email)
        put("userKey", base64Service.encodeToString(keyring.userKey.encoded))
        put("securityVersion", keyring.securityVersion)
        put("sync", sync)
        putJsonArray("sends") {
            for (send in sends) {
                val keyMaterial = codec.open(
                    cipherText = requireNotNull(send.text("key")),
                    key = keyring.userKey,
                    contentFormat = NativeBitwardenContentFormat.OCTET_STREAM,
                )
                val sendKey = BitwardenSymmetricKey.of(cryptoGenerator.makeSendCryptoKey(keyMaterial))
                val sealed = send.jsonObject["data"]
                    ?.takeUnless { it is JsonNull }
                    ?.text("data")
                    ?.let(json::parseToJsonElement)
                val contentEncryptionKey = sealed?.text("wrapped_cek")?.let { wrapped ->
                    codec.open(wrapped, sendKey, NativeBitwardenContentFormat.SYMMETRIC_KEY)
                }
                add(
                    buildJsonObject {
                        put("id", send.text("id"))
                        put("keyMaterial", base64Service.encodeToString(keyMaterial))
                        put("contentEncryptionKey", contentEncryptionKey?.let(base64Service::encodeToString))
                    },
                )
            }
        }
    }
}
