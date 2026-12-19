package com.artemchep.keyguard.common.service.imports.impl.pass

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.service.credentialexchange.impl.cxfUrlSafeBase64
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfFido2Extensions
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfFido2HmacCredentials
import com.artemchep.keyguard.common.util.hexToByteArray
import com.artemchep.keyguard.common.util.toHex
import com.artemchep.keyguard.common.util.useAndClear
import com.artemchep.keyguard.provider.bitwarden.codec.blob.CborValue
import com.artemchep.keyguard.util.webauthn.PasskeyBase64
import kotlin.time.Instant

/** The members that make a CBOR map a passkey. Each app writes all of them. */
private val CBOR_PASSKEY_KEYS = listOf("id", "rp", "user", "alg", "private_key")

/** COSE ES256: ECDSA on P-256 with SHA-256. */
private const val COSE_ALG_ES256 = -7L

/** The soft-fido2 key format whose ES256 key is the raw scalar; Passless writes none for it. */
private const val SOFT_FIDO2_KEY_FORMAT_RAW = 1L

private const val P256_SCALAR_BYTES = 32

/** 9999-12-31T23:59:59Z. A later creation date is not one. */
private const val MAX_CREATED_EPOCH_SECONDS = 253_402_300_799L

/**
 * A P-256 PKCS#8 `PrivateKeyInfo`, version 0, `ecPublicKey` on `prime256v1`,
 * up to the 32 bytes of the scalar of its `ECPrivateKey`. It holds no public
 * key: the import derives it.
 */
private val P256_PKCS8_BEFORE_SCALAR =
    "3041020100301306072a8648ce3d020106082a8648ce3d030107042730250201010420".hexToByteArray()

/**
 * A passkey as Android Password Store and Passless keep it: a CBOR map with
 * `id`, `rp`, `user`, `alg` and `private_key`, and the other members of a
 * stored credential.
 */
internal class PassCborPasskey(
    /** The passkey, or `null` if Keyguard cannot use it. */
    val passkey: PassPasskey?,
    /** The credential ID in hex, which the apps name the file by. */
    private val credentialIdHex: String?,
    /** The user name, else the display name, else the relying party. */
    private val accountName: String?,
) {
    /**
     * The title of the entry in the file [fileName]: the account if the app
     * named the file, the name the user gave it otherwise.
     */
    fun title(
        fileName: String,
    ): String = accountName
        ?.takeIf { credentialIdHex != null && fileName.equals(credentialIdHex, ignoreCase = true) }
        ?: fileName
}

/**
 * The passkey of Android Password Store in the [line] 1 of an entry: the
 * base64url of its CBOR, padded or not. `null` if the line is anything else,
 * such as a password.
 */
internal fun apsPasskeyOrNull(
    line: String,
): PassCborPasskey? = line
    .trim()
    .takeIf { it.isNotEmpty() && it.length <= PASS_CBOR_MAX_BASE64_CHARS }
    ?.let { token -> runCatchingNonFatal { cxfUrlSafeBase64.decode(token) }.getOrNull() }
    ?.useAndClear(::cborPasskeyOrNull)

/**
 * The passkey of [bytes] that hold its CBOR map and nothing else, or `null`
 * if they hold something else.
 */
internal fun cborPasskeyOrNull(
    bytes: ByteArray,
): PassCborPasskey? = passCborMapOrNull(bytes)
    ?.takeIf { map -> CBOR_PASSKEY_KEYS.all { map[it] != null } }
    ?.let { map ->
        PassCborPasskey(
            credentialIdHex = map["id"].bytesOrNull()?.toHex(),
            accountName = map.accountNameOrNull(),
            passkey = runCatchingNonFatal { map.passkey() }.getOrNull(),
        )
    }

private fun CborValue.Map.accountNameOrNull(): String? {
    val user = this["user"] as? CborValue.Map
    val rp = this["rp"] as? CborValue.Map
    return listOf(user?.get("name"), user?.get("display_name"), rp?.get("id"))
        .firstNotNullOfOrNull { value -> value.textOrNull()?.takeIf { it.isNotBlank() } }
}

