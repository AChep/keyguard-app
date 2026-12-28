package com.artemchep.keyguard.provider.nativeaccount.link

import app.cash.sqldelight.TransactionCallbacks
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.RelayNames
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.give.RoomCandidates
import com.artemchep.keyguard.feature.nativeaccount.give.roomCandidates
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.Handshakes
import com.artemchep.keyguard.feature.nativeaccount.pair.SessionProofs
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayDefaults
import com.artemchep.keyguard.provider.keyguard.transport.RelayEndpoint
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeDeviceSigningKey
import com.artemchep.keyguard.provider.nativeaccount.hasSupportedFormat
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import com.artemchep.keyguard.provider.nativeaccount.store.within
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeers
import com.artemchep.keyguard.provider.nativeaccount.sync.hasMailGiver
import com.artemchep.keyguard.provider.nativeaccount.sync.readFetchInputs
import com.artemchep.keyguard.provider.nativeaccount.transport.NativePeerName
import kotlin.io.encoding.Base64
import kotlin.time.Instant

/** The X25519 half of a `sessionKey`. */
private const val X25519_KEY_SIZE = 32

/**
 * One peer the device keeps a room with, and what the module says of the pair: the room's
 * name and signalling key, this device's name in it, the peer's X25519 key, the prologue,
 * and whether this device starts the handshake. It holds a secret, the signalling key:
 * [wipe] it.
 */
internal class NativeLinkPeer(
    val local: Id,
    val device: Id,
    val roomName: ByteArray,
    val signalKey: ByteArray,
    val name: NativePeerName,
    val peerKey: ByteArray,
    val prologue: ByteArray,
    val proofs: SessionProofs,
    val initiator: Boolean,
) {
    fun wipe() {
        signalKey.fill(0)
    }

    override fun toString(): String = "NativeLinkPeer(${name.wire}, initiator=$initiator)"
}

/**
 * What a link of one account does now, read under the lock: the relay, this device's X25519
 * secret, and the peers it may keep a room with, in the module's order (`give.roomCandidates`),
 * of which it keeps rooms by turns ([candidates], `give.roomTurn`). Only the peers' public part
 * is kept between two reads. [wipe] clears the derived secrets.
 */
internal class NativeLinkPlan(
    val endpoint: RelayEndpoint,
    val privateKey: ByteArray,
    val peers: List<NativeLinkPeer>,
    /** The [peers]' devices in order, each one's person, and the anchor, which holds the host's place. */
    val candidates: RoomCandidates,
    /**
     * A device may leave this one items, which the link fetches ([readFetchInputs]); the same
     * devices are those this one may leave items for. The link observes relay storage separately.
     */
    val hasMail: Boolean,
) {
    fun wipe() {
        privateKey.fill(0)
        peers.forEach(NativeLinkPeer::wipe)
    }

    override fun toString(): String = "NativeLinkPlan(${peers.size} peers)"
}

/**
 * What a plan is made from, read under the lock: the relay, this device's `sessionSecret` as
 * the token keeps it, the encoded signing seed and each candidate's public device keys,
 * and the [candidates] they are of.
 * No secret byte is made under the lock: [plan] makes them after, where a caller that is
 * cancelled can not drop them.
 */
internal class NativeLinkInputs(
    val endpoint: RelayEndpoint,
    private val sessionSecret: String,
    private val signingSeed: String,
    private val account: Id,
    private val me: Id,
    private val peers: List<Pair<Id, DeviceAddFields>>,
    private val hasMail: Boolean,
    private val candidates: RoomCandidates,
) {
    /** The plan, with its secrets: the caller wipes it. Wiped here on a way out that gives none. */
    fun plan(primitives: Primitives): NativeLinkPlan {
        val handshakes = Handshakes(primitives)
        val made = mutableListOf<NativeLinkPeer>()
        val secret = Base64.decode(sessionSecret)
        val privateKey = try {
            handshakeSecret(primitives, secret)
        } finally {
            secret.fill(0)
        }
        var plan: NativeLinkPlan? = null
        try {
            val signer = sessionSigner(primitives, signingSeed)
            peers.forEach { (peer, fields) ->
                val sessionKey = fields.sessionKey
                val names = RelayNames.of(primitives, privateKey, sessionKey, account, me, peer) ?: return@forEach
                val initiator = Handshakes.initiatesSession(me, peer)
                made += NativeLinkPeer(
                    local = me,
                    device = peer,
                    roomName = names.room.toByteArray(),
                    signalKey = names.signalKey,
                    name = if (names.signalName == 0) NativePeerName.ZERO else NativePeerName.ONE,
                    proofs = SessionProofs(primitives, signer, fields.publicKey),
                    peerKey = sessionKey.toByteArray().copyOf(X25519_KEY_SIZE),
                    prologue = if (initiator) {
                        handshakes.sessionPrologue(account, initiator = me, responder = peer)
                    } else {
                        handshakes.sessionPrologue(account, initiator = peer, responder = me)
                    },
                    initiator = initiator,
                )
            }
            val devices = made.mapTo(HashSet()) { it.device }
            plan = NativeLinkPlan(
                endpoint = endpoint,
                privateKey = privateKey,
                peers = made,
                candidates = candidates.filter { it in devices },
                hasMail = hasMail,
            )
            return plan
        } finally {
            if (plan == null) {
                privateKey.fill(0)
                made.forEach(NativeLinkPeer::wipe)
            }
        }
    }

    override fun toString(): String = "NativeLinkInputs(${peers.size} peers)"
}

