package com.artemchep.keyguard.nativecrypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NativeCryptoX25519MlKemSealTest {
    private val prefix = "kg-test/v1/"
    private val label = "kg-test/v1/keybox"
    private val context = "account and person".encodeToByteArray()

    private class Receiver(
        val x25519PrivateKey: ByteArray,
        val mlKemPrivateKey: ByteArray,
        val publicKey: ByteArray,
    )

    private fun receiver(): Receiver {
        val x25519 = NativeCrypto.noise.generateKeyPair()
        val mlKem = NativeCrypto.primitives.mlKemKeyPairFromSeed(ByteArray(64) { it.toByte() })
        return Receiver(
            x25519PrivateKey = x25519.privateKey,
            mlKemPrivateKey = mlKem.privateKey,
            publicKey = x25519.publicKey + mlKem.publicKey,
        )
    }

    private fun open(
        receiver: Receiver,
        sealed: ByteArray,
        label: String = this.label,
        context: ByteArray = this.context,
    ) = NativeCrypto.primitives.x25519MlKemOpen(
        labelPrefix = prefix,
        label = label,
        context = context,
        x25519PrivateKey = receiver.x25519PrivateKey,
        mlKemPrivateKey = receiver.mlKemPrivateKey,
        sealed = sealed,
    )

    @Test
    fun aSealOpensOnlyWithItsLabelContextAndKey() {
        val receiver = receiver()
        val plaintext = "the keys of a collection".encodeToByteArray()
        val sealed = NativeCrypto.primitives.x25519MlKemSeal(
            labelPrefix = prefix,
            label = label,
            context = context,
            publicKey = receiver.publicKey,
            plaintext = plaintext,
        )
        assertEquals(plaintext.size + 1616, sealed.size)
        assertContentEquals(plaintext, open(receiver, sealed))

        val other = receiver().let {
            Receiver(NativeCrypto.noise.generateKeyPair().privateKey, it.mlKemPrivateKey, it.publicKey)
        }
        listOf(
            { open(receiver, sealed.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }) },
            { open(receiver, sealed.copyOf().also { it[40] = (it[40].toInt() xor 1).toByte() }) },
            { open(receiver, sealed.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 1).toByte() }) },
            { open(receiver, sealed, label = "kg-test/v1/mailbox") },
            { open(receiver, sealed, context = "another".encodeToByteArray()) },
            { open(receiver, sealed.copyOf(1615)) },
            { open(other, sealed) },
        ).forEach { call ->
            val failure = assertFailsWith<NativeCryptoException> { call() }
            assertEquals(NativeCryptoErrorCode.AUTHENTICATION_FAILED, failure.code)
        }
    }

    @Test
    fun unusablePublicKeysAndLabelsAreInvalid() {
        val receiver = receiver()
        val lowOrder = receiver.publicKey.copyOf().also { it.fill(0, 0, 32) }
        val short = receiver.publicKey.copyOf(1599)
        listOf(
            { NativeCrypto.primitives.x25519MlKemSeal(prefix, label, context, lowOrder, byteArrayOf()) },
            { NativeCrypto.primitives.x25519MlKemSeal(prefix, label, context, short, byteArrayOf()) },
            { NativeCrypto.primitives.x25519MlKemSeal(prefix, "", context, receiver.publicKey, byteArrayOf()) },
            { NativeCrypto.primitives.x25519MlKemSeal("café/", label, context, receiver.publicKey, byteArrayOf()) },
        ).forEach { call ->
            val failure = assertFailsWith<NativeCryptoException> { call() }
            assertEquals(NativeCryptoErrorCode.INVALID_ARGUMENT, failure.code)
        }
    }
}
