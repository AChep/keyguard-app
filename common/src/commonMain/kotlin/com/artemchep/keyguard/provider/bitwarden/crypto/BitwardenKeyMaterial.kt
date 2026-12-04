package com.artemchep.keyguard.provider.bitwarden.crypto

import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher

//
// Cipher
//

fun CryptoGenerator.makeCipherCryptoKeyMaterial() = seed(length = 64)

internal fun BitwardenCipher?.keyBase64OrGenerate(
    cryptoGenerator: CryptoGenerator,
    base64Service: Base64Service,
): String = this?.keyBase64
    ?: cryptoGenerator
        .makeCipherCryptoKeyMaterial()
        .let(base64Service::encodeToString)

internal fun BitwardenCipher.withCipherKeyBase64(
    cryptoGenerator: CryptoGenerator,
    base64Service: Base64Service,
): BitwardenCipher = if (keyBase64 != null) {
    this
} else {
    copy(
        keyBase64 = this.keyBase64OrGenerate(
            cryptoGenerator = cryptoGenerator,
            base64Service = base64Service,
        ),
    )
}

fun CryptoGenerator.makeCipherAttachmentCryptoKeyMaterial() = seed(length = 64)

//
// Sends
//

fun CryptoGenerator.makeSendCryptoKeyMaterial() = seed(length = 16)

fun CryptoGenerator.makeSendCryptoKey(
    keyMaterial: ByteArray = makeSendCryptoKeyMaterial(),
): ByteArray {
    return hkdf(
        seed = keyMaterial,
        salt = "bitwarden-send".encodeToByteArray(),
        info = "send".encodeToByteArray(),
        length = 64,
    )
}
