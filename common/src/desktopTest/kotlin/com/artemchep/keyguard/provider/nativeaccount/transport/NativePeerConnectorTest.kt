package com.artemchep.keyguard.provider.nativeaccount.transport

import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.crypto.NativeCipherEncryptor
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonPublicKey
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.devicePqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.Handshakes
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.nativeaccount.pair.SessionProofs
import com.artemchep.keyguard.feature.p2psync.crypto.P2pEncoding
import com.artemchep.keyguard.feature.p2psync.transport.TransportKind
import com.artemchep.keyguard.feature.p2psync.transport.TransportPath
import com.artemchep.keyguard.nativecrypto.NativeCryptoNoise
import com.artemchep.keyguard.nativecrypto.NativeNoiseKeyPair
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.ClosableKeyguardRelayConnector
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardIceServers
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayConnector
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardTransportFactory
import com.artemchep.keyguard.provider.keyguard.transport.RelayEndpoint
import com.artemchep.keyguard.provider.keyguard.transport.RelayRoom
import com.artemchep.keyguard.provider.keyguard.transport.RelayState
import com.artemchep.keyguard.provider.keyguard.transport.SettledTransport
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.keyguard.transport.TransportException
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeDeviceSigningKey
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

// One function per scenario.
@Suppress("TooManyFunctions")
class NativePeerConnectorTest {
    private val endpoint = RelayEndpoint("https://relay.example.com")

    private val zero = NativeCryptoNoise.generateKeyPair()
    private val one = NativeCryptoNoise.generateKeyPair()
    private val mallory = NativeCryptoNoise.generateKeyPair()

    private val primitives = Primitives(testNativeCrypto)
    private val zeroSeed = Random.nextBytes(32)
    private val oneSeed = Random.nextBytes(32)

    private fun proofs(
        name: NativePeerName,
        wrongPq: Boolean = false,
    ): SessionProofs {
        val local = if (name == NativePeerName.ZERO) zeroSeed else oneSeed
        val peer = if (name == NativePeerName.ZERO) oneSeed else zeroSeed
        val key = PersonPublicKey(
            PublicBytes(testNativeCrypto.ed25519PublicKey(peer)),
            devicePqSignKeyOf(primitives, if (wrongPq) local else peer),
        )
        return SessionProofs(primitives, nativeDeviceSigningKey(primitives, local), key)
    }

    private val roomName = Random.nextBytes(32)
    private val signalingKey = Random.nextBytes(64)
    private val prologue = Handshakes(primitives).sessionPrologue(
        acct = Id.of(Random.nextBytes(32)),
        initiator = Id.of(Random.nextBytes(32)),
        responder = Id.of(Random.nextBytes(32)),
    )
    private val codeSecret = Random.nextBytes(32)
    private val pairPrologue = Handshakes(primitives).pairPrologue(PairingPurpose.AddDevice)

    private val secrets: List<ByteArray>
        get() = listOf(
            zeroSeed,
            oneSeed,
            zero.privateKey,
            zero.publicKey,
            one.privateKey,
            one.publicKey,
            mallory.privateKey,
            roomName,
            signalingKey,
            codeSecret,
        )

    @Test
    fun `two sides with a room, names and a prologue of their own get one stream`() = realTime {
        val relay = TestRelay()
        val link = connector(relay.connector)
        link.connected(zeroSpec(link), session(link, NativePeerName.ONE, one, zero.publicKey)) { a, b ->
            assertContentEquals(a.handshakeHash, b.handshakeHash)
            assertEquals(32, a.handshakeHash.size)
            assertContentEquals(one.publicKey, a.remoteStatic)
            assertContentEquals(zero.publicKey, b.remoteStatic)
            exchange(a, b)

            // The relay knows the room by the name the caller gave, and reads nothing in it.
            val room = relay.room(P2pEncoding.hex(roomName))
            assertTrue(room.published.isNotEmpty())
            room.published.forEach { (_, message) ->
                val text = message.data.decodeToString()
                assertTrue(text.startsWith("2."), "Signaling is sealed")
                assertFalse("\"from\"" in text)
            }
        }
        eventually { relay.clientsNow().all { it.idOrNull == null } }
    }

