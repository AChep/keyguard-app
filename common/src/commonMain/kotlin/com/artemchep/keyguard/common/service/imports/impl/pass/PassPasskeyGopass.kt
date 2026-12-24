package com.artemchep.keyguard.common.service.imports.impl.pass

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfFido2Extensions
import com.artemchep.keyguard.common.service.imports.impl.decodeFromString
import com.artemchep.keyguard.common.service.imports.impl.importJson
import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

private const val GOPASS_PASSKEY_KEY = "passkey"

/** The only version of the JSON there is; gopass refuses any other. */
private const val GOPASS_PASSKEY_VERSION = 1

/** A passkey with a 4096-bit RSA key takes about 3,500 characters. */
private const val GOPASS_PASSKEY_MAX_CHARS = 16_384

/**
 * A passkey as gopass keeps it: one line of JSON after `passkey: `. Binary
 * members are base64url; the key is a PKCS#8 structure. Members are named
 * as in Credential Exchange where both have one.
 */
@Serializable
private data class GopassPasskey(
    @SerialName("v")
    val version: Int,
    val rpId: String,
    val userName: String = "",
    val userDisplayName: String = "",
    val userHandle: String = "",
    val credentialId: String,
    val key: String,
    val signCount: Long = 0,
    val coseAlg: Int = 0,
    /** RFC 3339. */
    val creationDate: String? = null,
    val fido2Extensions: CxfFido2Extensions? = null,
)

/**
 * Takes the `passkey: {json}` lines, as gopass keeps each passkey, and
 * returns the passkey of each, `null` for one that does not read. They
 * never reach the notes: they hold the private key.
 */
internal fun PassEntryLines.takeGopassPasskeys(): List<PassPasskey?> = free()
    .mapNotNull { index ->
        pairs[index]
            ?.takeIf { pair -> pair.key == GOPASS_PASSKEY_KEY && pair.value.startsWith('{') }
            ?.also { consume(index) }
    }
    .map { pair -> gopassPasskeyOrNull(pair.value) }

/**
 * The passkey in gopass's [json], or `null` if it is too long, is not the
 * JSON of a passkey or is of another version. Keep the declared algorithm
 * until import so rejected copies are counted by credential identity.
 *
 * A signature counter beyond Keyguard's range is capped. A creation date
 * that does not read is unknown, as the passkey works without one.
 */
internal fun gopassPasskeyOrNull(
    json: String,
): PassPasskey? {
    val passkey = json
        .takeIf { it.length <= GOPASS_PASSKEY_MAX_CHARS }
        ?.let { text -> runCatchingNonFatal { importJson.decodeFromString<GopassPasskey>(text) }.getOrNull() }
        ?.takeIf { it.version == GOPASS_PASSKEY_VERSION }
        // An unsigned 32-bit number in gopass.
        ?.takeIf { it.signCount >= 0 }
        ?: return null
    return PassPasskey(
        rpId = passkey.rpId,
        credentialId = passkey.credentialId,
        userHandle = passkey.userHandle.takeIf { it.isNotEmpty() },
        userName = passkey.userName.takeIf { it.isNotBlank() },
        userDisplayName = passkey.userDisplayName.takeIf { it.isNotBlank() },
        key = passkey.key,
        // gopass omits a zero algorithm, leaving the PKCS#8 key to identify the algorithm.
        coseAlgorithm = passkey.coseAlg.takeUnless { it == 0 },
        counter = passkey.signCount
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt(),
        creationDate = passkey.creationDate
            ?.let { date -> runCatchingNonFatal { Instant.parse(date) }.getOrNull() },
        fido2Extensions = passkey.fido2Extensions,
    )
}
