package com.artemchep.keyguard.provider.nativeaccount.link

import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.NATIVE_ACCOUNT_LABEL_PREFIX
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeyPair
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.give.RoomCandidates
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayDefaults
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class NativeLinkPlanTest {
    private fun id(value: Int) = Id.of(ByteArray(32) { value.toByte() })

    private fun inputs(): NativeLinkInputs {
        val keys = SealingKeys.of(Primitives(testNativeCrypto), ByteArray(32) { 1 })
        val peer = keys.publicKey
        keys.wipe()
        val peers = listOf(
            id(2) to peer,
            id(3) to peer,
            id(4) to PublicBytes(ByteArray(32)),
            id(5) to PublicBytes(ByteArray(peer.size)),
            id(6) to peer,
        )
        return NativeLinkInputs(
            endpoint = KeyguardRelayDefaults.endpoint(null, null),
            signingSeed = Base64.encode(ByteArray(32) { 3 }),
            sessionSecret = Base64.encode(ByteArray(32) { 2 }),
            account = id(1),
            me = id(3),
            peers = peers.map { (id, sessionKey) ->
                id to DeviceAddFields(PublicBytes(ByteArray(32)), sessionKey, PublicBytes(ByteArray(1_952)))
            },
            hasMail = false,
            candidates = RoomCandidates(peers.map { it.first }, emptyMap(), null),
        )
    }

    @Test
    fun `one X25519 secret serves the rooms and handshake without a sealing key pair`() {
        val crypto = RecordingCrypto()
        val plan = inputs().plan(Primitives(crypto))
        try {
            assertEquals(listOf(id(2), id(6)), plan.peers.map { it.device })
            assertEquals(listOf(id(2), id(6)), plan.candidates.devices)
            assertEquals(0, crypto.pairs)
            assertEquals(3, crypto.exchanges.size)
            assertEquals(2, crypto.signals.size)
            assertEquals(1, crypto.privateKeys.size)
            assertSame(crypto.privateKeys.single(), plan.privateKey)
            assertTrue(crypto.exchanges.all { it === plan.privateKey })
            assertTrue(crypto.inputs.all { it.wiped() })
            assertTrue(!plan.privateKey.wiped())
            assertTrue(plan.peers.all { !it.signalKey.wiped() })
        } finally {
            plan.wipe()
        }
        crypto.assertWiped()
    }

    @Test
    fun `a failure at each derivation wipes the input and all earlier secrets`() {
        val inputs = inputs()
        val success = RecordingCrypto()
        inputs.plan(Primitives(success)).wipe()
        for (index in success.inputs.indices) {
            val crypto = RecordingCrypto(failAt = index)
            assertFailsWith<IllegalStateException> { inputs.plan(Primitives(crypto)) }
            crypto.assertWiped()
        }
    }

    private class RecordingCrypto(private val failAt: Int? = null) : NativeAccountCrypto by testNativeCrypto {
        var pairs = 0
        val privateKeys = mutableListOf<ByteArray>()
        val exchanges = mutableListOf<ByteArray>()
        val inputs = mutableListOf<ByteArray>()
        val signals = mutableListOf<ByteArray>()

        override fun sealingKeyPair(
            x25519Secret: ByteArray,
            mlKemSeed: ByteArray,
        ): SealingKeyPair {
            pairs++
            return testNativeCrypto.sealingKeyPair(x25519Secret, mlKemSeed)
        }

        override fun x25519(
            secret: ByteArray,
            publicKey: ByteArray,
        ): ByteArray? {
            exchanges += secret
            return testNativeCrypto.x25519(secret, publicKey)
        }

        override fun hkdfSha256(
            key: ByteArray,
            salt: ByteArray,
            info: ByteArray,
            size: Int,
        ): ByteArray {
            inputs += key
            if (inputs.lastIndex == failAt) error("Injected derivation failure")
            val derived = testNativeCrypto.hkdfSha256(key, salt, info, size)
            when (info.decodeToString().substringBefore('\u0000')) {
                NATIVE_ACCOUNT_LABEL_PREFIX + "person/seal-x25519" -> privateKeys += derived
                NATIVE_ACCOUNT_LABEL_PREFIX + "signal" -> signals += derived
            }
            return derived
        }

        fun assertWiped() {
            assertTrue((inputs + privateKeys + signals).all { it.wiped() })
        }
    }
}

private fun ByteArray.wiped(): Boolean = all { it == 0.toByte() }
