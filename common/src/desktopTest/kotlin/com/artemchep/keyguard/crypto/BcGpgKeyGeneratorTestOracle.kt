package com.artemchep.keyguard.crypto

import com.artemchep.keyguard.common.model.GeneratedGpgKey
import com.artemchep.keyguard.common.model.GpgKeyConfig
import com.artemchep.keyguard.common.model.GpgKeyVersion
import com.artemchep.keyguard.common.service.crypto.GPG_KEY_EXPIRATION_MAX_INSTANT
import com.artemchep.keyguard.common.service.crypto.GpgKeyGenerator
import com.artemchep.keyguard.common.service.crypto.GpgKeyMetadataResolver
import com.artemchep.keyguard.common.service.crypto.resolve
import java.security.KeyFactory
import java.security.KeyPair
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Date
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import org.bouncycastle.bcpg.PublicKeyAlgorithmTags
import org.bouncycastle.bcpg.PublicKeyPacket
import org.bouncycastle.bcpg.SignatureSubpacketTags
import org.bouncycastle.openpgp.api.SignatureParameters
import org.bouncycastle.openpgp.api.jcajce.JcaOpenPGPKeyGenerator
import org.bouncycastle.openpgp.operator.jcajce.JcaPGPKeyPair
import org.bouncycastle.util.io.pem.PemReader

