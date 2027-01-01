package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.codec.CborBool
import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.CborItem
import com.artemchep.keyguard.feature.nativeaccount.codec.CborList
import com.artemchep.keyguard.feature.nativeaccount.codec.CborText
import com.artemchep.keyguard.feature.nativeaccount.codec.CborUInt
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeCryptoAdapter
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.devicePqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.write.HostCodec
import com.artemchep.keyguard.feature.nativeaccount.write.HostFixture
import com.artemchep.keyguard.feature.nativeaccount.write.statementBasis
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Flow 1 of a pairing with the code on the new device ([PairingPurpose.Join]): B shows it, and A,
 * which has the account, reads it. With real keys through the native library. [AddDeviceFlowTest]
 * has what both directions share; here is what the direction changes.
 */
@Suppress("TooManyFunctions") // One test for each thing the direction changes, and the harness.
class AddDeviceJoinFlowTest {
    private val crypto = NativeCryptoAdapter
    private val codec = HostCodec(crypto, crypto::signingKey)
    private val primitives = codec.primitives

    private fun random(size: Int = 32) = crypto.randomBytes(size)

    // A: the account on its first device.
    private val fixture = HostFixture(AccountType.Private, codec)
    private val aKey =
        assertIs<DeviceAddFields>(fixture.read(fixture.made.device).fields.kind).sessionKey.x25519Half()
    private val statements = listOf(fixture.made.genesis.bytes, fixture.made.deviceAdd.bytes)
    private val basis = statementBasis(fixture.held)
    private val settings = PairingRelay("wss://relay.example.com", "stun:stun.example.com", storage = false)

    // B: a new device, its keys made before it shows the code.
    private val b = newDevice()
    private val bKey = b.sessionKeys.publicKey.x25519Half()

    private fun newDevice(): JoiningDevice {
        val seed = random()
        return JoiningDevice(
            PublicBytes(crypto.ed25519PublicKey(seed)),
            SealingKeys.of(primitives, random()),
            devicePqSignKeyOf(primitives, seed),
            crypto.deviceKey(primitives, seed),
            label = "New laptop",
            platform = "linux",
        )
    }

    private val hh = PublicBytes(random())

    /** The code: the relay in it is where the two meet, not the account's. */
    private fun code(
        showerKey: PublicBytes = bKey,
        purpose: PairingPurpose = PairingPurpose.Join,
    ) = NativePairingCode(random(), showerKey, 1_794_816_000L, "wss://meet.example.com", null, purpose)

    private val code = code()

    private fun member(
        code: NativePairingCode = this.code,
        peerKey: PublicBytes = bKey,
        relay: PairingRelay? = settings,
    ) = AddDeviceMember(
        primitives,
        code,
        PairingHandshake(hh, aKey, peerKey),
        random(),
        statements,
        basis,
        relay = relay,
    )

    private fun joiner(
        code: NativePairingCode = this.code,
        ownKey: PublicBytes = bKey,
        device: JoiningDevice = b,
    ) = AddDeviceJoiner(primitives, code, PairingHandshake(hh, ownKey, aKey), random(), device)

    private fun personKeys() = PairingInput.PersonKeys(
        fixture.host.signer,
        codec.personSeed.copyOf(),
        codec.sealingSecret.copyOf(),
    )

    /** B is [Side.Shower] and A [Side.Reader]. A side whose person says nothing stays at the digits. */
    private inner class Run(
        val member: AddDeviceMember = member(),
        val joiner: AddDeviceJoiner = joiner(),
        val confirm: Map<Side, Boolean?> = mapOf(Side.Shower to true, Side.Reader to true),
        val accept: Boolean = true,
        val tamper: (Side, MessageBytes) -> MessageBytes = { _, message -> message },
    ) : PairingExchange(showing = joiner, reading = member) {
        val sent = mapOf(Side.Shower to mutableListOf<Int>(), Side.Reader to mutableListOf())
        val asked = mutableListOf<Pair<Side, PairingAsk>>()

        fun go(): Run = apply {
            exchange(
                deliver = { side, message ->
                    sent.getValue(side) += message.type
                    tamper(side, message)
                },
                answer = { side, ask ->
                    asked += side to ask
                    when (ask) {
                        is PairingAsk.ShowDigits -> confirm[side]?.let { yes ->
                            if (yes) PairingInput.DigitsConfirmed else PairingInput.DigitsRejected
                        }

                        is PairingAsk.AcceptAccount -> PairingInput.AccountAccepted.takeIf { accept }

                        PairingAsk.AppPassword -> personKeys()

                        PairingAsk.HeldNow -> null
                    }
                },
            )
        }

        fun asked(side: Side) = asked.filter { it.first == side }.map { it.second }
    }

