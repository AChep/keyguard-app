package com.artemchep.keyguard.ipctestclient.support

import android.os.Build
import com.artemchep.keyguard.ipctestclient.ipc.SshSignatureFrame
import com.artemchep.keyguard.ipctestclient.ipc.SshWireReader
import org.bouncycastle.openpgp.PGPUtil
import org.openintents.ssh.authentication.SshAuthenticationApi
import java.io.DataInputStream
import java.security.KeyFactory
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec

/**
 * Provider-independent verification.
 *
 * A signature the provider produced is only proof of anything if something other
 * than the provider can check it, so these use the platform JCA against the
 * SPKI public key the provider itself handed back.
 */
object LocalCrypto {
    const val SSH_RSA = "ssh-rsa"
    const val RSA_SHA2_256 = "rsa-sha2-256"
    const val RSA_SHA2_512 = "rsa-sha2-512"
    const val SSH_ED25519 = "ssh-ed25519"
    const val ECDSA_SHA2_NISTP256 = "ecdsa-sha2-nistp256"
    const val ECDSA_SHA2_NISTP384 = "ecdsa-sha2-nistp384"
    const val ECDSA_SHA2_NISTP521 = "ecdsa-sha2-nistp521"

    /** The signature algorithm Keyguard must pick for an RSA key and [hash]. */
    fun expectedRsaAlgorithm(hash: Int): String = when (hash) {
        SshAuthenticationApi.SHA1 -> SSH_RSA
        SshAuthenticationApi.SHA256 -> RSA_SHA2_256
        SshAuthenticationApi.SHA512 -> RSA_SHA2_512
        else -> error("Unsupported hash algorithm $hash")
    }

    /**
     * The signature algorithm Keyguard must pick for the ECDSA key [spki],
     * whatever hash was asked for: the curve fixes the hash (RFC 5656).
     */
    fun expectedEcdsaAlgorithm(spki: ByteArray): String {
        val publicKey = KeyFactory
            .getInstance("EC")
            .generatePublic(X509EncodedKeySpec(spki)) as ECPublicKey
        return when (val bits = publicKey.params.curve.field.fieldSize) {
            P256_BITS -> ECDSA_SHA2_NISTP256
            P384_BITS -> ECDSA_SHA2_NISTP384
            P521_BITS -> ECDSA_SHA2_NISTP521
            else -> error("Unsupported $bits-bit ECDSA curve")
        }
    }

    private fun jcaNames(sshAlgorithm: String): Pair<String, String>? = when (sshAlgorithm) {
        SSH_RSA -> "RSA" to "SHA1withRSA"
        RSA_SHA2_256 -> "RSA" to "SHA256withRSA"
        RSA_SHA2_512 -> "RSA" to "SHA512withRSA"
        SSH_ED25519 -> "Ed25519" to "Ed25519"
        ECDSA_SHA2_NISTP256 -> "EC" to "SHA256withECDSA"
        ECDSA_SHA2_NISTP384 -> "EC" to "SHA384withECDSA"
        ECDSA_SHA2_NISTP521 -> "EC" to "SHA512withECDSA"
        else -> null
    }

    /** Ed25519 only reached the platform JCA in API 33. */
    fun canVerify(sshAlgorithm: String): Boolean = when (sshAlgorithm) {
        SSH_ED25519 -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        else -> jcaNames(sshAlgorithm) != null
    }

    fun verify(
        spki: ByteArray,
        frame: SshSignatureFrame,
        challenge: ByteArray,
    ): Boolean {
        val (keyAlgorithm, signatureAlgorithm) = jcaNames(frame.algorithm)
            ?: return false
        val signature = if (keyAlgorithm == "EC") {
            ecdsaSignatureToDer(frame.signature)
        } else {
            frame.signature
        }
        val publicKey = KeyFactory
            .getInstance(keyAlgorithm)
            .generatePublic(X509EncodedKeySpec(spki))
        return signature != null && Signature.getInstance(signatureAlgorithm).run {
            initVerify(publicKey)
            update(challenge)
            verify(signature)
        }
    }

