package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.common.util.useAndClear
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSecrets
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.LinkedEnrollment
import com.artemchep.keyguard.feature.nativeaccount.pair.LinkedHistory
import com.artemchep.keyguard.feature.nativeaccount.pair.LinkedSender
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingSnapshot
import com.artemchep.keyguard.feature.p2psync.crypto.P2pCrypto
import com.artemchep.keyguard.feature.p2psync.crypto.P2pEncoding
import com.artemchep.keyguard.feature.p2psync.model.RosterDevice
import com.artemchep.keyguard.provider.keyguard.KeyguardAuthorityKey
import com.artemchep.keyguard.provider.keyguard.relayHostOrNull
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayDefaults
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeDeviceSigningKey
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonIgnoreUnknownKeys
import kotlin.io.encoding.Base64
import kotlin.time.Duration.Companion.days

/** The actual group nonce and both admitted identities, never the local "app" database key. */
@Serializable
internal data class Direction(
    val group: String,
    val from: String,
    val to: String,
) {
    fun reverse() = Direction(group, to, from)
}

@Serializable
internal data class ReceivingKey(
    val route: Direction,
    val generation: Long,
    val expires: Long,
    val publicKey: String,
)

@Serializable
internal data class SignedKey(
    val key: ReceivingKey,
    val signature: String,
)

@Serializable
internal data class GrantHeader(
    val route: Direction,
    val recipient: String,
    val created: Long,
    val expires: Long,
    val account: String,
    val type: NativeAccountToken.Type,
    val person: String,
    val device: String,
    val name: String,
    val relay: String?,
    val ice: String?,
    val storage: Boolean,
    val blob: String,
    val hash: String,
) {
    fun sender() = LinkedSender(
        Account(Id.parseHex(account), AccountType.valueOf(type.name)),
        Id.parseHex(person),
        Id.parseHex(device),
    )

    override fun toString() = "GrantHeader"
}

@Serializable
internal data class Grant(
    val header: GrantHeader,
    val box: String,
    val proof: String,
) {
    override fun toString() = "Grant"
}

@Serializable
internal data class GrantReply(
    val digest: String,
    val statement: String? = null,
    val proof: String? = null,
) {
    override fun toString() = "GrantReply"
}

/** One latest, independently numbered state per direction. An introduction survives until acknowledged. */
@OptIn(ExperimentalSerializationApi::class)
@JsonIgnoreUnknownKeys // Optional envelope fields only. Signed keys and headers stay strict.
@Serializable
internal data class InvitationPacket(
    val route: Direction,
    val revision: Long = 0,
    val key: SignedKey? = null,
    val spare: SignedKey? = null,
    val grant: Grant? = null,
    val reply: GrantReply? = null,
    val ack: String? = null,
    val rejected: Boolean = false,
    val consumed: Long = 0,
    /** The recipient may have slept through the original grant and its entire relay lifetime. */
    val expiredAt: Long? = null,
) {
    override fun toString() = "InvitationPacket"
}

/** A closed offer can still have an introduction in flight. No ciphertext or keys are retained. */
@Serializable
internal data class OfferedVault(
    val digest: String,
    val accountId: String,
    val account: String,
    val person: String,
    val device: String,
    val generation: Long,
) {
    override fun toString() = "OfferedVault"
}

/** Local only. No plaintext private key, app password, relay credential or opened approval is persisted. */
@OptIn(ExperimentalSerializationApi::class)
@JsonIgnoreUnknownKeys // Older local records can include the retired per-peer setup flag.
@Serializable
internal data class InvitationRecord(
    val outgoing: InvitationPacket,
    val incoming: InvitationPacket = InvitationPacket(outgoing.route.reverse()),
    val generation: Long = 0,
    val wrapped: String? = null,
    val spareWrapped: String? = null,
    val addedDevices: Map<String, String> = emptyMap(),
    val pendingAcceptance: String? = null,
    val rejectedAccounts: Set<String> = emptySet(),
    val closed: List<OfferedVault> = emptyList(),
    val missedAt: Long? = null,
    val accountId: String? = null,
    val published: Long = 0,
    val result: Result? = null,
    val removeBlob: String? = null,
) {
    enum class Result { Accepted, Declined, Withdrawn, Expired, Rejected, Unavailable }

    fun change(packet: InvitationPacket) = copy(outgoing = packet.copy(revision = outgoing.revision + 1))

    fun missed(now: Long) = (incoming.expiredAt ?: missedAt)?.let {
        it in (now - LinkedVaultProtocol.LIFE)..now
    } == true

    fun prepared(now: Long) = (outgoing.key?.key?.expires ?: 0L) > now

    fun needsKeys(now: Long) = !prepared(now) || (outgoing.spare?.key?.expires ?: 0L) <= now

    fun availableKey(now: Long): ReceivingKey? = if (outgoing.grant == null) {
        listOfNotNull(incoming.key, incoming.spare).map { it.key }.firstOrNull {
            it.expires > now && it.generation > outgoing.consumed
        }
    } else {
        null
    }

    // A sender may have already replaced an expired grant while we were offline.
    // Retire every skipped generation before looking for the current invitation.
    fun retireSpent(now: Long): InvitationRecord {
        val header = incoming.grant?.header
        val current = header?.takeIf { it.expires > now }
        var record = this
        while (record.outgoing.key != null) {
            val key = requireNotNull(record.outgoing.key).key
            val used = key.generation < incoming.consumed || (key.generation == incoming.consumed && current == null)
            if (key.expires > now && !used) break
            val missed = header?.expires?.takeIf { it <= now && key.generation == incoming.consumed }
            record = record.advance().copy(missedAt = missed ?: record.missedAt)
        }
        return record
    }

    fun advance() = change(outgoing.copy(key = outgoing.spare, spare = null))
        .copy(wrapped = spareWrapped, spareWrapped = null, missedAt = null)

    override fun toString() = "InvitationRecord"
}

