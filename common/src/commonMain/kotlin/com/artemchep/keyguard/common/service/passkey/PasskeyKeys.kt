package com.artemchep.keyguard.common.service.passkey

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyCrypto
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyInspectionResult
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyMaterial

/**
 * Runs [block] with the canonical form of a private key, then wipes the key. Returns
 * `null` for a key Keyguard can't sign with.
 *
 * A crypto backend that cannot initialize throws instead of returning an error. That
 * too must cost one passkey, not the export or sync of the whole account.
 */
internal fun <T> PasskeyCrypto.useKeyOrNull(
    privateKeyPkcs8: ByteArray,
    block: (PasskeyKeyMaterial) -> T,
): T? {
    val inspection = runCatchingNonFatal { inspect(privateKeyPkcs8) }.getOrNull()
    val key = (inspection as? PasskeyKeyInspectionResult.Success)?.keyMaterial ?: return null
    return try {
        block(key)
    } finally {
        key.clear()
    }
}
