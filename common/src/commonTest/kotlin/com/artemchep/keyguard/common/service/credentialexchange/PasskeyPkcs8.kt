package com.artemchep.keyguard.common.service.credentialexchange

import com.artemchep.keyguard.util.webauthn.crypto.NativePasskeyCrypto
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyProfile

/** A new private key of [profile] as PKCS#8. The caller clears it. */
internal fun passkeyPkcs8(profile: PasskeyKeyProfile): ByteArray =
    NativePasskeyCrypto.generate(profile.signatureAlgorithm).privateKeyPkcs8
