package com.artemchep.keyguard.util.webauthn.crypto

import com.artemchep.keyguard.nativecrypto.NativeCrypto
import com.artemchep.keyguard.nativecrypto.NativePasskeyAlgorithm
import com.artemchep.keyguard.nativecrypto.NativePasskeyKeyError
import com.artemchep.keyguard.nativecrypto.NativePasskeyKeyInspectionResult
import com.artemchep.keyguard.nativecrypto.NativePasskeyKeyMaterial
import com.artemchep.keyguard.nativecrypto.NativePasskeyKeyProfile
import com.artemchep.keyguard.nativecrypto.NativePasskeySignResult

object NativePasskeyCrypto : PasskeyCrypto {
    override val supportedAlgorithms: Set<PasskeySignatureAlgorithm> =
        PasskeySignatureAlgorithm.entries.toSet()

    override fun generate(
        algorithm: PasskeySignatureAlgorithm,
    ): PasskeyKeyMaterial = NativeCrypto.passkeys
        .generate(algorithm.toNative())
        .toDomain()

    override fun inspect(
        privateKeyPkcs8: ByteArray,
    ): PasskeyKeyInspectionResult = when (
        val result = NativeCrypto.passkeys.inspect(privateKeyPkcs8)
    ) {
        is NativePasskeyKeyInspectionResult.Success ->
            PasskeyKeyInspectionResult.Success(result.keyMaterial.toDomain())

        is NativePasskeyKeyInspectionResult.Error ->
            PasskeyKeyInspectionResult.Error(result.reason.toDomain())
    }

    override fun sign(
        algorithm: PasskeySignatureAlgorithm,
        privateKeyPkcs8: ByteArray,
        data: ByteArray,
    ): PasskeySignResult = when (
        val result = NativeCrypto.passkeys.sign(
            algorithm = algorithm.toNative(),
            privateKeyPkcs8 = privateKeyPkcs8,
            data = data,
        )
    ) {
        is NativePasskeySignResult.Success ->
            PasskeySignResult.Success(result.signature)

        is NativePasskeySignResult.Error ->
            PasskeySignResult.Error(result.reason.toDomain())
    }
}

private fun PasskeySignatureAlgorithm.toNative(): NativePasskeyAlgorithm = when (this) {
    PasskeySignatureAlgorithm.ES256 -> NativePasskeyAlgorithm.ES256
    PasskeySignatureAlgorithm.ES384 -> NativePasskeyAlgorithm.ES384
    PasskeySignatureAlgorithm.ES512 -> NativePasskeyAlgorithm.ES512
    PasskeySignatureAlgorithm.ML_DSA_44 -> NativePasskeyAlgorithm.ML_DSA_44
    PasskeySignatureAlgorithm.ML_DSA_65 -> NativePasskeyAlgorithm.ML_DSA_65
    PasskeySignatureAlgorithm.ML_DSA_87 -> NativePasskeyAlgorithm.ML_DSA_87
    PasskeySignatureAlgorithm.EDDSA -> NativePasskeyAlgorithm.EDDSA
    PasskeySignatureAlgorithm.RS256 -> NativePasskeyAlgorithm.RS256
}

private fun NativePasskeyKeyMaterial.toDomain(): PasskeyKeyMaterial {
    val publicKey = when (profile) {
        NativePasskeyKeyProfile.EC_P256 -> PasskeyPublicKey.EcP256(publicKeyX, publicKeyY, publicKeySpki)
        NativePasskeyKeyProfile.EC_P384 -> PasskeyPublicKey.EcP384(publicKeyX, publicKeyY, publicKeySpki)
        NativePasskeyKeyProfile.EC_P521 -> PasskeyPublicKey.EcP521(publicKeyX, publicKeyY, publicKeySpki)
        NativePasskeyKeyProfile.ML_DSA_44 ->
            PasskeyPublicKey.MlDsa(PasskeyKeyProfile.ML_DSA_44, publicKeyRaw, publicKeySpki)
        NativePasskeyKeyProfile.ML_DSA_65 ->
            PasskeyPublicKey.MlDsa(PasskeyKeyProfile.ML_DSA_65, publicKeyRaw, publicKeySpki)
        NativePasskeyKeyProfile.ML_DSA_87 ->
            PasskeyPublicKey.MlDsa(PasskeyKeyProfile.ML_DSA_87, publicKeyRaw, publicKeySpki)
        NativePasskeyKeyProfile.ED25519 -> PasskeyPublicKey.SignInOnly(PasskeyKeyProfile.ED25519, publicKeySpki)
        NativePasskeyKeyProfile.RSA -> PasskeyPublicKey.SignInOnly(PasskeyKeyProfile.RSA, publicKeySpki)
    }
    return PasskeyKeyMaterial(
        privateKeyPkcs8 = privateKeyPkcs8,
        publicKey = publicKey,
    )
}

private fun NativePasskeyKeyError.toDomain(): PasskeyKeyError = when (this) {
    NativePasskeyKeyError.MALFORMED -> PasskeyKeyError.MALFORMED
    NativePasskeyKeyError.UNSUPPORTED -> PasskeyKeyError.UNSUPPORTED
    NativePasskeyKeyError.RESOURCE_LIMIT -> PasskeyKeyError.RESOURCE_LIMIT
}