    /** The two sides once both show the digits, driven by hand from there. */
    private inner class Met(
        val member: AddDeviceMember = member(),
        val joiner: AddDeviceJoiner = joiner(),
    ) {
        init {
            assertTrue(member.start().send.isEmpty(), "the reading device waits for Commit")
            val nonce = member.arrives(joiner.start().send.single()).send.single()
            val shown = joiner.arrives(nonce)
            val digits = assertIs<PairingAsk.ShowDigits>(shown.ask)
            assertEquals(digits, member.arrives(shown.send.single()).ask)
        }
    }

    private fun PairingMachine.arrives(message: MessageBytes): PairingStep = step(PairingInput.Arrived(message))

    private fun PairingMachine.arrives(message: PairingMessage): PairingStep = arrives(PairingMessages.write(message))

    private fun PairingStep.types(): List<Int> = send.map { it.type }

    private fun assertFailed(
        failure: PairingFailure,
        step: PairingStep,
        message: String? = null,
    ) {
        assertEquals(PairingEnd.Failed(failure), step.end, message)
        assertTrue(step.send.isEmpty(), message)
        assertNull(step.ask, message)
    }

    // ------------------------------------------------------------------------ the whole pairing

    @Test
    fun `a new device that shows the code ends with the account and its relay settings, not the code's`() {
        listOf(
            settings,
            PairingRelay(url = null, ice = null, storage = true),
            PairingRelay("é".repeat(512), "x".repeat(1_024), storage = true),
        ).forEach { relay ->
            val run = Run(member = member(relay = relay)).go()
            assertEquals(run.digits[Side.Shower], run.digits[Side.Reader])
            assertEquals(
                with(PairingTypes) { listOf(COMMIT, REVEAL, CONFIRM, FLOW) },
                run.sent.getValue(Side.Shower).toList(),
            )
            assertEquals(
                with(PairingTypes) { listOf(NONCE, STATEMENTS, FLOW, FLOW) },
                run.sent.getValue(Side.Reader).toList(),
            )
            assertEquals(PairingAsk.AcceptAccount(fixture.acct, relay), run.asked(Side.Shower).last())
            assertEquals(PairingAsk.AppPassword, run.asked(Side.Reader).last())

            val added = assertIs<PairingEnd.Added>(run.ends[Side.Reader]).deviceAdd
            val joined = assertIs<PairingEnd.Joined>(run.ends[Side.Shower])
            assertEquals(fixture.acct, joined.account)
            assertEquals(fixture.acct, joined.person)
            assertEquals(relay, joined.relay)
            assertEquals(statements.map(::PublicBytes), joined.statements.toList())
            assertContentEquals(added.bytes, joined.deviceAdd.bytes)
            assertContentEquals(codec.personSeed, joined.secrets.signingSeed)
            assertContentEquals(codec.sealingSecret, joined.secrets.sealingSecret)
            assertEquals("New laptop", assertIs<DeviceAdd>(added.statement).label)
        }
    }

    // ------------------------------------------------------------------------ both confirmations

    @Test
    fun `the existing device sends the account once both confirmed, in either order`() {
        val ownFirst = Met()
        assertTrue(ownFirst.member.step(PairingInput.DigitsConfirmed).send.isEmpty())
        val confirm = ownFirst.joiner.step(PairingInput.DigitsConfirmed).send.single()
        assertEquals(PairingTypes.CONFIRM, confirm.type)
        val account = with(PairingTypes) { listOf(STATEMENTS, FLOW) }
        assertEquals(account, ownFirst.member.arrives(confirm).types())

        val peerFirst = Met()
        val early = peerFirst.member.arrives(PairingMessage.Confirm)
        assertTrue(early.send.isEmpty())
        assertNull(early.end)
        assertEquals(account, peerFirst.member.step(PairingInput.DigitsConfirmed).types())
        assertTrue(peerFirst.member.step(PairingInput.DigitsConfirmed).send.isEmpty(), "sent once")
    }

    @Test
    fun `nothing of the account moves while a side is silent or once one rejected the digits`() {
        listOf(Side.Shower, Side.Reader).forEach { side ->
            val other = if (side == Side.Shower) Side.Reader else Side.Shower
            val silent = Run(confirm = mapOf(other to true)).go()
            assertEquals(listOf(PairingTypes.NONCE), silent.sent.getValue(Side.Reader).toList(), "$side is silent")
            assertTrue(silent.ends.isEmpty())

            val rejected = Run(confirm = mapOf(other to true, side to false)).go()
            assertEquals(PairingFailure.DigitsRejected, rejected.failure(side))
            assertEquals(listOf(PairingTypes.NONCE), rejected.sent.getValue(Side.Reader).toList(), "$side rejected")
        }
    }