/** Keep only the token's encoded value between handshakes. Decode and wipe per proof. */
private fun sessionSigner(
    primitives: Primitives,
    signingSeed: String,
) = PersonSigningKey { message ->
    val seed = Base64.decode(signingSeed)
    try {
        nativeDeviceSigningKey(primitives, seed).sign(message)
    } finally {
        seed.fill(0)
    }
}

/**
 * Reads what the plan of the account [accountId] is made from inside the caller's transaction,
 * at [now]. Null where the account is gone, in an unsupported format, or not on a device of its own;
 * or where its relay's address does not read.
 */
@Suppress("ReturnCount") // Each way an account has no link.
internal fun TransactionCallbacks.readLinkInputs(
    database: Database,
    accountId: String,
    primitives: Primitives,
    now: Instant,
    /** The vault's snapshots, which the statements are taken from in this transaction. */
    snapshots: NativeStatementSnapshots? = null,
): NativeLinkInputs? {
    val token = linkableToken(database, accountId) ?: return null
    val endpoint = token.relayEndpoint() ?: return null
    val keys = token.deviceKeys as? NativeAccountToken.DeviceKeys.InVault ?: return null
    val store = NativeAccountStore(database, token, primitives, shared = snapshots?.within(this))
    val statements = store.statements()
    val me = statements.device ?: return null
    val candidates = roomCandidates(
        store.giverState(),
        NativePeers(database, accountId).lastMetOfActive(store.giverState()),
        now.toEpochMilliseconds(),
    )
    // The keys as the statements' load decoded them, or, from a snapshot, the candidates' rows read at once.
    val peers = candidates.devices.zip(store.deviceFieldsOfEach(candidates.devices))
        .mapNotNull { (peer, fields) -> fields?.let { peer to it } }
    val hasMail = hasMailGiver(statements)
    val keyed = peers.mapTo(HashSet()) { it.first }
    return NativeLinkInputs(
        endpoint = endpoint,
        sessionSecret = keys.sessionSecret,
        signingSeed = keys.signingSeed,
        account = Id.parseHex(token.account),
        me = me,
        peers = peers,
        hasMail = hasMail,
        candidates = candidates.filter { it in keyed },
    )
}

/**
 * The X25519 secret of this device's Noise handshakes in an account, a session's and a
 * pairing's: the one the device's [sessionSecret] gives, as the module hands it
 * (`codec.SealingKeys.sessionX25519Secret`). The caller wipes it.
 */
internal fun handshakeSecret(
    primitives: Primitives,
    sessionSecret: ByteArray,
): ByteArray = SealingKeys.sessionX25519Secret(primitives, sessionSecret)

/**
 * Every possible room or mailbox peer has another non-void `deviceAdd`. One indexed lookup
 * suffices before leasing the link, even with storage off. The applied plan selects the rooms.
 */
internal fun hasLinkCandidate(
    database: Database,
    accountId: String,
): Boolean {
    val token = linkableToken(database, accountId)?.takeIf { it.relayEndpoint() != null }
    val device = token?.device?.let(Id::parseHex) ?: return false
    return database.nativeStatementQueries.getOtherDeviceAdd(accountId, device.toByteArray())
        .executeAsOneOrNull() != null
}

/**
 * The token of [accountId] where it may have a link: in a supported format, on a device whose own
 * keys are in the vault.
 */
internal fun linkableToken(
    database: Database,
    accountId: String,
): NativeAccountToken? = (
    database.accountQueries.getByAccountId(accountId).executeAsOneOrNull()?.data_
        as? NativeAccountToken
    )
    ?.takeIf(NativeAccountToken::isLinkable)

/** The format is supported and this device has its keys. */
internal val NativeAccountToken.isLinkable: Boolean
    get() = hasSupportedFormat && device != null && deviceKeys is NativeAccountToken.DeviceKeys.InVault

/**
 * The relay of the account, as linked devices name theirs ([KeyguardRelayDefaults]); null
 * where an address does not read.
 */
internal fun NativeAccountToken.relayEndpoint(): RelayEndpoint? = try {
    KeyguardRelayDefaults.endpoint(relayUrl = relayUrl, iceUrl = iceUrl, token = relayAccessToken)
} catch (_: IllegalArgumentException) {
    null
}
