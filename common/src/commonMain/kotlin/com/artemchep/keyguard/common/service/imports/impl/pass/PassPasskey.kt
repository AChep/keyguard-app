package com.artemchep.keyguard.common.service.imports.impl.pass

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.credentialexchange.impl.mapImportPasskey
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfCredential
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfFido2Extensions
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyCrypto
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyProfile
import com.artemchep.keyguard.util.webauthn.crypto.PasskeySignatureAlgorithm
import kotlin.time.Instant

/**
 * A passkey read from an entry, in one form whichever app wrote it. The
 * reader of each app's format fills it in without checking the key;
 * [toFido2CredentialsOrNull] does that on import.
 *
 * Binary members are base64url, with or without padding.
 */
internal data class PassPasskey(
    val rpId: String,
    /** The name of the relying party, `null` if the app keeps none. */
    val rpName: String? = null,
    val credentialId: String,
    /**
     * The user handle, `null` if there is none. Such a passkey signs in only
     * when the site names it.
     */
    val userHandle: String? = null,
    val userName: String? = null,
    val userDisplayName: String? = null,
    /** The private key, as a PKCS#8 structure. */
    val key: String,
    /** Must agree with the PKCS#8 key when the source declares an algorithm. */
    val coseAlgorithm: Int? = null,
    /** The signature counter; zero if the app keeps none. */
    val counter: Int = 0,
    /** When the passkey was created, `null` if unknown. */
    val creationDate: Instant? = null,
    /**
     * Whether the passkey signs in when the site names none, `null` if the
     * app does not say. One without a user handle never does.
     */
    val discoverable: Boolean? = null,
    /** The extension data in Credential Exchange form, which holds the PRF seeds. */
    val fido2Extensions: CxfFido2Extensions? = null,
) {
    /** Two passkeys of the same identity are one passkey written twice. */
    val identity: Pair<String, String>
        get() = rpId to credentialId.trimEnd('=')

    /** Leaves out the private key. */
    override fun toString(): String = "PassPasskey(rpId=$rpId, credentialId=$credentialId)"
}

/**
 * The passkey as Keyguard stores it, or `null` if Keyguard cannot sign with
 * it. [mapImportPasskey] validates the key and derives its profile. A passkey
 * without a creation date gets [now]. One with a user handle is discoverable
 * unless its app says it is not.
 */
internal fun PassPasskey.toFido2CredentialsOrNull(
    now: Instant,
    passkeyCrypto: PasskeyCrypto,
): DSecret.Login.Fido2Credentials? {
    val expectedAlgorithm = coseAlgorithm?.let {
        PasskeySignatureAlgorithm.fromCoseOrNull(it) ?: return null
    }
    val credential = CxfCredential.Passkey(
        credentialId = credentialId,
        rpId = rpId,
        username = userName.orEmpty(),
        userDisplayName = userDisplayName.orEmpty(),
        // Credential Exchange spells an absent handle as an empty one.
        userHandle = userHandle.orEmpty(),
        key = key,
        fido2Extensions = fido2Extensions,
    )
    return runCatchingNonFatal {
        mapImportPasskey(credential, creationDate ?: now, passkeyCrypto)
    }.getOrNull()
        ?.takeIf { stored ->
            val profile = PasskeyKeyProfile.fromStored(stored.keyAlgorithm, stored.keyCurve)
            expectedAlgorithm == null || expectedAlgorithm == profile?.signatureAlgorithm
        }
        ?.let { stored ->
            stored.copy(
                rpName = rpName,
                counter = counter,
                discoverable = stored.discoverable && discoverable != false,
            )
        }
}