    @Test
    fun `the existing device takes Confirm once, after Reveal and not before`() {
        val twice = Met().member
        assertNull(twice.arrives(PairingMessage.Confirm).end)
        assertFailed(PairingFailure.OutOfTurn, twice.arrives(PairingMessage.Confirm))
        assertFailed(PairingFailure.OutOfTurn, twice.step(PairingInput.DigitsConfirmed))

        // In place of Commit, and in place of Reveal.
        val first = member().also { it.start() }
        assertFailed(PairingFailure.OutOfTurn, first.arrives(PairingMessage.Confirm))
        val second = member().also { it.start() }
        assertEquals(listOf(PairingTypes.NONCE), second.arrives(joiner().start().send.single()).types())
        assertFailed(PairingFailure.OutOfTurn, second.arrives(PairingMessage.Confirm))
        // The person cannot confirm what was not shown.
        val early = member().also { it.start() }
        assertTrue(early.step(PairingInput.DigitsConfirmed).send.isEmpty())
        assertEquals(listOf(PairingTypes.NONCE), early.arrives(joiner().start().send.single()).types())
    }

    @Test
    fun `the new device takes nothing before its own person confirmed, and no Confirm at all`() {
        val statements = PairingMessage.Statements(statements.map(::PublicBytes))
        listOf(statements, PairingMessage.Confirm).forEach { message ->
            assertFailed(PairingFailure.OutOfTurn, Met().joiner.arrives(message))
        }
        val confirmed = Met().joiner.also { it.step(PairingInput.DigitsConfirmed) }
        assertFailed(PairingFailure.OutOfTurn, confirmed.arrives(PairingMessage.Confirm))
    }

    @Test
    fun `a nonce that does not fit the new device's commitment ends it before the digits`() {
        val run = Run(
            tamper = { side, message ->
                val reveal = side == Side.Shower && message.type == PairingTypes.REVEAL
                if (reveal) PairingMessages.write(PairingMessage.Reveal(PublicBytes(random()))) else message
            },
        ).go()
        assertEquals(PairingFailure.CommitmentMismatch, run.failure(Side.Reader))
        assertNull(run.digits[Side.Reader])
    }

    // ------------------------------------------------------------------------ the handshake's keys

    @Test
    fun `the existing device ends it where the handshake's peer is not the device whose code it read`() {
        val other = newDevice().sessionKeys.publicKey.x25519Half()
        assertFailed(PairingFailure.WrongKey, member(peerKey = other).start())
        assertFailed(PairingFailure.WrongKey, member(code = code(showerKey = other)).start())
        // Its own key in the code does not help: the code is the new device's.
        assertFailed(PairingFailure.WrongKey, member(code = code(showerKey = aKey)).start())
    }

    @Test
    fun `the new device ends it where it did not use the code's key, or not its own session key`() {
        val other = newDevice()
        val otherKey = other.sessionKeys.publicKey.x25519Half()
        assertFailed(PairingFailure.WrongKey, joiner(code = code(showerKey = otherKey)).start(), "not the code's")
        assertFailed(PairingFailure.WrongKey, joiner(device = other).start(), "not the device's")
        assertFailed(PairingFailure.WrongKey, joiner(ownKey = otherKey).start(), "neither")
        assertFailed(PairingFailure.WrongKey, joiner(code = code(showerKey = aKey)).start(), "the peer's")
    }

    @Test
    fun `flows 2 and 3 take no code of a new device`() {
        val seed = random()
        val person = JoiningPerson(seed, random(), random(), crypto.signingKey(seed))
        val handshake = PairingHandshake(hh, bKey, aKey)
        val readers = listOf(
            InviteReader(primitives, code, handshake, random(), b, person),
            RecoverReader(primitives, code, handshake, random(), b, random(), crypto::signingKey),
        )
        readers.forEach { assertFailed(PairingFailure.OtherPurpose, it.start()) }
    }

    // ------------------------------------------------------------------------ message 1 and accepting

    /** Message 1 of an honest existing device. */
    private fun first(relay: PairingRelay? = settings) = AddDeviceFirst(basis.n, basis.prev, relay).toMessage()

    /** B, its digits confirmed, with every statement of A: it awaits message 1. */
    private fun awaitingFirst(): AddDeviceJoiner = Met().joiner.also { joiner ->
        joiner.step(PairingInput.DigitsConfirmed)
        assertNull(joiner.arrives(PairingMessage.Statements(statements.map(::PublicBytes))).end)
    }