    @Test
    fun `waiting for both capability snapshots cannot consume the handshake deadline`() = realTime {
        val relay = TestRelay()
        val opened = AtomicInteger()
        val link = connector(
            relay.connector,
            transportFactory = KeyguardTransportFactory { context ->
                listOf(SettledTransport(context, TransportPath.HOST, opened))
            },
        )
        val waiting = AtomicInteger()
        val release = CompletableDeferred<Unit>()
        val snapshot: suspend () -> NativePeerRoom.SessionPolicy = {
            waiting.incrementAndGet()
            release.await()
            baseline()
        }
        val a = session(link, NativePeerName.ZERO, zero, one.publicKey, prepare = snapshot)
        val b = session(link, NativePeerName.ONE, one, zero.publicKey, prepare = snapshot)
        coroutineScope {
            val connection = async { link.connected(a, b) { left, right -> exchange(left, right) } }
            eventually { waiting.get() == 2 }
            assertEquals(0, opened.get())
            release.complete(Unit)
            connection.await()
        }
        assertEquals(2, opened.get())
    }

    @Test
    fun `a side with another prologue or key gets no stream, and the error names no secret`() = realTime {
        val relay = TestRelay()
        val link = connector(relay.connector)
        val cases = listOf(
            // A correct Noise peer and Ed25519 key alone cannot establish a session.
            session(link, NativePeerName.ONE, one, zero.publicKey, wrongPq = true),
            // Another prologue.
            session(link, NativePeerName.ONE, one, zero.publicKey, prologue = prologue + 1),
            // Another key than the one the initiator expects.
            session(link, NativePeerName.ONE, mallory, zero.publicKey),
            // The right key, expecting another key of the initiator.
            session(link, NativePeerName.ONE, one, mallory.publicKey),
        )
        cases.forEach { third ->
            val handshake = NativePeerException.Reason.HANDSHAKE
            failsBoth(link, zeroSpec(link), third, handshake, handshake)
        }
        eventually { relay.clientsNow().all { it.idOrNull == null } }
    }

    @Test
    fun `the initiator sends no session data if the responder has the wrong ML-DSA key`() = realTime {
        val relay = TestRelay()
        val link = connector(relay.connector)
        val initiator = session(link, NativePeerName.ZERO, zero, one.publicKey, wrongPq = true)
        val responder = session(link, NativePeerName.ONE, one, zero.publicKey)
        link.join(responder) { room ->
            val first = async { withTimeout(TIMEOUT) { room.connect().read() } }
            val failure = assertFailsWith<NativePeerException> { link.attempt(initiator) }
            assertEquals(NativePeerException.Reason.HANDSHAKE, failure.reason)
            assertNamesNoSecret(failure)
            assertNull(first.await())
        }
    }

    @Test
    fun `a side with another signaling key never sees the peer, until the caller stops`() = realTime {
        val relay = TestRelay()
        val link = connector(relay.connector)
        val other = link.session(
            endpoint = endpoint,
            roomName = roomName,
            signalingKey = Random.nextBytes(64),
            name = NativePeerName.ONE,
            localPrivateKey = one.privateKey,
            peerPublicKey = zero.publicKey,
            proofs = proofs(NativePeerName.ONE),
            prepare = { baseline() },
            prologue = prologue,
            initiator = false,
        )
        val results = coroutineScope {
            listOf(
                async { withTimeoutOrNull(WAIT) { link.attempt(zeroSpec(link)) } },
                async { withTimeoutOrNull(WAIT) { link.attempt(other) } },
            ).awaitAll()
        }
        assertEquals(listOf(null, null), results)
        // Both were in the room of the relay, under the same name.
        assertEquals(2, relay.clients.size)
        eventually { relay.clientsNow().all { it.idOrNull == null } }
    }

    @Test
    fun `two sides that claim one name, or a peer that never comes, wait until the caller stops`() = realTime {
        val relay = TestRelay()
        val link = connector(relay.connector)
        val same = coroutineScope {
            listOf(
                async { withTimeoutOrNull(WAIT) { link.attempt(zeroSpec(link)) } },
                async {
                    withTimeoutOrNull(WAIT) {
                        link.attempt(session(link, NativePeerName.ZERO, one, zero.publicKey))
                    }
                },
            ).awaitAll()
        }
        assertEquals(listOf(null, null), same)
        // Each ignores what names its own name: neither saw a peer.
        val spec = session(link, NativePeerName.ONE, one, zero.publicKey)
        assertNull(withTimeoutOrNull(WAIT) { link.attempt(spec) })
        // The room is left either way.
        eventually { relay.clientsNow().all { it.idOrNull == null } }

        // A cancelled join of a room ends as well.
        coroutineScope {
            val waiting = launch { link.join(zeroSpec(link)) { it.connect() } }
            eventually { relay.clientsNow().any { it.idOrNull != null } }
            waiting.cancel()
        }
        eventually { relay.clientsNow().all { it.idOrNull == null } }
    }