class BcGpgKeyGeneratorTestOracle(
    private val metadataResolver: GpgKeyMetadataResolver = NativeGpgKeyMetadataResolver,
    private val now: () -> Instant = { Clock.System.now() },
    private val timeZone: () -> TimeZone = { TimeZone.currentSystemDefault() },
) : GpgKeyGenerator {
    override fun generate(
        config: GpgKeyConfig,
    ): GeneratedGpgKey {
        val userId = config.userId.trim()
        require(userId.isNotEmpty()) {
            "GPG user ID must not be blank."
        }

        val provider = gpgBouncyCastleProvider
        // OpenPGP key/signature timestamps have one-second precision. Supplying the
        // creation time explicitly lets relative expiry presets resolve against the
        // exact timestamp encoded into every generated component.
        val creationInstant = Instant.fromEpochSeconds(now().epochSeconds)
        val creationTime = Date(creationInstant.toEpochMilliseconds())
        val expiresAt = config.expiry.resolve(
            creationTime = creationInstant,
            timeZone = timeZone(),
        )
        val expirationSeconds = expiresAt?.let { target ->
            expirationSeconds(
                creationTime = creationInstant,
                target = target,
            )
        }
        val expirySignatureParameters = expirationSignatureParameters(expirationSeconds)
        val keyVersion =
            if (config.version == GpgKeyVersion.V6) PublicKeyPacket.VERSION_6 else PublicKeyPacket.VERSION_4
        val generator = JcaOpenPGPKeyGenerator(
            keyVersion,
            creationTime,
            provider,
        )
        val key = when (config) {
            // gpg 2.x v4 keys use the LEGACY algorithm ids — EdDSA-legacy (22) over
            // Ed25519 and ECDH-legacy (18) over Curve25519 — NOT the RFC 9580 native
            // Ed25519 (27) / X25519 (25) ids that JcaOpenPGPKeyGenerator.ed25519x25519Key
            // emits. gpg cannot even import a v4 secret key carrying the native ids
            // ("secret key info missing"), and the agent's ECDH decrypt path only
            // implements legacy algorithm 18. So we build the same layout gpg does for a
            // v4 key with the legacy generators: an EdDSA-legacy certify primary, an
            // EdDSA-legacy signing subkey, and an ECDH-legacy Curve25519 encryption
            // subkey. BC attaches the correct key-flags subpackets to each.
            is GpgKeyConfig.Modern -> generator
                .withPrimaryKey(
                    {
                        if (config.version == GpgKeyVersion.V6) it.generateEd25519KeyPair()
                        else it.generateLegacyEd25519KeyPair()
                    },
                    expirySignatureParameters,
                )
                .addSigningSubkey(
                    {
                        if (config.version == GpgKeyVersion.V6) it.generateEd25519KeyPair()
                        else it.generateLegacyEd25519KeyPair()
                    },
                    expirySignatureParameters,
                    null,
                )
                .addEncryptionSubkey(
                    {
                        if (config.version == GpgKeyVersion.V6) it.generateX25519KeyPair()
                        else it.generateLegacyX25519KeyPair()
                    },
                    expirySignatureParameters,
                )
                .addUserId(userId, expirySignatureParameters)
                .build()

            is GpgKeyConfig.Rsa -> {
                require(config.length == GpgKeyConfig.RsaLength.B3072) {
                    "The fixed RSA key pairs have 3072 bits."
                }
                val (primary, signing, encryption) = rsaKeyPairs.map { keyPair ->
                    JcaPGPKeyPair(keyVersion, PublicKeyAlgorithmTags.RSA_GENERAL, keyPair, creationTime)
                }
                generator
                    .withPrimaryKey(
                        { primary },
                        expirySignatureParameters,
                    )
                    .addSigningSubkey(
                        { signing },
                        expirySignatureParameters,
                        null,
                    )
                    .addEncryptionSubkey(
                        { encryption },
                        expirySignatureParameters,
                    )
                    .addUserId(userId, expirySignatureParameters)
                    .build()
            }

            is GpgKeyConfig.MlDsa65MlKem768 ->
                throw UnsupportedOperationException("The BouncyCastle oracle does not generate RFC 9980 keys.")
        }
        val secretKeyRing = key.pgpSecretKeyRing
        val publicKeyRing = secretKeyRing.toCertificate()
        val publicKeyArmored = publicKeyRing.armored()
        val privateKeyArmored = secretKeyRing.armored()
        val primary = publicKeyRing.publicKey
        val fingerprint = primary.fingerprintHex()
        val metadata = metadataResolver.resolve(
            privateKeyArmored = privateKeyArmored,
            publicKeyArmored = publicKeyArmored,
            fingerprint = fingerprint,
        ) ?: error("Could not resolve metadata for a generated GPG key.")
        return GeneratedGpgKey(
            privateKeyArmored = privateKeyArmored,
            publicKeyArmored = publicKeyArmored,
            fingerprint = fingerprint,
            metadata = metadata.metadata,
            userId = userId,
            typeLabel = config.type.title,
        )
    }

    private fun expirationSignatureParameters(
        expirationSeconds: Long?,
    ): SignatureParameters.Callback = SignatureParameters.Callback.Util.modifyHashedSubpackets { packets ->
        packets.removePacketsOfType(SignatureSubpacketTags.KEY_EXPIRE_TIME)
        expirationSeconds?.let { seconds ->
            packets.setKeyExpirationTime(true, seconds)
        }
        packets
    }

    private fun expirationSeconds(
        creationTime: Instant,
        target: Instant,
    ): Long {
        require(target <= GPG_KEY_EXPIRATION_MAX_INSTANT) {
            "GPG key expiry exceeds the supported protocol range."
        }
        val seconds = target.epochSeconds - creationTime.epochSeconds
        require(seconds in 1L..UInt.MAX_VALUE.toLong()) {
            "GPG key expiry must be after creation and fit the OpenPGP duration field."
        }
        return seconds
    }

    private companion object {
        /**
         * The primary, signing and encryption key pair of every RSA certificate. BC takes seconds
         * to find three of them, and the oracle is about the certificate that BC builds around them.
         */
        val rsaKeyPairs: List<KeyPair> by lazy {
            val resource = checkNotNull(
                BcGpgKeyGeneratorTestOracle::class.java.classLoader.getResourceAsStream("openpgp/rsa-3072.pem"),
            )
            val keyFactory = KeyFactory.getInstance("RSA")
            PemReader(resource.reader()).use { reader ->
                generateSequence { reader.readPemObject() }
                    .map { pem ->
                        val privateKey =
                            keyFactory.generatePrivate(PKCS8EncodedKeySpec(pem.content)) as RSAPrivateCrtKey
                        val publicKey =
                            keyFactory.generatePublic(RSAPublicKeySpec(privateKey.modulus, privateKey.publicExponent))
                        KeyPair(publicKey, privateKey)
                    }
                    .toList()
            }
        }
    }
}