    @Test
    fun `the new device sends message 2 only once its caller accepts the account`() {
        val joiner = awaitingFirst()
        assertTrue(joiner.step(PairingInput.AccountAccepted).send.isEmpty(), "nothing to accept yet")
        val asked = joiner.arrives(first())
        assertEquals(PairingAsk.AcceptAccount(fixture.acct, settings), asked.ask)
        assertTrue(asked.send.isEmpty())
        assertTrue(joiner.step(PairingInput.DigitsConfirmed).send.isEmpty(), "the digits accept no account")
        val second = joiner.step(PairingInput.AccountAccepted).send.single()
        assertTrue(isFlow(second, 2))
        assertTrue(joiner.step(PairingInput.AccountAccepted).send.isEmpty(), "sent once")

        // A caller that does not accept leaves the existing device without a request to sign.
        val run = Run(accept = false).go()
        assertTrue(PairingTypes.FLOW !in run.sent.getValue(Side.Shower))
        assertTrue(PairingAsk.AppPassword !in run.asked(Side.Reader))
        assertTrue(run.ends.isEmpty())
    }

    @Test
    fun `a message that arrives before the account is accepted ends it`() {
        val third = PairingMessage.Flow(3uL, listOf(CborBytes(ByteArray(1)), CborBytes(ByteArray(1))))
        val statements = PairingMessage.Statements(statements.map(::PublicBytes))
        listOf(first(), third, statements, PairingMessage.Confirm).forEach { message ->
            val joiner = awaitingFirst()
            assertIs<PairingAsk.AcceptAccount>(joiner.arrives(first()).ask)
            assertFailed(PairingFailure.OutOfTurn, joiner.arrives(message))
            assertFailed(PairingFailure.OutOfTurn, joiner.step(PairingInput.AccountAccepted))
        }
    }

    @Test
    fun `message 1 is of exactly its layout, or it ends the pairing`() {
        val honest = first().items
        fun with(
            index: Int,
            item: CborItem,
        ) = honest.toMutableList().also { it[index] = item }
        val malformed = buildMap<String, List<CborItem>> {
            honest.indices.forEach { put("item $it is missing", honest.toMutableList().apply { removeAt(it) }) }
            put("one more item", honest + CborBool(true))
            put("the layout of purpose 1", first(relay = null).items)
            put("nothing", emptyList())
            put("n is text", with(0, CborText("1")))
            put("prev is a number", with(1, CborUInt(1uL)))
            put("prev holds a short id", with(1, CborList(listOf(CborBytes(ByteArray(31))))))
            put("relay is bytes", with(2, CborBytes("wss://relay.example.com".encodeToByteArray())))
            put("relay is over the limit", with(2, CborText("x".repeat(1_025))))
            put("relay is over the limit in bytes", with(2, CborText("é".repeat(513))))
            put("ice is a number", with(3, CborUInt(0uL)))
            put("ice is over the limit", with(3, CborText("x".repeat(1_025))))
            put("storage is a number", with(4, CborUInt(1uL)))
            put("storage is text", with(4, CborText("")))
        }
        malformed.forEach { (name, items) ->
            assertFailed(PairingFailure.Malformed, awaitingFirst().arrives(PairingMessage.Flow(1uL, items)), name)
        }
    }

    @Test
    fun `a new device that read the code takes no relay settings in message 1`() {
        val reads = code(showerKey = aKey, purpose = PairingPurpose.AddDevice)

        fun awaitingFirst(): AddDeviceJoiner {
            val joiner = joiner(code = reads)
            val member = member(code = reads, relay = null)
            assertNull(joiner.start().end)
            val nonce = joiner.arrives(member.start().send.single()).send.single()
            joiner.arrives(member.arrives(nonce).send.single())
            joiner.step(PairingInput.DigitsConfirmed)
            assertNull(joiner.arrives(PairingMessage.Statements(statements.map(::PublicBytes))).end)
            return joiner
        }
        assertFailed(PairingFailure.Malformed, awaitingFirst().arrives(first()))
        // Its own layout is answered at once: the code named the relay, so there is nothing to accept.
        val second = awaitingFirst().arrives(first(relay = null))
        assertNull(second.ask)
        assertTrue(isFlow(second.send.single(), 2))
    }

    @Test
    fun `the existing device has relay settings to send exactly where the new device shows the code`() {
        assertFailsWith<IllegalArgumentException> { member(relay = null) }
        val shown = code(showerKey = aKey, purpose = PairingPurpose.AddDevice)
        assertFailsWith<IllegalArgumentException> { member(code = shown) }
        listOf("x".repeat(1_025), "é".repeat(513)).forEach { url ->
            assertFailsWith<IllegalArgumentException> { PairingRelay(url, null, storage = true) }
            assertFailsWith<IllegalArgumentException> { PairingRelay(null, url, storage = true) }
        }
    }
}
