package com.artemchep.keyguard.provider.nativeaccount.transport

import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.service.crypto.CipherEncryptor
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.feature.nativeaccount.pair.PAIR_SUITE
import com.artemchep.keyguard.feature.nativeaccount.pair.SESSION_SUITE
import com.artemchep.keyguard.feature.nativeaccount.pair.SessionProfiles
import com.artemchep.keyguard.feature.nativeaccount.pair.SessionProofs
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.feature.p2psync.transport.ConnectRole
import com.artemchep.keyguard.feature.p2psync.transport.NOISE_HANDSHAKE_TIMEOUT_MS
import com.artemchep.keyguard.provider.keyguard.session.KeyguardOpenStreams
import com.artemchep.keyguard.provider.keyguard.session.KeyguardRoom
import com.artemchep.keyguard.provider.keyguard.session.KeyguardRoomConnector
import com.artemchep.keyguard.provider.keyguard.session.KeyguardRoomSpec
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardIceServers
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayConnector
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardTransportFactory
import com.artemchep.keyguard.provider.keyguard.transport.NoiseByteStream
import com.artemchep.keyguard.provider.keyguard.transport.NoisePinException
import com.artemchep.keyguard.provider.keyguard.transport.NoiseSuite
import com.artemchep.keyguard.provider.keyguard.transport.RelayClient
import com.artemchep.keyguard.provider.keyguard.transport.RelayEndpoint
import com.artemchep.keyguard.provider.keyguard.transport.RelayForwardTransport
import com.artemchep.keyguard.provider.keyguard.transport.RelayRoom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The name a device goes by in the signaling of a room of two: `0` or `1`. So the
 * signaling names neither an account nor a device.
 */
enum class NativePeerName(
    /** The name on the wire, inside the sealed signaling. */
    val wire: String,
) {
    ZERO("0"),
    ONE("1"),
    ;

    /** The name of the other device of the room. */
    val other: NativePeerName get() = if (this == ZERO) ONE else ZERO
}

/**
 * Why an attempt of [NativePeerRoom.connect] got no stream.
 * The message names the [reason] only; the cause names no key either.
 */
class NativePeerException(
    val reason: Reason,
    cause: Throwable? = null,
) : Exception("native_peer_${reason.name.lowercase()}", cause) {
    enum class Reason {
        /** No transport connected the two devices. */
        CONNECT,

        /**
         * The Noise handshake failed: the peer used another key, prologue or secret than
         * this side expects, or the stream ended or timed out.
         */
        HANDSHAKE,

        /** The peer sent another static key than the one this side expects. */
        PEER_KEY,

        /** The room ended first: its scope was cancelled, or its relay connector closed. */
        CLOSED,
    }
}

/**
 * One room of two devices and the Noise handshake they run in it, see
 * [NativePeerConnector.session] and [NativePeerConnector.pairing]. It holds the keys it is
 * given, not copies.
 */
class NativePeerSpec internal constructor(
    val endpoint: RelayEndpoint,
    internal val room: RelayRoom,
    /** The name of this side in the room; the peer goes by the other one. */
    val name: NativePeerName,
    /** `false` keeps direct connections off the local network. */
    val allowLocalNetwork: Boolean,
    /**
     * `true` connects over relay forwarding only, whatever transports the connector races: its
     * credit stops a peer that sends faster than this side reads ([RelayForwardTransport]).
     * A pairing's is: WebRTC bounds neither a message it reassembles nor what it receives ahead
     * of the reader (`util/webrtc/README.md`).
     */
    val relayOnly: Boolean,
    internal val suite: NoiseSuite,
    /** Whether this side starts the handshake; it is the initiator of the connection too. */
    val initiator: Boolean,
    internal val localPrivateKey: ByteArray,
    internal val remotePublicKey: ByteArray?,
    internal val psk: ByteArray?,
    internal val pinnedRemoteStatic: ByteArray?,
    internal val prologue: ByteArray,
    internal val proofs: SessionProofs?,
    internal val prepare: (suspend () -> NativePeerRoom.SessionPolicy)? = null,
) {
    init {
        require((prepare != null) == (proofs != null))
        require((remotePublicKey != null) == (proofs != null))
        require((psk != null) == (proofs == null))
        require(suite == if (proofs == null) NoiseSuite.XX_HFS_PSK3 else NoiseSuite.KK_HFS)
    }

    override fun toString(): String = "NativePeerSpec(${suite.name}, ${name.wire})"
}

