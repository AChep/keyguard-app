package com.artemchep.keyguard.test

import com.artemchep.keyguard.common.model.KeyPair
import com.artemchep.keyguard.common.model.KeyParameterRawZero
import com.artemchep.keyguard.common.service.crypto.KeyPairGenerator

/**
 * A [KeyPairGenerator] where every member throws. Tests subclass it and override
 * only the members they call, so an unexpected call fails loudly.
 */
internal open class TestKeyPairGenerator : KeyPairGenerator {
    override fun rsa(length: KeyPairGenerator.RsaLength): KeyParameterRawZero = unused("rsa")

    override fun ed25519(): KeyParameterRawZero = unused("ed25519")

    override fun mldsa44Ed25519(): KeyParameterRawZero = unused("mldsa44Ed25519")

    override fun ecdsa(curve: KeyPairGenerator.EcdsaCurve): KeyParameterRawZero = unused("ecdsa")

    override fun parse(
        privateKey: String,
        publicKey: String,
    ): KeyParameterRawZero = unused("parse")

    override fun fromGpgKey(
        privateKeyArmored: String,
        fingerprint: String,
    ): KeyParameterRawZero = unused("fromGpgKey")

    override fun populate(keyPair: KeyParameterRawZero): KeyPair = unused("populate")

    override fun getPrivateKeyLengthOrNull(keyPair: KeyParameterRawZero): Int? = unused("getPrivateKeyLengthOrNull")

    override fun getPrivateKeyLengthOrNull(privateKey: String): Int? = unused("getPrivateKeyLengthOrNull")

    private fun unused(member: String): Nothing = error("KeyPairGenerator.$member is not used by this test")
}
