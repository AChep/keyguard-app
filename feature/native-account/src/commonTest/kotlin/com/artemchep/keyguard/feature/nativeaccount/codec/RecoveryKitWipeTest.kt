package com.artemchep.keyguard.feature.nativeaccount.codec

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** The failure [ThrowingCrypto] throws. */
private class Thrown(at: Int) : IllegalStateException("thrown at call $at")

/**
 * A [FakeCrypto] that throws at its [throwAt]th call, and keeps every array that may hold a
 * secret: each one it hands out (a hash, a derived key, an opened plaintext, an ML-KEM
 * decapsulation key), and each one handed to it as a key or a seed.
 */
private class ThrowingCrypto(private val throwAt: Int) : NativeAccountCrypto {
    private val fake = FakeCrypto()

    private var calls = 0

    /** Every array that may hold a secret, by identity. */
    val secrets = mutableListOf<ByteArray>()

    /** `true` once a call was made after the one that throws: what was asked of it all ran. */
    val ranThrough: Boolean get() = calls < throwAt

    private fun <T> call(block: () -> T): T {
        calls++
        if (calls == throwAt) throw Thrown(throwAt)
        return block()
    }

    override fun sha256(data: ByteArray): ByteArray = call {
        secrets += data
        fake.sha256(data).also { secrets += it }
    }

    override fun hkdfSha256(
        key: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        size: Int,
    ): ByteArray = call {
        secrets += key
        fake.hkdfSha256(key, salt, info, size).also { secrets += it }
    }

    override fun x25519(
        secret: ByteArray,
        publicKey: ByteArray,
    ): ByteArray? = call { fake.x25519(secret, publicKey) }

    override fun xChaCha20Poly1305Seal(
        key: ByteArray,
        nonce: ByteArray,
        associatedData: ByteArray,
        plaintext: ByteArray,
    ): ByteArray = call { fake.xChaCha20Poly1305Seal(key, nonce, associatedData, plaintext) }

    override fun xChaCha20Poly1305Open(
        key: ByteArray,
        nonce: ByteArray,
        associatedData: ByteArray,
        ciphertext: ByteArray,
    ): ByteArray? = call {
        fake.xChaCha20Poly1305Open(key, nonce, associatedData, ciphertext)?.also { secrets += it }
    }