/**
 * Reads the passkey; fails on a member that is missing or of another type,
 * and on a key Keyguard cannot sign with, see [p256Key]. Members the apps
 * may write `null` are optional. An empty user handle is none.
 */
private fun CborValue.Map.passkey(): PassPasskey {
    val rp = this["rp"] as? CborValue.Map
    val user = this["user"] as? CborValue.Map
    val credentialId = requireNotNull(this["id"].bytesOrNull())
    val userHandle = requireNotNull(user?.get("id").bytesOrNull())
    // An unsigned 32-bit number in each app.
    val counter = this["sign_count"]
        ?.let { value -> requireNotNull(value.longOrNull()?.takeIf { it >= 0 }) }
        ?: 0L
    return PassPasskey(
        rpId = requireNotNull(rp?.get("id").textOrNull()),
        rpName = rp?.get("name").textOrNull()?.takeIf { it.isNotBlank() },
        credentialId = PasskeyBase64.encodeToString(credentialId),
        userHandle = userHandle
            .takeIf { it.isNotEmpty() }
            ?.let(PasskeyBase64::encodeToString),
        userName = user?.get("name").textOrNull()?.takeIf { it.isNotBlank() },
        userDisplayName = user?.get("display_name").textOrNull()?.takeIf { it.isNotBlank() },
        key = p256Key(),
        counter = counter
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt(),
        creationDate = this["created"].longOrNull()
            ?.takeIf { it in 0..MAX_CREATED_EPOCH_SECONDS }
            ?.let { seconds -> Instant.fromEpochSeconds(seconds) },
        discoverable = this["discoverable"].booleanOrNull(),
        fido2Extensions = (this["extensions"] as? CborValue.Map)
            ?.get("cred_random")
            ?.let(::prfExtensionsOrNull),
    )
}

/**
 * The base64url PKCS#8 of an ES256 key, which both apps keep as the raw
 * scalar, left-padded to 32 bytes. Fails for any other algorithm, and for
 * a key that a provider such as a TPM holds or that soft-fido2 keeps in
 * another format. Whether the scalar is a P-256 key is up to the import.
 */
private fun CborValue.Map.p256Key(): String {
    require(this["alg"].longOrNull() == COSE_ALG_ES256)
    require(this["key_provider"].isNullOrAbsent())
    val format = this["key_format_version"]
    require(format.isNullOrAbsent() || format.longOrNull() == SOFT_FIDO2_KEY_FORMAT_RAW)
    val scalar = requireNotNull(this["private_key"].bytesOrNull())
    return scalar.useAndClear { d ->
        require(d.size in 1..P256_SCALAR_BYTES)
        val pkcs8 = P256_PKCS8_BEFORE_SCALAR.copyOf(P256_PKCS8_BEFORE_SCALAR.size + P256_SCALAR_BYTES)
        d.copyInto(pkcs8, destinationOffset = pkcs8.size - d.size)
        pkcs8.useAndClear(PasskeyBase64::encodeToString)
    }
}

/**
 * The PRF seed of a passkey from its hmac-secret `cred_random`, `null` if it
 * has none; fails if it is not bytes. soft-fido2 uses it as CredRandomWithUV,
 * the one WebAuthn's PRF uses. The seed without user verification is left
 * out: soft-fido2 derives it, since 0.20 in another way than before.
 */
private fun prfExtensionsOrNull(
    credRandom: CborValue,
): CxfFido2Extensions? = credRandom
    .takeUnless { it.isNullOrAbsent() }
    ?.let { value -> requireNotNull(value.bytesOrNull()) }
    ?.useAndClear { seed ->
        CxfFido2Extensions(
            hmacCredentials = CxfFido2HmacCredentials(
                algorithm = CxfFido2HmacCredentials.ALGORITHM_HMAC_SHA256,
                credWithUv = PasskeyBase64.encodeToString(seed),
            ),
        )
    }