/**
 * Gets a Noise stream to one peer device from values its caller worked out: the room, the
 * names, the keys and the prologue. It knows nothing of the rules of an account. It runs on
 * the transport of linked devices: the room through [relayConnector] and the transports of
 * [transportFactory], see [KeyguardRoomConnector], or relay forwarding alone for a spec that
 * is [relayOnly][NativePeerSpec.relayOnly]; give it a [relayConnector] and
 * [iceServers] of the caller's own, such as a
 * [com.artemchep.keyguard.provider.keyguard.transport.ClosableKeyguardRelayConnector], so
 * the relay sees nothing it shares with other accounts.
 *
 * [join] keeps the room open while its block runs. The caller decides when to attempt
 * [NativePeerRoom.connect] again, including while a session is running.
 */
class NativePeerConnector(
    relayConnector: KeyguardRelayConnector,
    iceServers: KeyguardIceServers,
    transportFactory: KeyguardTransportFactory,
    private val cryptoGenerator: CryptoGenerator,
    cipherEncryptor: CipherEncryptor,
) {
    private val roomConnector = KeyguardRoomConnector(
        relayConnector = relayConnector,
        iceServers = iceServers,
        transportFactory = transportFactory,
        cryptoGenerator = cryptoGenerator,
        cipherEncryptor = cipherEncryptor,
    )

    /** The rooms of a spec that is [relayOnly][NativePeerSpec.relayOnly]. */
    private val relayRoomConnector = KeyguardRoomConnector(
        relayConnector = relayConnector,
        iceServers = iceServers,
        transportFactory = KeyguardTransportFactory.RelayOnly,
        cryptoGenerator = cryptoGenerator,
        cipherEncryptor = cipherEncryptor,
    )

    /**
     * A session: the room named by the 32 bytes of [roomName] whose signaling [signalingKey],
     * 64 bytes, seals, see [RelayRoom.of]; this side goes by [name] in it. The handshake is
     * `Noise_KKhfs` with this side's X25519 [localPrivateKey], the peer's [peerPublicKey],
     * and the whole [prologue]. Both devices authenticate the resulting transcript with
     * [proofs] before a stream is handed out. The side that [initiator] says starts it.
     */
    // One argument per value the caller works out.
    @Suppress("LongParameterList")
    internal fun session(
        endpoint: RelayEndpoint,
        roomName: ByteArray,
        signalingKey: ByteArray,
        name: NativePeerName,
        localPrivateKey: ByteArray,
        peerPublicKey: ByteArray,
        proofs: SessionProofs,
        prepare: suspend () -> NativePeerRoom.SessionPolicy,
        prologue: ByteArray,
        initiator: Boolean,
        allowLocalNetwork: Boolean = true,
    ): NativePeerSpec = NativePeerSpec(
        endpoint = endpoint,
        room = RelayRoom.of(roomName, signalingKey),
        name = name,
        allowLocalNetwork = allowLocalNetwork,
        relayOnly = false,
        suite = NoiseSuite.KK_HFS,
        initiator = initiator,
        localPrivateKey = localPrivateKey,
        remotePublicKey = peerPublicKey,
        psk = null,
        pinnedRemoteStatic = null,
        proofs = proofs,
        prepare = prepare,
        prologue = prologue,
    )

    /**
     * A pairing: the room of a pairing code with the secret [codeSecret], named and keyed as
     * linked devices do, see [RelayRoom.forInvite]. The side that [showsCode] goes by `0`;
     * the side that read it goes by `1`, starts the handshake, and meets only the device
     * with the [expectedPeerKey] of the code, which only it gives. The handshake is
     * `Noise_XXhfs+psk3` with this side's X25519 [localPrivateKey] and the
     * whole [prologue]. It connects over relay forwarding only ([NativePeerSpec.relayOnly]).
     *
     * `Noise_XXhfs+psk3` ends for the side that read the code as it sends its last message:
     * with another secret it gets a stream, which ends before anything arrives on it.
     */
    // One argument per value the caller works out.
    @Suppress("LongParameterList")
    fun pairing(
        endpoint: RelayEndpoint,
        codeSecret: ByteArray,
        showsCode: Boolean,
        localPrivateKey: ByteArray,
        prologue: ByteArray,
        expectedPeerKey: ByteArray?,
        allowLocalNetwork: Boolean = true,
        profile: Int = PAIR_SUITE,
    ): NativePeerSpec {
        require(profile == PAIR_SUITE && profile == NoiseSuite.XX_HFS_PSK3.id.toInt())
        require(showsCode == (expectedPeerKey == null)) {
            "Only the side that read the code expects a key, and it does"
        }
        return NativePeerSpec(
            endpoint = endpoint,
            room = RelayRoom.forInvite(codeSecret, cryptoGenerator),
            name = if (showsCode) NativePeerName.ZERO else NativePeerName.ONE,
            allowLocalNetwork = allowLocalNetwork,
            relayOnly = true,
            suite = NoiseSuite.XX_HFS_PSK3,
            initiator = !showsCode,
            localPrivateKey = localPrivateKey,
            remotePublicKey = null,
            psk = codeSecret,
            pinnedRemoteStatic = expectedPeerKey,
            proofs = null,
            prologue = prologue,
        )
    }

    /**
     * Joins the room of [spec] and runs [block] in it. Leaving [block] leaves the room, and
     * closes every stream [NativePeerRoom.connect] made in it.
     *
     * @throws com.artemchep.keyguard.provider.keyguard.transport.TransportException when
     *   the relay connector closes meanwhile.
     */
    suspend fun <T> join(
        spec: NativePeerSpec,
        block: suspend CoroutineScope.(NativePeerRoom) -> T,
    ): T {
        val streams = KeyguardOpenStreams()
        val roomSpec = KeyguardRoomSpec(
            endpoint = spec.endpoint,
            room = spec.room,
            localDeviceId = spec.name.wire,
            allowLocalNetwork = spec.allowLocalNetwork,
        )
        val connector = if (spec.relayOnly) relayRoomConnector else roomConnector
        return streams.closingLeft {
            connector.join(roomSpec) { room ->
                block(NativePeerRoom(room, spec, streams))
            }
        }
    }
}