    @Test
    fun `two connectors of their own are two connections, and closing one leaves the other`() = realTime {
        val relay = TestRelay()
        val wire = TestRelayWire(relay)
        val first = ClosableKeyguardRelayConnector(dialerOf = { wire })
        val second = ClosableKeyguardRelayConnector(dialerOf = { wire })
        val firstIce = KeyguardIceServers(httpClient)
        val secondIce = KeyguardIceServers(httpClient)
        val firstLink = connector(first, firstIce)
        val secondLink = connector(second, secondIce)
        coroutineScope {
            // Another room of each connector.
            val firstOther = first.open(endpoint, RelayRoom.of(Random.nextBytes(32), Random.nextBytes(64)))
            val secondOther = second.open(endpoint, RelayRoom.of(Random.nextBytes(32), Random.nextBytes(64)))
            val firstOtherRun = async { runCatching { firstOther.run() } }
            val secondOtherRun = async { runCatching { secondOther.run() } }

            val zeroRoom = CompletableDeferred<NativePeerRoom>()
            val zeroStream = CompletableDeferred<NativePeerStream>()
            val zeroRun = async {
                runCatching {
                    firstLink.join(session(firstLink, NativePeerName.ZERO, zero, one.publicKey)) { room ->
                        zeroRoom.complete(room)
                        zeroStream.complete(room.connect())
                        awaitCancellation()
                    }
                }
            }
            secondLink.join(session(secondLink, NativePeerName.ONE, one, zero.publicKey)) { room ->
                val b = room.connect()
                val a = withTimeout(TIMEOUT) { zeroStream.await() }
                exchange(a, b)

                // The rooms of one connector share its WebSocket and relay peer id; the
                // other connector has its own.
                eventually {
                    firstOther.client.state.value is RelayState.Joined &&
                        secondOther.client.state.value is RelayState.Joined
                }
                val firstSelf = (zeroRoom.await().relay.state.value as RelayState.Joined).self
                val secondSelf = (secondOther.client.state.value as RelayState.Joined).self
                assertEquals(firstSelf, (firstOther.client.state.value as RelayState.Joined).self)
                assertNotEquals(firstSelf, secondSelf)
                assertEquals(2, wire.dials.get())

                first.close()
                firstIce.close()
                // Its rooms end, with them the stream; the peer sees it go.
                assertIs<TransportException>(withTimeout(TIMEOUT) { zeroRun.await() }.exceptionOrNull())
                assertIs<TransportException>(withTimeout(TIMEOUT) { firstOtherRun.await() }.exceptionOrNull())
                assertNull(withTimeout(TIMEOUT) { a.read() })
                assertNull(withTimeout(TIMEOUT) { b.read() })
                // The other connection stays as it was.
                eventually { wire.open.get() == 1 }
                assertEquals(secondSelf, (secondOther.client.state.value as? RelayState.Joined)?.self)
                assertEquals(2, wire.dials.get())
            }

            // A closed connector and ICE cache take nothing more.
            val late = first.open(endpoint, RelayRoom.of(Random.nextBytes(32), Random.nextBytes(64)))
            assertFailsWith<TransportException> { late.run() }
            assertFailsWith<IllegalStateException> { firstIce.get(endpoint) }
            secondIce.get(endpoint)

            second.close()
            assertIs<TransportException>(withTimeout(TIMEOUT) { secondOtherRun.await() }.exceptionOrNull())
        }
        assertEquals(0, wire.open.get())
    }

