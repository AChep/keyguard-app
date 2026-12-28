package com.artemchep.keyguard.feature.nativeaccount.codec

import kotlin.random.Random

/**
 * A [NativeAccountCrypto] with no real cryptography, for the layouts' tests: the hash is FNV-1a
 * spread over 32 bytes, the cipher an XOR with a tag, a "signature" a hash of the public key
 * and the message. It keeps every property a layout relies on: a value made for one label,
 * key or context does not check under another. It protects nothing.
 */
class FakeCrypto(seed: Int = 1) : NativeAccountCrypto {
    private val random = Random(seed)

    override fun sha256(data: ByteArray): ByteArray = fnv(data, 32)

    override fun hkdfSha256(
        key: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        size: Int,
    ): ByteArray = if (salt.isEmpty()) {
        fnv(byteArrayOf(1) + key + byteArrayOf(0) + info, size)
    } else {
        fnv(byteArrayOf(7) + key + byteArrayOf(0) + salt + byteArrayOf(0) + info, size)
    }

    /**
     * Commutative, as X25519 is: the hash of the two public keys in order, the one of [secret]
     * worked out as [sealingKeyPair] does. A public key of zeros gives nothing.
     */
    override fun x25519(
        secret: ByteArray,
        publicKey: ByteArray,
    ): ByteArray? {
        if (publicKey.size != 32 || publicKey.all { it == 0.toByte() }) return null
        val own = fnv(byteArrayOf(3) + secret, 32)
        val (low, high) = listOf(own, publicKey).sortedWith { a, b -> a.toHexString().compareTo(b.toHexString()) }
        return fnv(byteArrayOf(8) + low + high, 32)
    }

    override fun xChaCha20Poly1305Seal(
        key: ByteArray,
        nonce: ByteArray,
        associatedData: ByteArray,
        plaintext: ByteArray,
    ): ByteArray {
        require(key.size == 32 && nonce.size == 24)
        val stream = fnv(key + nonce, plaintext.size)
        val ciphertext = ByteArray(plaintext.size) { (plaintext[it].toInt() xor stream[it].toInt()).toByte() }
        return ciphertext + tag(key, nonce, associatedData, ciphertext)
    }

    override fun xChaCha20Poly1305Open(
        key: ByteArray,
        nonce: ByteArray,
        associatedData: ByteArray,
        ciphertext: ByteArray,
    ): ByteArray? {
        val body = ciphertext.copyOf(maxOf(0, ciphertext.size - 16))
        val tag = ciphertext.copyOfRange(body.size, ciphertext.size)
        if (!tag(key, nonce, associatedData, body).contentEquals(tag)) return null
        val stream = fnv(key + nonce, body.size)
        return ByteArray(body.size) { (body[it].toInt() xor stream[it].toInt()).toByte() }
    }