/**
 * A joined room of two devices, see [NativePeerConnector.join].
 */
class NativePeerRoom internal constructor(
    private val room: KeyguardRoom,
    private val spec: NativePeerSpec,
    private val streams: KeyguardOpenStreams,
) {
    private val peer = spec.name.other.wire

    /** The relay connection of the room. */
    val relay: RelayClient get() = room.relay

    /** `true` while the peer, by its name, is in the room. */
    val isPeerPresent: Boolean get() = peer in room.signaling.presence.value

    /** Whether the peer, by its name, is in the room, as it changes. */
    val peerPresence: Flow<Boolean>
        get() = room.signaling.presence
            .map { peer in it }
            .distinctUntilChanged()

    /**
     * Waits for the peer to be in the room, connects to it over the first transport that
     * opens, and runs the handshake of the room. The stream closes as the room is left.
     * Waits for the peer as long as the caller does.
     *
     * @throws NativePeerException when the attempt got no stream.
     */
    suspend fun connect(): NativePeerStream {
        room.signaling.presence.first { peer in it }
        // Take a new snapshot for each connection, including replacement streams. Never
        // spend the Noise handshake deadline waiting for the vault database.
        val policy = spec.prepare?.invoke()
        val role = if (spec.initiator) ConnectRole.INITIATOR else ConnectRole.RESPONDER
        val selected = runCatchingUnlessCancelled { room.connect(peer, role) }
            .getOrElse { throw NativePeerException(NativePeerException.Reason.CONNECT, it) }
        val noise = handshake(selected.stream, policy)
        return NativePeerStream(
            inner = streams.track(noise),
            handshakeHash = noise.handshakeHash,
            remoteStatic = noise.remoteStatic,
            kind = selected.kind,
            path = selected.path,
            iceServers = selected.iceServers,
        )
    }

    /** A snapshot used only by this connection. Only a proved successor can raise the floor. */
    internal class SessionPolicy(
        private val offer: List<Int>?,
        private val floor: Int?,
        private val commit: suspend (Int) -> Unit,
    ) {
        fun select(named: Int?): Int {
            val policy = SessionProfiles.Current
            return if (named == null) {
                checkNotNull(policy.select(offer, floor))
            } else {
                require(policy.accepts(named, floor))
                named
            }
        }

        suspend fun proved(profile: Int) {
            // A build supporting multiple profiles must also recheck a racing floor change.
            if (profile != SESSION_SUITE || floor != null || SessionProfiles.Current.allowed.size > 1) commit(profile)
        }
    }

    /** Runs the handshake of the room over [stream]; closes it on failure. */
    private suspend fun handshake(
        stream: ByteStream,
        policy: SessionPolicy?,
    ): NoiseByteStream {
        var selected = spec.suite.id.toUByte().toInt()
        val noise = runCatchingUnlessCancelled {
            if (spec.proofs != null) {
                NoiseByteStream.nativeSession(
                    stream,
                    spec.initiator,
                    spec.localPrivateKey,
                    checkNotNull(spec.remotePublicKey),
                ) { named ->
                    selected = checkNotNull(policy).select(named)
                    // Each successor needs its own Noise mapping and bound prologue.
                    require(selected == SESSION_SUITE && selected == spec.suite.id.toInt())
                    spec.suite to spec.prologue
                }
            } else {
                NoiseByteStream.handshake(
                    stream = stream,
                    suite = spec.suite,
                    initiator = spec.initiator,
                    localPrivateKey = spec.localPrivateKey,
                    remotePublicKey = spec.remotePublicKey,
                    psk = spec.psk,
                    pinnedRemoteStatic = spec.pinnedRemoteStatic,
                    prologue = spec.prologue,
                )
            }
        }.getOrElse { e ->
            val reason = if (e is NoisePinException) {
                NativePeerException.Reason.PEER_KEY
            } else {
                NativePeerException.Reason.HANDSHAKE
            }
            throw NativePeerException(reason, e)
        }
        // KKhfs and the pin check the key already; a mismatch here is a bug, never a stream.
        val expected = spec.remotePublicKey ?: spec.pinnedRemoteStatic
        if (expected != null && !noise.remoteStatic.contentEquals(expected)) {
            noise.close()
            throw NativePeerException(NativePeerException.Reason.PEER_KEY)
        }
        spec.proofs?.let {
            requireProofs(noise, it)
            var committed = false
            try {
                checkNotNull(policy).proved(selected)
                committed = true
            } finally {
                if (!committed) noise.close()
            }
        }
        return noise
    }

    private suspend fun requireProofs(
        noise: NoiseByteStream,
        proofs: SessionProofs,
    ) {
        var authenticated = false
        try {
            authenticated = runCatchingUnlessCancelled {
                withTimeoutOrNull(NOISE_HANDSHAKE_TIMEOUT_MS) { authenticate(noise, proofs) }
            }.getOrElse { throw NativePeerException(NativePeerException.Reason.HANDSHAKE, it) } == true
            if (!authenticated) throw NativePeerException(NativePeerException.Reason.HANDSHAKE)
        } finally {
            if (!authenticated) noise.close()
        }
    }

    /** One raw encrypted Noise message each, before framing, Hello or stream replacement. */
    private suspend fun authenticate(
        noise: NoiseByteStream,
        proofs: SessionProofs,
    ): Boolean {
        val hash = noise.handshakeHash
        if (spec.initiator) noise.write(proofs.sign(hash, initiator = true))
        val proof = noise.read() ?: return false
        val valid = proofs.verify(hash, !spec.initiator, proof)
        if (valid && !spec.initiator) noise.write(proofs.sign(hash, initiator = false))
        return valid
    }
}
