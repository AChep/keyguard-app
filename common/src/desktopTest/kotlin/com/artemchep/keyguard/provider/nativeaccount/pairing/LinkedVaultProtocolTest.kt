package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.P2pAuthority
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.crypto.staging.DefaultStagingSpoolFactory
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.p2psync.clock.Hlc
import com.artemchep.keyguard.feature.p2psync.crypto.P2pEncoding
import com.artemchep.keyguard.feature.p2psync.model.RosterDevice
import com.artemchep.keyguard.provider.keyguard.KeyguardAuthorityKey
import com.artemchep.keyguard.provider.keyguard.crypto.NativeP2pCrypto
import com.artemchep.keyguard.provider.nativeaccount.NativeAccountFactory
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class LinkedVaultProtocolTest {
    private val crypto = NativeP2pCrypto(NativeCryptoGenerator())
    private val protocol = LinkedVaultProtocol(crypto, Primitives(testNativeCrypto))
    private val route = Direction("group", "laptop", "phone")

    @Test
    fun optionalEnvelopeFieldsAreIgnoredButNestedSignedStructuresStayStrict() {
        val record = InvitationRecord(InvitationPacket(route))
        val local = Json.encodeToString(record).dropLast(1) + ""","setupOffered":true}"""
        assertEquals(record, Json.decodeFromString<InvitationRecord>(local))
        val packet = Json.encodeToString(record.outgoing).dropLast(1) + ""","setupOffered":true}"""
        assertEquals(record.outgoing, Json.decodeFromString<InvitationPacket>(packet))
        val key = ReceivingKey(route, 1, 2, "public")
        val changed = Json.encodeToString(key).dropLast(1) + ""","another":true}"""
        assertFails { Json.decodeFromString<ReceivingKey>(changed) }
    }

    @Test
    fun receivingKeyRequiresAdmittedAuthorityAndExactPair() {
        val seed = crypto.randomBytes(32)
        val public = P2pEncoding.base64Url(testNativeCrypto.ed25519PublicKey(seed))
        val peer = RosterDevice(
            id = route.from,
            label = "Laptop",
            platform = "Linux",
            noisePub = "",
            signPub = "",
            authorityPub = public,
            addedAt = Hlc.MIN,
            addedBy = "",
        )
        KeyguardAuthorityKey(P2pAuthority(public, "", 1, ""), seed).use { authority ->
            val empty = InvitationPacket(route)
            val record = protocol.prepare(InvitationRecord(empty), authority, 1)
            val packet = record.outgoing
            val encoded = Json.encodeToString(packet)
            assertFalse(encoded.contains(requireNotNull(record.wrapped)))
            assertFalse(Json.encodeToString(record).contains(Base64.encode(seed)))
            protocol.validate(Json.decodeFromString(encoded), empty, peer)
            assertFails { protocol.validate(packet, packet, peer) }
            assertFails { protocol.validate(packet, empty.copy(route = route.reverse()), peer) }
            val key = requireNotNull(packet.key)
            val swapped = key.copy(key = key.key.copy(expires = key.key.expires + 1))
            assertFails { protocol.validate(packet.copy(key = swapped), empty, peer) }
            val changed = route.copy(group = "another group")
            assertFails { protocol.validate(packet.copy(route = changed), InvitationPacket(changed), peer) }
            assertEquals(record, protocol.prepare(record, authority, 2))
            val spare = requireNotNull(packet.spare)
            assertFalse(encoded.contains(requireNotNull(record.spareWrapped)))
            assertNotEquals(key.key.publicKey, spare.key.publicKey)
            assertFails { protocol.validate(packet.copy(spare = key), empty, peer) }
            val promoted = record.advance()
            assertEquals(spare, promoted.outgoing.key)
            assertEquals(record.spareWrapped, promoted.wrapped)
            assertNull(promoted.spareWrapped)
            val refilled = protocol.prepare(promoted, authority, 10)
            assertEquals(spare, refilled.outgoing.key)
            assertNotEquals(spare, refilled.outgoing.spare)
            protocol.validate(refilled.outgoing, packet, peer)
            val later = requireNotNull(refilled.outgoing.spare)
            val renewedAfterSleep = protocol.prepare(refilled, authority, spare.key.expires)
            assertEquals(later, renewedAfterSleep.outgoing.key)
            assertEquals(refilled.spareWrapped, renewedAfterSleep.wrapped)
            assertEquals(3L, refilled.generation)
        }
    }

    @Test
    fun invitationRequiresExactKeyAndValidTimeWindow() {
        val key = ReceivingKey(route, 1, 30, "public")
        val header = GrantHeader(
            route.reverse(), protocol.keyId(key), 10, 20,
            "account", NativeAccountToken.Type.Private, "person", "device", "name",
            null, null, false, "blob", "hash",
        )
        val grant = Grant(header, "box", "proof")
        val local = InvitationPacket(route, 1, SignedKey(key, "signature"))
        val record = InvitationRecord(
            outgoing = local,
            wrapped = "wrapped",
            incoming = InvitationPacket(route.reverse(), 1, grant = grant),
        )
        assertEquals(grant, protocol.pending(record, 15))
        val used = record.copy(incoming = record.incoming.copy(consumed = 1))
        assertEquals(used, used.retireSpent(15))
        val expired = used.retireSpent(21)
        assertNull(expired.wrapped)
        assertNull(expired.outgoing.key)
        assertEquals(20L, expired.missedAt)
        val notice = used.incoming.copy(grant = null, expiredAt = 20)
        assertEquals(true, used.copy(incoming = notice).missed(21))
        assertEquals(grant, protocol.pending(record.copy(outgoing = local.copy(reply = GrantReply("old"))), 15))
        val accepting = local.copy(reply = GrantReply("in flight", "statement", "proof"))
        assertNull(protocol.pending(record.copy(outgoing = accepting), 15))
        assertNull(protocol.pending(record, 9))
        assertNull(protocol.pending(record, 21))
        assertNull(protocol.pending(record.copy(wrapped = null), 15))
        val rotated = local.copy(key = SignedKey(key.copy(generation = 2), "signature"))
        assertNull(protocol.pending(record.copy(outgoing = rotated), 15))
    }

    @Test
    fun onlyTheReviewedGrantOpensAndNoBearerTokenTravels() {
        val factory = NativeAccountFactory(testNativeCrypto, NativeKeyWrapping(NoNativeHardwareKey()))
        val authority = P2pAuthority("public", "", 1, "")
        KeyguardAuthorityKey(authority, crypto.randomBytes(32)).use { approved ->
            val record = protocol.prepare(InvitationRecord(InvitationPacket(route)), approved, 1)
            val key = requireNotNull(record.outgoing.key).key
            factory.draft("Owner").use { draft ->
                val token = factory.token(draft, "secret").copy(relayAccessToken = "private-token")
                NativePairingStages(DefaultStagingSpoolFactory()) {}.use { stages ->
                    val rows = stages.create()
                    rows.append(draft.account.genesis.bytes)
                    rows.append(draft.account.deviceAdd.bytes)
                    val (grant, blob) = protocol.issue(
                        token,
                        "Owner",
                        draft.secrets.personSigningSeed,
                        key,
                        rows.seal(),
                        2,
                        100,
                    )
                    val encoded = Json.encodeToString(grant)
                    assertFalse(encoded.contains("private-token"))
                    assertFalse(encoded.contains(token.sealingSecret))
                    assertFalse(encoded.contains(Base64.encode(draft.secrets.personSigningSeed)))
                    protocol.open(record, approved, grant) { file, secrets ->
                        assertContentEquals(draft.secrets.personSigningSeed, secrets.signingSeed)
                        assertContentEquals(draft.secrets.sealingSecret, secrets.sealingSecret)
                        assertEquals(2, protocol.history.open(blob, file, stages.create()).size)
                    }
                    val changed = grant.copy(header = grant.header.copy(name = "Another vault"))
                    assertFails { protocol.open(record, approved, changed) { _, _ -> Unit } }
                    KeyguardAuthorityKey(authority, crypto.randomBytes(32)).use { other ->
                        assertFails { protocol.open(record, other, grant) { _, _ -> Unit } }
                    }
                }
            }
        }
    }

    @Test
    fun historyAuthenticatesOrderingLengthAndEndAcrossPieces() {
        val key = crypto.randomBytes(32)
        val rows = listOf(crypto.randomBytes(65530), crypto.randomBytes(65530), crypto.randomBytes(60))
        NativePairingStages(DefaultStagingSpoolFactory()) {}.use { stages ->
            val input = stages.create()
            rows.forEach { input.append(PublicBytes(it)) }
            val blob = protocol.history.seal(input.seal(), key)
            val result = protocol.history.open(blob, key, stages.create())
            assertEquals(rows.size, result.size)
            rows.forEachIndexed { index, bytes -> assertContentEquals(bytes, result[index]) }
            assertFails { protocol.history.open(blob.dropLast(1).toByteArray(), key, stages.create()) }
            assertFails { protocol.history.open(blob.copyOf(blob.size / 3 * 2), key, stages.create()) }
            assertFails { protocol.history.open(blob, crypto.randomBytes(32), stages.create()) }
            val reordered = blob.copyOf()
            blob.copyInto(reordered, 0, blob.size / 3, blob.size / 3 * 2)
            assertFails { protocol.history.open(reordered, key, stages.create()) }
        }
    }
}
