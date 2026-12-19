package com.artemchep.keyguard.common.service.sshagent

import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERSequence
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An OpenSSH ECDSA curve (RFC 5656) with its JCA names. The names are spelled
 * out instead of taken from the code under test.
 */
internal enum class TestEcdsaCurve(
    val algorithm: String,
    val jdkName: String,
    val fieldBytes: Int,
    val jcaSignatureAlgorithm: String,
) {
    P256("ecdsa-sha2-nistp256", "secp256r1", 32, "SHA256withECDSA"),
    P384("ecdsa-sha2-nistp384", "secp384r1", 48, "SHA384withECDSA"),
    P521("ecdsa-sha2-nistp521", "secp521r1", 66, "SHA512withECDSA"),
    ;

    /** The curve name inside the key blob, such as `nistp256`. */
    val sshCurve: String get() = algorithm.substringAfterLast('-')
}

internal data class TestEcdsaSshKeyPair(
    val curve: TestEcdsaCurve,
    val publicKey: ECPublicKey,
    /** The JCA PKCS#8 `PRIVATE KEY` form. */
    val privateKeyPem: String,
    val publicKeyOpenSsh: String,
)

internal fun generateEcdsaSshKeyPair(curve: TestEcdsaCurve): TestEcdsaSshKeyPair {
    val keyPair = generateJcaEcKeyPair(curve)
    val publicKey = keyPair.public as ECPublicKey
    return TestEcdsaSshKeyPair(
        curve = curve,
        publicKey = publicKey,
        privateKeyPem = toPkcs8PrivateKeyPem(keyPair.private),
        publicKeyOpenSsh = toOpenSshPublicKey(curve, publicKey),
    )
}

internal fun generateJcaEcKeyPair(curve: TestEcdsaCurve): KeyPair =
    KeyPairGenerator.getInstance("EC")
        .apply { initialize(ECGenParameterSpec(curve.jdkName), SecureRandom()) }
        .generateKeyPair()

/** RFC 5656: string(algorithm), string(curve), string(uncompressed point). */
internal fun toOpenSshPublicKey(
    curve: TestEcdsaCurve,
    key: ECPublicKey,
    tamper: (ByteArray) -> Unit = {},
): String {
    val point = byteArrayOf(0x04) +
        key.w.affineX.toFixedWidth(curve.fieldBytes) +
        key.w.affineY.toFixedWidth(curve.fieldBytes)
    tamper(point)
    val blob = ByteArrayOutputStream().use { bytes ->
        DataOutputStream(bytes).use { output ->
            output.writeSshString(curve.algorithm.encodeToByteArray())
            output.writeSshString(curve.sshCurve.encodeToByteArray())
            output.writeSshString(point)
        }
        bytes.toByteArray()
    }
    return "${curve.algorithm} ${Base64.getEncoder().encodeToString(blob)}"
}

/** Reads the public key of an OpenSSH ECDSA public key line with JCA alone. */
internal fun toJcaEcPublicKey(
    curve: TestEcdsaCurve,
    publicKeyOpenSsh: String,
): ECPublicKey {
    val blob = Base64.getDecoder().decode(publicKeyOpenSsh.trim().split(' ')[1])
    val input = DataInputStream(blob.inputStream())
    assertEquals(curve.algorithm, input.readSshString().decodeToString())
    assertEquals(curve.sshCurve, input.readSshString().decodeToString())
    val point = input.readSshString()
    assertEquals(0, input.available(), "Trailing data after the ECDSA point")
    assertEquals(1 + 2 * curve.fieldBytes, point.size)
    assertEquals(0x04.toByte(), point.first(), "The ECDSA point is not uncompressed")
    val x = BigInteger(1, point.copyOfRange(1, 1 + curve.fieldBytes))
    val y = BigInteger(1, point.copyOfRange(1 + curve.fieldBytes, point.size))
    val params = AlgorithmParameters.getInstance("EC")
        .apply { init(ECGenParameterSpec(curve.jdkName)) }
        .getParameterSpec(ECParameterSpec::class.java)
    return KeyFactory.getInstance("EC")
        .generatePublic(ECPublicKeySpec(ECPoint(x, y), params)) as ECPublicKey
}

/**
 * Verifies an RFC 5656 ECDSA signature, `mpint(r) || mpint(s)`, with JCA.
 * Fails unless both integers are positive and minimally encoded.
 */
internal fun verifyEcdsaSshSignature(
    curve: TestEcdsaCurve,
    publicKey: ECPublicKey,
    data: ByteArray,
    signature: ByteArray,
): Boolean {
    val input = DataInputStream(signature.inputStream())
    val r = input.readCanonicalMpint()
    val s = input.readCanonicalMpint()
    assertEquals(0, input.available(), "Trailing data after the ECDSA signature")
    // SSH mpints and DER INTEGERs are both minimal two's complement.
    val der = DERSequence(arrayOf(ASN1Integer(r), ASN1Integer(s))).encoded
    return Signature.getInstance(curve.jcaSignatureAlgorithm).run {
        initVerify(publicKey)
        update(data)
        verify(der)
    }
}

private fun DataInputStream.readCanonicalMpint(): BigInteger {
    val bytes = readSshString()
    assertTrue(bytes.isNotEmpty(), "An ECDSA signature integer is zero")
    assertTrue(bytes.first() >= 0, "An ECDSA signature integer is negative")
    assertTrue(
        bytes[0] != 0.toByte() || bytes.size > 1 && bytes[1] < 0,
        "An ECDSA signature integer has a needless leading zero",
    )
    return BigInteger(bytes)
}

private fun DataInputStream.readSshString(): ByteArray {
    val size = readInt()
    require(size in 0..available()) { "Truncated SSH string" }
    return ByteArray(size).also(::readFully)
}

private fun BigInteger.toFixedWidth(size: Int): ByteArray {
    val bytes = toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
    require(bytes.size <= size)
    return ByteArray(size - bytes.size) + bytes
}