    @Test
    fun `a pairing meets the side that shows the code, and a wrong secret or key fails`() = realTime {
        val relay = TestRelay()
        val link = connector(relay.connector)
        val shows = link.pairing(endpoint, codeSecret, true, zero.privateKey, pairPrologue, expectedPeerKey = null)
        val reads = link.pairing(endpoint, codeSecret, showsCode = false, one.privateKey, pairPrologue, zero.publicKey)
        assertEquals(NativePeerName.ZERO, shows.name)
        assertTrue(reads.initiator)
        link.connected(shows, reads) { a, b ->
            assertContentEquals(a.handshakeHash, b.handshakeHash)
            assertContentEquals(one.publicKey, a.remoteStatic)
            assertContentEquals(zero.publicKey, b.remoteStatic)
            exchange(a, b)
        }

        // Another secret is another room: the two never meet.
        val otherSecret = Random.nextBytes(32)
        val elsewhere = link.pairing(endpoint, otherSecret, false, one.privateKey, pairPrologue, zero.publicKey)
        val apart = coroutineScope {
            listOf(
                async { withTimeoutOrNull(WAIT) { link.attempt(shows) } },
                async { withTimeoutOrNull(WAIT) { link.attempt(elsewhere) } },
            ).awaitAll()
        }
        assertEquals(listOf(null, null), apart)

        // In the room of the code, another secret fails the handshake.
        val wrongSecret = NativePeerSpec(
            endpoint = endpoint,
            room = RelayRoom.forInvite(codeSecret, NativeCryptoGenerator()),
            name = NativePeerName.ONE,
            allowLocalNetwork = true,
            relayOnly = true,
            suite = reads.suite,
            initiator = true,
            localPrivateKey = one.privateKey,
            remotePublicKey = null,
            psk = Random.nextBytes(32),
            pinnedRemoteStatic = zero.publicKey,
            proofs = null,
            prologue = pairPrologue,
        )
        coroutineScope {
            val shown = async { runCatching { link.attempt(shows) } }
            link.join(wrongSecret) { room ->
                // The reader can finish first. In that case it sees EOF while still in the room.
                runCatching { room.connect() }
                    .onSuccess { stream -> assertNull(withTimeout(TIMEOUT) { stream.read() }) }
                    .onFailure { assertNamesNoSecret(it) }
            }
            val e = assertIs<NativePeerException>(shown.await().exceptionOrNull())
            assertEquals(NativePeerException.Reason.HANDSHAKE, e.reason)
            assertNamesNoSecret(e)
        }

        // A reader that expects another key meets nobody: it stops before it sends its own.
        val wrongKey = link.pairing(endpoint, codeSecret, false, one.privateKey, pairPrologue, mallory.publicKey)
        failsBoth(link, shows, wrongKey, NativePeerException.Reason.HANDSHAKE, NativePeerException.Reason.PEER_KEY)
        eventually { relay.clientsNow().all { it.idOrNull == null } }
    }

    @Test
    fun `a pairing connects over relay forwarding only, where a session races the transports it is given`() = realTime {
        val relay = TestRelay()
        val direct = AtomicInteger()
        // Passes for WebRTC, and opens first wherever it is raced.
        val preferring = KeyguardTransportFactory { context ->
            listOf(SettledTransport(context, TransportPath.HOST, direct))
        }
        val link = connector(relay.connector, transportFactory = preferring)
        val shows = link.pairing(endpoint, codeSecret, true, zero.privateKey, pairPrologue, expectedPeerKey = null)
        val reads = link.pairing(endpoint, codeSecret, false, one.privateKey, pairPrologue, zero.publicKey)
        assertTrue(shows.relayOnly && reads.relayOnly)
        link.connected(shows, reads) { a, b ->
            assertEquals(listOf(TransportKind.RELAY, TransportKind.RELAY), listOf(a.kind, b.kind))
            exchange(a, b)
        }
        assertEquals(0, direct.get(), "A pairing opened a connection that is not relay forwarding.")

        // A session of the same connector takes the transport it races first.
        val zeroSession = zeroSpec(link)
        assertFalse(zeroSession.relayOnly)
        link.connected(zeroSession, session(link, NativePeerName.ONE, one, zero.publicKey)) { a, b ->
            assertEquals(listOf(TransportKind.WEBRTC, TransportKind.WEBRTC), listOf(a.kind, b.kind))
            exchange(a, b)
        }
        assertEquals(2, direct.get())
        eventually { relay.clientsNow().all { it.idOrNull == null } }
    }

    private suspend fun NativePeerConnector.connected(
        first: NativePeerSpec,
        second: NativePeerSpec,
        block: suspend (NativePeerStream, NativePeerStream) -> Unit,
    ) {
        join(second) { right ->
            val peer = async { right.connect() }
            join(first) { left ->
                block(left.connect(), peer.await())
            }
            // Leaving the first room must end the stream while the second is still joined.
            assertNull(withTimeout(TIMEOUT) { peer.await().read() })
        }
    }

    private suspend fun NativePeerConnector.attempt(spec: NativePeerSpec) {
        join(spec) { it.connect() }
    }

