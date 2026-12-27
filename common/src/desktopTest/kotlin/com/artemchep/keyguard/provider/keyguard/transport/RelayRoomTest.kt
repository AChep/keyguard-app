package com.artemchep.keyguard.provider.keyguard.transport

import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.feature.p2psync.model.SyncScope
import com.artemchep.keyguard.nativecrypto.NativeCryptoNoise
import com.artemchep.keyguard.nativecrypto.NativeCryptoPrimitives
import com.artemchep.keyguard.nativecrypto.NativeNoiseKeyPair
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RelayRoomTest {
    private val crypto = NativeCryptoGenerator()
    private val groupKey = ByteArray(32) { (it * 3).toByte() }

    @Test
    fun `an invite room derives from its secret`() {
        val secret = ByteArray(32) { it.toByte() }
        val invite = RelayRoom.forInvite(secret, crypto)
        assertTrue(RelayCodec.isRoomId(invite.id))
        assertEquals(invite.id, RelayRoom.forInvite(secret.copyOf(), crypto).id)
        // Computed outside of the app: a device with another version must find the same room.
        assertEquals("0239af30a8755c3ee114cef293e916c3ffe224801fa16c2ee42450879bd25f32", invite.id)
        assertEquals(
            "0ac52320b8f6dbd52670b33efb00998806c7ca86141bc7fafb21ee3fd1bb3e23" +
                "7a32e444439de922f092f64f1b8a12385504b8e01c18764d2e84bc97247631a7",
            invite.signalingKey.data.toHexString(),
        )
    }

    @Test
    fun `a pair room derives from the shared secret, the group key and both keys`() {
        val shared = ByteArray(32) { 7 }
        val a = ByteArray(32) { 1 }
        val b = ByteArray(32) { 2 }
        val room = RelayRoom.forPair(shared, groupKey, a, b, null, SyncScope.APP, crypto)
        assertTrue(RelayCodec.isRoomId(room.id))
        // Computed outside of the app: a device with another version must find the same room.
        assertEquals("479c54e1f7ab7c628f11caa952c8b32bb7ffc4ac4c9ffef0a7756f3459432e15", room.id)
        assertEquals(
            "c900a2044355239b733ddc3eba37077669fcbfdcdc586fb00bab8c0652c31666" +
                "4ef769a7f05edd46c6b196a8c4327514a4afefaa1b50f6281963c7793bc9cee7",
            room.signalingKey.data.toHexString(),
        )
        // Both devices name the same room, whichever key is theirs.
        assertEquals(room.id, RelayRoom.forPair(shared, groupKey, b, a, null, SyncScope.APP, crypto).id)
        // Another secret, group or device is another room.
        assertNotEquals(room.id, RelayRoom.forPair(ByteArray(32) { 8 }, groupKey, a, b, null, SyncScope.APP, crypto).id)
        assertNotEquals(room.id, RelayRoom.forPair(shared, ByteArray(32), a, b, null, SyncScope.APP, crypto).id)
        val other = ByteArray(32) { 3 }
        assertNotEquals(room.id, RelayRoom.forPair(shared, groupKey, a, other, null, SyncScope.APP, crypto).id)
        assertNotEquals(room.id, RelayRoom.forInvite(shared, crypto).id)
        // The items the two devices leave for each other are named from the same secret, whatever the ML-KEM keys are.
        val kemKeys = NativeCryptoPrimitives.mlKemGenerate()
        val kem = assertNotNull(PairKemKeys.ofOrNull(kemKeys.privateKey, kemKeys.publicKey))
        val mailbox = assertNotNull(RelayRoom.forPair(shared, groupKey, a, b, kem, SyncScope.APP, crypto).mailbox)
        assertEquals("ba0ff6c45002b1db18bc43182c3548f0c3d10a992a49977bf36d9568ca612333", mailbox.outbox.stateId)
        assertEquals("ddd11dee67ea1f4adfbc349ed7327be5ab98f454dfaa0514b692bcc6f38d2b64", mailbox.inbox.stateId)
    }

    @Test
    fun `two devices find the room of their pair, and a third device another one`() {
        val a = NativeCryptoNoise.generateKeyPair()
        val b = NativeCryptoNoise.generateKeyPair()
        val c = NativeCryptoNoise.generateKeyPair()

        fun room(self: NativeNoiseKeyPair, peer: ByteArray): String {
            val shared = NativeCryptoPrimitives.x25519(self.privateKey, peer)
            return RelayRoom.forPair(shared, groupKey, self.publicKey, peer, null, SyncScope.APP, crypto).id
        }
        assertEquals(room(a, b.publicKey), room(b, a.publicKey))
        // The third device knows both public keys and the group key, but not the pair's secret.
        assertNotEquals(room(a, b.publicKey), room(c, b.publicKey))
        assertNotEquals(room(a, b.publicKey), room(c, a.publicKey))
    }
}