    /**
     * An SSH ECDSA signature is `mpint(r) || mpint(s)` (RFC 5656 §3.1.2); JCA
     * reads the DER `SEQUENCE { INTEGER r, INTEGER s }`. Both encode an integer
     * as its minimal two's complement, so only the framing changes. Null when
     * either integer is not a canonical positive mpint, or data follows them.
     */
    private fun ecdsaSignatureToDer(signature: ByteArray): ByteArray? {
        val reader = SshWireReader(signature)
        val r = reader.readField()?.takeIf(::isCanonicalPositiveMpint)
        val s = reader.readField()?.takeIf(::isCanonicalPositiveMpint)
        if (r == null || s == null || reader.remaining != 0) return null
        val body = derTlv(DER_INTEGER, r) + derTlv(DER_INTEGER, s)
        return derTlv(DER_SEQUENCE, body)
    }

    private fun isCanonicalPositiveMpint(value: ByteArray): Boolean =
        value.isNotEmpty() &&
            value[0] >= 0 &&
            (value[0] != 0.toByte() || value.size > 1 && value[1] < 0)

    private fun derTlv(tag: Int, value: ByteArray): ByteArray {
        val length = if (value.size < DER_LONG_LENGTH) {
            byteArrayOf(value.size.toByte())
        } else {
            // The longest value, a P-521 signature, is far below 256 bytes.
            check(value.size <= BYTE_MASK)
            byteArrayOf(DER_ONE_LENGTH_BYTE.toByte(), value.size.toByte())
        }
        return byteArrayOf(tag.toByte()) + length + value
    }

    /**
     * The OpenPGP packet tag of binary output, so a non-armored result can be
     * told apart from an armored one without parsing the whole message.
     *
     * RFC 4880 §4.2: bit 7 always set, bit 6 selects the new packet format.
     */
    fun packetTag(bytes: ByteArray): Int? {
        val header = bytes.firstOrNull()?.toInt()?.and(BYTE_MASK) ?: return null
        return when {
            header and FORMAT_MARKER == 0 -> null
            header and NEW_FORMAT_MARKER != 0 -> header and NEW_FORMAT_TAG_MASK
            else -> (header shr OLD_FORMAT_TAG_SHIFT) and OLD_FORMAT_TAG_MASK
        }
    }

    /**
     * Read the common v4/v6 signature prefix (RFC 9580 §5.2.3). Parsing the
     * signature material would require BC to support every signer, including ML-DSA.
     */
    fun signatureHashAlgorithm(signature: ByteArray): Int {
        val packet = PGPUtil.getDecoderStream(signature.inputStream()).use { it.readBytes() }
        require(packetTag(packet) == TAG_SIGNATURE)
        val input = DataInputStream(packet.inputStream())
        val length = input.packetBodyLength()
        require(length == input.available()) { "Expected exactly one signature packet" }
        val version = input.readUnsignedByte()
        require(version == 4 || version == 6) { "Unsupported signature version $version" }
        input.readUnsignedByte() // Signature type
        input.readUnsignedByte() // Public-key algorithm
        return input.readUnsignedByte()
    }

    // Keyguard emits a single definite-length packet for a detached signature.
    private fun DataInputStream.packetBodyLength(): Int {
        val header = readUnsignedByte()
        if (header and NEW_FORMAT_MARKER == 0) {
            return when (header and 3) {
                0 -> readUnsignedByte()
                1 -> readUnsignedShort()
                2 -> readInt()
                else -> error("Indeterminate packet length")
            }
        }
        return when (val first = readUnsignedByte()) {
            in 0..191 -> first
            in 192..223 -> ((first - 192) shl 8) + readUnsignedByte() + 192
            255 -> readInt()
            else -> error("Partial packet length")
        }
    }

    const val TAG_PUBLIC_KEY = 6
    const val TAG_SIGNATURE = 2
    const val TAG_PUBLIC_KEY_ENCRYPTED_SESSION_KEY = 1

    private const val P256_BITS = 256
    private const val P384_BITS = 384
    private const val P521_BITS = 521

    private const val DER_INTEGER = 0x02
    private const val DER_SEQUENCE = 0x30
    private const val DER_LONG_LENGTH = 0x80
    private const val DER_ONE_LENGTH_BYTE = 0x81

    private const val BYTE_MASK = 0xFF
    private const val FORMAT_MARKER = 0x80
    private const val NEW_FORMAT_MARKER = 0x40
    private const val NEW_FORMAT_TAG_MASK = 0x3F
    private const val OLD_FORMAT_TAG_SHIFT = 2
    private const val OLD_FORMAT_TAG_MASK = 0x0F
}