    private suspend fun failsBoth(
        link: NativePeerConnector,
        first: NativePeerSpec,
        second: NativePeerSpec,
        firstReason: NativePeerException.Reason,
        secondReason: NativePeerException.Reason,
    ) {
        val results = coroutineScope {
            listOf(
                async { runCatching { link.attempt(first) } },
                async { runCatching { link.attempt(second) } },
            ).awaitAll()
        }
        listOf(firstReason, secondReason).zip(results).forEach { (reason, result) ->
            val e = assertIs<NativePeerException>(result.exceptionOrNull())
            assertEquals(reason, e.reason)
            assertNamesNoSecret(e)
        }
    }

    private fun baseline() = NativePeerRoom.SessionPolicy(null, null) {
        error("A v1 handshake must not acquire the database lock again")
    }

    @Test
    fun `session policy checks the cached offer for dialling and the floor in both roles`() {
        val baseline = baseline()
        assertEquals(2, baseline.select(null))
        assertEquals(2, baseline.select(2))
        val unknown = NativePeerRoom.SessionPolicy(listOf(126), null) {}
        assertFailsWith<IllegalStateException> { unknown.select(null) }
        assertEquals(2, unknown.select(2))
        val newer = NativePeerRoom.SessionPolicy(listOf(2), 126) {}
        assertFailsWith<IllegalStateException> { newer.select(null) }
        assertFailsWith<IllegalArgumentException> { newer.select(2) }
    }

    private fun zeroSpec(link: NativePeerConnector): NativePeerSpec =
        session(link, NativePeerName.ZERO, zero, one.publicKey)

    private fun session(
        link: NativePeerConnector,
        name: NativePeerName,
        local: NativeNoiseKeyPair,
        peer: ByteArray,
        prologue: ByteArray = this.prologue,
        wrongPq: Boolean = false,
        prepare: suspend () -> NativePeerRoom.SessionPolicy = { baseline() },
    ): NativePeerSpec = link.session(
        endpoint = endpoint,
        roomName = roomName,
        signalingKey = signalingKey,
        name = name,
        localPrivateKey = local.privateKey,
        peerPublicKey = peer,
        proofs = proofs(name, wrongPq),
        prepare = prepare,
        prologue = prologue,
        initiator = name == NativePeerName.ZERO,
    )

    private fun connector(
        relayConnector: KeyguardRelayConnector,
        iceServers: KeyguardIceServers = KeyguardIceServers(httpClient),
        transportFactory: KeyguardTransportFactory = KeyguardTransportFactory.RelayOnly,
    ): NativePeerConnector {
        val cryptoGenerator = NativeCryptoGenerator()
        return NativePeerConnector(
            relayConnector = relayConnector,
            iceServers = iceServers,
            transportFactory = transportFactory,
            cryptoGenerator = cryptoGenerator,
            cipherEncryptor = NativeCipherEncryptor(cryptoGenerator, Base64ServiceImpl()),
        )
    }

    private suspend fun exchange(
        a: NativePeerStream,
        b: NativePeerStream,
    ) = withTimeout(TIMEOUT) {
        a.write(byteArrayOf(1, 2, 3))
        assertContentEquals(byteArrayOf(1, 2, 3), b.read())
        b.write(byteArrayOf(4, 5))
        assertContentEquals(byteArrayOf(4, 5), a.read())
    }

    /** Neither [e] nor its causes name a key, the room or the code's secret. */
    private fun assertNamesNoSecret(e: Throwable) {
        val texts = generateSequence(e) { it.cause }.map { it.toString() }.toList()
        secrets.forEach { secret ->
            val forms = listOf(
                secret.toHexString(),
                Base64.Default.encode(secret),
                P2pEncoding.base64Url(secret),
                secret.contentToString(),
            )
            texts.forEach { text ->
                forms.forEach { form -> assertFalse(form in text, "An error names a secret: $text") }
            }
        }
    }

    private companion object {
        val TIMEOUT = 30.seconds

        /** Long enough for two sides in one room to have met: those that do meet in tens of milliseconds. */
        val WAIT = 1.seconds

        /** No ICE servers: the tests connect over relay forwarding. */
        val httpClient: HttpClient by lazy {
            HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) })
        }
    }
}

/** The relay's clients now: its list is synchronized, and iterating it while a client joins needs its lock. */
private fun TestRelay.clientsNow() = synchronized(clients) { clients.toList() }