    override fun ed25519Verify(
        publicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean = call { fake.ed25519Verify(publicKey, message, signature) }

    override fun ed25519PublicKey(seed: ByteArray): ByteArray = call {
        secrets += seed
        fake.ed25519PublicKey(seed)
    }

    override fun mlDsaPublicKey(seed: ByteArray): ByteArray = call {
        secrets += seed
        fake.mlDsaPublicKey(seed)
    }

    override fun mlDsaSign(
        seed: ByteArray,
        message: ByteArray,
    ): ByteArray = call {
        secrets += seed
        fake.mlDsaSign(seed, message)
    }

    override fun mlDsaVerify(
        publicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean = call { fake.mlDsaVerify(publicKey, message, signature) }

    override fun sealingKeyPair(
        x25519Secret: ByteArray,
        mlKemSeed: ByteArray,
    ): SealingKeyPair = call {
        secrets += x25519Secret
        secrets += mlKemSeed
        fake.sealingKeyPair(x25519Secret, mlKemSeed).also { secrets += it.mlKemDecapsulationKey }
    }

    override fun isUsablePublicKey(
        kind: PublicKeyKind,
        publicKey: ByteArray,
    ): Boolean = call { fake.isUsablePublicKey(kind, publicKey) }

    override fun x25519MlKemSeal(
        labelPrefix: String,
        label: String,
        context: ByteArray,
        publicKey: ByteArray,
        plaintext: ByteArray,
    ): ByteArray = call { fake.x25519MlKemSeal(labelPrefix, label, context, publicKey, plaintext) }

    override fun x25519MlKemOpen(
        labelPrefix: String,
        label: String,
        context: ByteArray,
        x25519Secret: ByteArray,
        mlKemDecapsulationKey: ByteArray,
        sealed: ByteArray,
    ): ByteArray? = call {
        fake.x25519MlKemOpen(labelPrefix, label, context, x25519Secret, mlKemDecapsulationKey, sealed)
    }

    override fun randomBytes(size: Int): ByteArray = call { fake.randomBytes(size) }
}

/**
 * The recovery kit's code, its box and the keys made from a person's secrets leave nothing of a
 * secret behind them: with a crypto that throws at each of its calls in
 * turn, every array the module made is wiped, and what it hands out is handed out only whole.
 */
class RecoveryKitWipeTest {
    private val fixture = CodecFixture()
    private val code = bytes(7, 32)

    private val genesis = fixture.statements.read(
        fixture.statements.write(
            StatementFields(
                StatementCommon(null, null, 1u, emptyList()),
                GenesisFields(
                    type = com.artemchep.keyguard.feature.nativeaccount.model.AccountType.Private,
                    signKey = fixture.personSignKey,
                    sealKey = fixture.sealing.publicKey,
                    name = id(1),
                    version = 1u,
                    kit = RecoveryKit(fixture.primitives).commitment(code),
                    pqSignKey = fixture.personPqSignKey,
                ),
            ),
            fixture.person,
        ),
    ).ok()

    private val box = RecoveryKit(fixture.primitives).let { kit ->
        val secrets = PersonSecrets(fixture.personSeed.copyOf(), fixture.sealingSecret.copyOf())
        kit.readBox(kit.writeBox(genesis.id, genesis.id, code, secrets, fixture.person)).ok()
    }

    /**
     * Runs [block] with a crypto that throws at its first call, then its second, and so on,
     * until a run passes every call; after each, every array that may hold a secret, but the
     * caller's [owned] and what [block] handed back and the test wiped, is all zeros.
     */
    private fun eachCallThrowing(
        owned: (ThrowingCrypto) -> List<ByteArray> = { emptyList() },
        block: (Primitives) -> Unit,
    ) {
        var at = 1
        while (true) {
            val crypto = ThrowingCrypto(at)
            try {
                block(Primitives(crypto))
            } catch (_: Thrown) {
                // As a native error other than a failed check would.
            }
            val kept = owned(crypto)
            crypto.secrets.filter { secret -> kept.none { it === secret } }.forEach { secret ->
                assertTrue(secret.all { it == 0.toByte() }, "A secret is left with the call $at throwing.")
            }
            if (crypto.ranThrough) return
            at++
            if (at > MAX_CALLS) fail("More than $MAX_CALLS calls.")
        }
    }

    @Test
    fun `opening a box leaves the box key the plaintext and the secrets wiped a call that throws too`() {
        var opened = 0
        val owned = code.copyOf()
        eachCallThrowing(owned = { listOf(owned) }) { primitives ->
            val recovery = RecoveryKit(primitives).recover(owned, box, genesis)
            val secrets = assertIs<Recovery.Recovered>(recovery).secrets
            assertContentEquals(fixture.personSeed, secrets.signingSeed)
            assertContentEquals(fixture.sealingSecret, secrets.sealingSecret)
            // Handed out: the caller's, wiped as a caller does.
            secrets.signingSeed.fill(0)
            secrets.sealingSecret.fill(0)
            opened++
        }
        assertTrue(opened == 1)
    }

    @Test
    fun `a box refused at check 4 leaves the secrets it opened wiped`() {
        val other = RecoveryKit(fixture.primitives).let { kit ->
            val secrets = PersonSecrets(bytes(9, 32), fixture.sealingSecret.copyOf())
            kit.readBox(kit.writeBox(genesis.id, genesis.id, code, secrets, fixture.person)).ok()
        }
        val owned = code.copyOf()
        eachCallThrowing(owned = { listOf(owned) }) { primitives ->
            assertIs<Recovery.Refused>(RecoveryKit(primitives).recover(owned, other, genesis))
        }
    }

    @Test
    fun `the sealing keys of a secret leave what they derive wiped a call that throws too`() {
        val owned = fixture.sealingSecret.copyOf()
        eachCallThrowing(owned = { listOf(owned) }) { primitives ->
            val keys = SealingKeys.of(primitives, owned)
            keys.wipe()
        }
    }

    @Test
    fun `the paper form and its reading leave the check's hash wiped a call that throws too`() {
        val owned = code.copyOf()
        var paper: CharArray? = null
        eachCallThrowing(owned = { listOf(owned) }) { primitives ->
            paper = RecoveryKit(primitives).paper(owned)
        }
        val written = assertNotNull(paper)
        eachCallThrowing(owned = { listOf(owned) }) { primitives ->
            val read = assertNotNull(RecoveryKit(primitives).codeOf(written))
            assertContentEquals(owned, read)
            read.fill(0)
        }
    }

    // ---------------------------------------------------------------------------- the plaintext

    private fun plaintext(vararg extra: Pair<Int, CborItem>): ByteArray = encodeCbor(
        cborMap(
            3 to CborBytes(fixture.personSeed.copyOf()),
            4 to CborBytes(fixture.sealingSecret.copyOf()),
            *extra,
        ),
    )

    /** What reading [plaintext] gives, with every array decoding copied out of it, and their content as copied. */
    private fun inside(plaintext: ByteArray): Triple<PersonSecrets?, List<ByteArray>, List<ByteArray>> {
        val taken = mutableListOf<ByteArray>()
        val contents = mutableListOf<ByteArray>()
        val secrets = secretsInside(plaintext) { copy ->
            taken += copy
            contents += copy.copyOf()
        }
        return Triple(secrets, taken, contents)
    }

    @Test
    fun `a plaintext refused after its secrets were decoded keeps no copy of them`() {
        val whole = plaintext()
        val refused = mapOf(
            // An even key this build does not know: the box waits, and restores nobody.
            "waits" to plaintext(6 to CborUInt(1u)),
            // The decoder stops halfway through the sealing secret, after the seed.
            "truncated" to whole.copyOf(whole.size - 1),
            "missing sealing secret" to encodeCbor(cborMap(3 to CborBytes(fixture.personSeed.copyOf()))),
        )
        refused.forEach { (what, bytes) ->
            val (secrets, taken, contents) = inside(bytes)
            assertNull(secrets, what)
            assertTrue(contents.any { it.contentEquals(fixture.personSeed) }, "$what: the seed was not decoded.")
            taken.forEach { copy -> assertTrue(copy.all { it == 0.toByte() }, "$what: a decoded copy is left.") }
        }
    }

    @Test
    fun `a plaintext that passes hands out copies and keeps none of its own`() {
        val (secrets, taken, _) = inside(plaintext())
        assertNotNull(secrets)
        assertContentEquals(fixture.personSeed, secrets.signingSeed)
        assertContentEquals(fixture.sealingSecret, secrets.sealingSecret)
        taken.forEach { copy ->
            assertTrue(copy !== secrets.signingSeed && copy !== secrets.sealingSecret)
            assertTrue(copy.all { it == 0.toByte() }, "A decoded copy is left.")
        }
    }

    private companion object {
        const val MAX_CALLS = 1_000
    }
}