    override fun ed25519Verify(
        publicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean = signature.contentEquals(signature(publicKey, message))

    override fun ed25519PublicKey(seed: ByteArray): ByteArray = fnv(byteArrayOf(2) + seed, 32)

    override fun mlDsaPublicKey(seed: ByteArray): ByteArray = fnv(byteArrayOf(9) + seed, 1_952)

    override fun mlDsaSign(
        seed: ByteArray,
        message: ByteArray,
    ): ByteArray = pqSignature(mlDsaPublicKey(seed), message)

    override fun mlDsaVerify(
        publicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean = signature.contentEquals(pqSignature(publicKey, message))

    override fun sealingKeyPair(
        x25519Secret: ByteArray,
        mlKemSeed: ByteArray,
    ): SealingKeyPair = SealingKeyPair(
        x25519PublicKey = fnv(byteArrayOf(3) + x25519Secret, 32),
        mlKemDecapsulationKey = mlKemSeed + ByteArray(3_168 - mlKemSeed.size),
        mlKemEncapsulationKey = fnv(byteArrayOf(4) + mlKemSeed, 1_568),
    )

    override fun isUsablePublicKey(
        kind: PublicKeyKind,
        publicKey: ByteArray,
    ): Boolean {
        val size = when (kind) {
            PublicKeyKind.Ed25519, PublicKeyKind.X25519 -> 32
            PublicKeyKind.MlKem1024 -> 1_568
        }
        return publicKey.size == size && publicKey.any { it != 0.toByte() }
    }

    override fun x25519MlKemSeal(
        labelPrefix: String,
        label: String,
        context: ByteArray,
        publicKey: ByteArray,
        plaintext: ByteArray,
    ): ByteArray {
        require(publicKey.size == 1_600)
        val key = fnv(publicKey + labelPrefix.encodeToByteArray() + byteArrayOf(0) + label.encodeToByteArray(), 32)
        val associatedData = label.encodeToByteArray() + byteArrayOf(0) + context
        return publicKey + xChaCha20Poly1305Seal(key, ByteArray(24), associatedData, plaintext)
    }

    override fun x25519MlKemOpen(
        labelPrefix: String,
        label: String,
        context: ByteArray,
        x25519Secret: ByteArray,
        mlKemDecapsulationKey: ByteArray,
        sealed: ByteArray,
    ): ByteArray? {
        val publicKey = sealingKeyPair(x25519Secret, mlKemDecapsulationKey.copyOf(64))
            .let { it.x25519PublicKey + it.mlKemEncapsulationKey }
        if (sealed.size < 1_616 || !publicKey.contentEquals(sealed.copyOf(1_600))) return null
        val key = fnv(publicKey + labelPrefix.encodeToByteArray() + byteArrayOf(0) + label.encodeToByteArray(), 32)
        return xChaCha20Poly1305Open(
            key,
            ByteArray(24),
            label.encodeToByteArray() + byteArrayOf(0) + context,
            sealed.copyOfRange(1_600, sealed.size),
        )
    }

    override fun randomBytes(size: Int): ByteArray = random.nextBytes(size)

    /** A signing key whose public key is [publicKey]. */
    fun signingKey(seed: ByteArray): SigningKey {
        val publicKey = ed25519PublicKey(seed)
        return SigningKey { message -> signature(publicKey, message) }
    }

    /** A person's key of [seed]: [signingKey] and the ML-DSA-65 half, under [primitives]' labels. */
    fun personKey(
        primitives: Primitives,
        seed: ByteArray,
    ): PersonSigningKey = personSigningKey(primitives, seed, signingKey(seed))

    /** A device's key of [seed] for its `deviceAdd`: [signingKey] and the device's ML-DSA-65 half. */
    fun deviceKey(
        primitives: Primitives,
        seed: ByteArray,
    ): PersonSigningKey = deviceSigningKey(primitives, seed, signingKey(seed))

    private fun pqSignature(
        publicKey: ByteArray,
        message: ByteArray,
    ): ByteArray = fnv(byteArrayOf(10) + publicKey + message, 3_309)

    private fun signature(
        publicKey: ByteArray,
        message: ByteArray,
    ): ByteArray = fnv(byteArrayOf(5) + publicKey + message, 64)

    private fun tag(
        key: ByteArray,
        nonce: ByteArray,
        associatedData: ByteArray,
        ciphertext: ByteArray,
    ): ByteArray = fnv(
        byteArrayOf(6) + key + nonce + associatedData.size.toString().encodeToByteArray() + associatedData + ciphertext,
        16,
    )

    /** FNV-1a over [data], run once per eight bytes of output with the block's number mixed in. */
    private fun fnv(
        data: ByteArray,
        size: Int,
    ): ByteArray {
        val out = ByteArray(size)
        var block = 0
        while (block * 8 < size) {
            var hash = -0x340d631b7bdddcdbL xor block.toLong()
            for (byte in data) {
                hash = (hash xor (byte.toLong() and 0xff)) * 0x100000001b3L
            }
            hash = hash xor (hash ushr 29)
            for (i in 0 until 8) {
                val at = block * 8 + i
                if (at < size) out[at] = (hash ushr (8 * i)).toByte()
            }
            block++
        }
        return out
    }
}