private inline fun <reified T> T.wireBytes() = Json.encodeToString(this).encodeToByteArray()

internal class LinkedVaultProtocol(
    private val crypto: P2pCrypto,
    private val primitives: Primitives,
) {
    val enrollment = LinkedEnrollment(primitives)
    val history = LinkedHistory(primitives)

    fun keyId(key: ReceivingKey) = Base64.encode(primitives.hash("linked-receive/v1", key.wireBytes()))

    private fun context(header: GrantHeader) = primitives.hash("linked-header/v1", header.wireBytes())

    fun digest(grant: Grant) = primitives.hash("linked-offer/v1", context(grant.header) + Base64.decode(grant.box))

    /** The [digest] as replies and acknowledgements carry it. */
    fun grantId(grant: Grant) = Base64.encode(digest(grant))

    fun prepare(
        record: InvitationRecord,
        authority: KeyguardAuthorityKey,
        now: Long,
    ): InvitationRecord {
        // A password unlock may refill the reserve while a valid grant is in transit.
        // Keep its exact key until the grant is accepted, declined or expired.
        if (!record.needsKeys(now)) return record
        // The spare may have been issued later. A sender can already have used it
        // while the receiver was asleep, before the next mailbox fetch.
        val ready = record.retireSpent(now)
        val current = ready.outgoing.key
        val (first, wrapped) = if (current == null) {
            generate(record.outgoing.route, record.generation + 1, authority, now)
        } else {
            current to requireNotNull(ready.wrapped)
        }
        val generation = maxOf(record.generation, first.key.generation) + 1
        val (spare, spareWrapped) = generate(record.outgoing.route, generation, authority, now)
        return record.change(record.outgoing.copy(key = first, spare = spare)).copy(
            generation = generation,
            wrapped = wrapped,
            spareWrapped = spareWrapped,
            missedAt = ready.missedAt,
        )
    }

    private fun generate(
        route: Direction,
        generation: Long,
        authority: KeyguardAuthorityKey,
        now: Long,
    ): Pair<SignedKey, String> = crypto.randomBytes(KEY_SIZE).useAndClear { secret ->
        val keys = SealingKeys.of(primitives, secret)
        val publicKey = try {
            Base64.encode(keys.publicKey.toByteArray())
        } finally {
            keys.wipe()
        }
        val key = ReceivingKey(route, generation, now + KEY_LIFE, publicKey)
        val id = Base64.decode(keyId(key))
        val signed = SignedKey(key, Base64.encode(crypto.ed25519Sign(authority.seed, id)))
        val wrapped = primitives.kdf(authority.seed, WRAP_KEY, id, KEY_SIZE).useAndClear {
            primitives.box(it, WRAP, id, secret)
        }
        signed to Base64.encode(wrapped)
    }

    private fun validateKeys(
        packet: InvitationPacket,
        previous: InvitationPacket,
        peer: RosterDevice,
    ) {
        packet.spare?.let { require(it.key.generation > requireNotNull(packet.key).key.generation) }
        val known = listOfNotNull(previous.key, previous.spare).map { it.key }
        listOfNotNull(packet.key, packet.spare).forEach { signed ->
            val key = signed.key
            require(key.route == packet.route && key.generation > 0)
            require(key in known || known.all { key.generation > it.generation })
            require(Base64.decode(key.publicKey).size == PUBLIC_SIZE)
            require(
                crypto.ed25519Verify(
                    requireNotNull(P2pEncoding.base64UrlOrNull(peer.authorityPub)),
                    Base64.decode(keyId(key)),
                    Base64.decode(signed.signature),
                ),
            )
        }
    }

    fun validate(
        packet: InvitationPacket,
        previous: InvitationPacket,
        peer: RosterDevice,
    ) {
        require(packet.route == previous.route && packet.revision > previous.revision)
        require(packet.consumed >= previous.consumed)
        require(!packet.rejected || packet.ack != null)
        validateKeys(packet, previous, peer)
        packet.grant?.header?.let { h ->
            require(h.route == packet.route && h.created > 0 && h.expires > h.created)
            require(h.expires - h.created <= LIFE)
            require(h.blob.length == BLOB_ID_SIZE * 2 && h.blob.all { it in "0123456789abcdef" })
            require(h.name.length <= NAME_LIMIT && h.name.none { it.isISOControl() })
            require(h.relay == null || relayHostOrNull(h.relay) != null)
            require(h.ice == null || relayHostOrNull(h.ice) != null)
            KeyguardRelayDefaults.endpoint(h.relay, h.ice)
            h.sender()
        }
    }

    // A valid offer from a clock ahead of ours can be shown, but cannot be acted on yet.
    fun offered(
        record: InvitationRecord,
        now: Long,
    ): Grant? {
        val key = record.outgoing.key?.key ?: return null
        return record.incoming.grant?.takeIf {
            val h = it.header
            h.recipient == keyId(key) && now < h.expires && h.expires <= key.expires &&
                record.wrapped != null && record.outgoing.reply?.statement == null
        }
    }

    @Suppress("LongParameterList")
    fun issue(
        token: NativeAccountToken,
        name: String,
        seed: ByteArray,
        key: ReceivingKey,
        statements: PairingSnapshot,
        now: Long,
        ttl: Long,
    ): Pair<Grant, ByteArray> = crypto.randomBytes(KEY_SIZE).useAndClear { fileKey ->
        val blob = history.seal(statements, fileKey)
        val header = GrantHeader(
            key.route.reverse(), keyId(key), now, deadline(now, ttl, key),
            token.account, token.type, token.person, requireNotNull(token.device),
            name.filterNot { it.isISOControl() }.take(NAME_LIMIT),
            token.relayUrl, token.iceUrl, token.relayStorage,
            P2pEncoding.hex(crypto.randomBytes(BLOB_ID_SIZE)), Base64.encode(crypto.sha256(blob)),
        )
        require(header.expires > now)
        val box = ByteArray(GRANT_SIZE).useAndClear { plain ->
            fileKey.copyInto(plain)
            seed.copyInto(plain, KEY_SIZE)
            Base64.decode(token.sealingSecret).useAndClear { it.copyInto(plain, KEY_SIZE * 2) }
            primitives.seal(PublicBytes(Base64.decode(key.publicKey)), GRANT, context(header), plain)
        }
        val unsigned = Grant(header, Base64.encode(box), "")
        val keys = token.deviceKeys as NativeAccountToken.DeviceKeys.InVault
        val proof = Base64.decode(keys.signingSeed).useAndClear {
            enrollment.signOffer(nativeDeviceSigningKey(primitives, it), digest(unsigned))
        }
        unsigned.copy(proof = Base64.encode(proof)) to blob
    }

    fun <T> open(
        record: InvitationRecord,
        authority: KeyguardAuthorityKey,
        grant: Grant,
        block: (ByteArray, PersonSecrets) -> T,
    ): T {
        val id = Base64.decode(grant.header.recipient)
        val secret = primitives.kdf(authority.seed, WRAP_KEY, id, KEY_SIZE).useAndClear {
            requireNotNull(primitives.unbox(it, WRAP, id, Base64.decode(requireNotNull(record.wrapped))))
        }
        val keys = secret.useAndClear { SealingKeys.of(primitives, it) }
        val plaintext = try {
            requireNotNull(primitives.open(keys, GRANT, context(grant.header), Base64.decode(grant.box)))
        } finally {
            keys.wipe()
        }
        return plaintext.useAndClear { bytes ->
            require(bytes.size == GRANT_SIZE)
            bytes.copyOf(KEY_SIZE).useAndClear { fileKey ->
                bytes.copyOfRange(KEY_SIZE, KEY_SIZE * 2).useAndClear { seed ->
                    bytes.copyOfRange(KEY_SIZE * 2, bytes.size).useAndClear { sealing ->
                        block(fileKey, PersonSecrets(seed, sealing))
                    }
                }
            }
        }
    }

    companion object {
        fun deadline(
            now: Long,
            ttl: Long,
            key: ReceivingKey,
        ) = minOf(now + minOf(LIFE, ttl), key.expires)

        val LIFE = 7.days.inWholeMilliseconds
        private val KEY_LIFE = 90.days.inWholeMilliseconds
        private const val WRAP_KEY = "linked-wrap-key/v1"
        private const val WRAP = "linked-wrap/v1"
        private const val GRANT = "linked-grant/v1"
        private const val KEY_SIZE = 32
        private const val GRANT_SIZE = 3 * KEY_SIZE
        private const val PUBLIC_SIZE = 1600
        private const val BLOB_ID_SIZE = 32
        private const val NAME_LIMIT = 256
    }
}

internal fun LinkedVaultProtocol.pending(
    record: InvitationRecord,
    now: Long,
): Grant? = offered(record, now)?.takeIf { it.header.created <= now }
