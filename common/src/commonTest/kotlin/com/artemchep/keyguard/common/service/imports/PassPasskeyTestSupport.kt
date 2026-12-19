package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.util.hexToByteArray
import com.artemchep.keyguard.util.webauthn.PasskeyBase64
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The P-256 key of RFC 6979 A.2.5. */
internal val PASSKEY_P256_D = "c9afa9d845ba75166b5c215767b1d6934e50c3db36e89b127b8a622b120f6721".hexToByteArray()
internal val PASSKEY_P256_X = "60fed4ba255a9d31c961eb74c6356d68c049b8923b61fa6ce669622e60f29fb6".hexToByteArray()
internal val PASSKEY_P256_Y = "7903fe1008b8bc99a41ae9e95628bc64f2f1b20c2d7e9f5177a3c294d4462299".hexToByteArray()

/** 16 bytes, which Keyguard stores in the UUID form. */
internal val GOPASS_CREDENTIAL_ID = ByteArray(16) { it.toByte() }
internal val GOPASS_USER_HANDLE = ByteArray(32) { (it + 100).toByte() }

internal const val GOPASS_CREATION_DATE = "2026-12-08T16:44:00Z"

/**
 * A P-256 key as PKCS#8 with its public key, as gopass writes one. A [d]
 * other than the one of [x] and [y] makes a broken key.
 */
internal fun p256Pkcs8(
    d: ByteArray = PASSKEY_P256_D,
    x: ByteArray = PASSKEY_P256_X,
    y: ByteArray = PASSKEY_P256_Y,
): ByteArray = "308187020100301306072a8648ce3d020106082a8648ce3d030107046d306b0201010420".hexToByteArray() +
    d +
    "a14403420004".hexToByteArray() +
    x +
    y

/** An Ed25519 key as PKCS#8, which Keyguard cannot sign with. */
internal fun ed25519Pkcs8(
    seed: ByteArray = ByteArray(32) { 1 },
): ByteArray = "302e020100300506032b657004220420".hexToByteArray() + seed

internal fun ByteArray.toBase64Url(): String = PasskeyBase64.encodeToString(this)

/**
 * The JSON of a gopass passkey for `example.com`, with the members gopass
 * 1.17.7 writes for an ES256 key. Each of the [members] replaces the one
 * of its name or comes last; `null` leaves the member out.
 */
internal fun gopassPasskeyJson(
    vararg members: Pair<String, JsonElement?>,
): String {
    val json = linkedMapOf<String, JsonElement>(
        "v" to JsonPrimitive(1),
        "rpId" to JsonPrimitive("example.com"),
        "userName" to JsonPrimitive("alice"),
        "userDisplayName" to JsonPrimitive("Alice"),
        "userHandle" to JsonPrimitive(GOPASS_USER_HANDLE.toBase64Url()),
        "credentialId" to JsonPrimitive(GOPASS_CREDENTIAL_ID.toBase64Url()),
        "key" to JsonPrimitive(p256Pkcs8().toBase64Url()),
        "signCount" to JsonPrimitive(0),
        "coseAlg" to JsonPrimitive(-7),
        "backupEligible" to JsonPrimitive(true),
        "backupState" to JsonPrimitive(true),
        "creationDate" to JsonPrimitive(GOPASS_CREATION_DATE),
    )
    members.forEach { (name, value) ->
        if (value != null) {
            json[name] = value
        } else {
            json.remove(name)
        }
    }
    return JsonObject(json).toString()
}

/** A `passkey:` line of a gopass entry; see [gopassPasskeyJson]. */
internal fun gopassPasskeyLine(
    vararg members: Pair<String, JsonElement?>,
): String = "passkey: ${gopassPasskeyJson(*members)}"
