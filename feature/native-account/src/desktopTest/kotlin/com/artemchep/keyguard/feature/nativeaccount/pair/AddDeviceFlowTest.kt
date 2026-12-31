package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.takeStatement
import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.CborItem
import com.artemchep.keyguard.feature.nativeaccount.codec.CborList
import com.artemchep.keyguard.feature.nativeaccount.codec.CborMap
import com.artemchep.keyguard.feature.nativeaccount.codec.CborText
import com.artemchep.keyguard.feature.nativeaccount.codec.CborUInt
import com.artemchep.keyguard.feature.nativeaccount.codec.Decoded
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.Labels
import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeCryptoAdapter
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementCommon
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.cborIds
import com.artemchep.keyguard.feature.nativeaccount.codec.cborMap
import com.artemchep.keyguard.feature.nativeaccount.codec.decodeCbor
import com.artemchep.keyguard.feature.nativeaccount.codec.devicePqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.codec.encodeCbor
import com.artemchep.keyguard.feature.nativeaccount.codec.pqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.NewAccountSecrets
import com.artemchep.keyguard.feature.nativeaccount.write.PersonSigner
import com.artemchep.keyguard.feature.nativeaccount.write.Signed
import com.artemchep.keyguard.feature.nativeaccount.write.StatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.newPrivateAccount
import com.artemchep.keyguard.feature.nativeaccount.write.settings
import com.artemchep.keyguard.feature.nativeaccount.write.statementBasis
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Flow 1 of a pairing, between the two state machines, with real keys
 * through the native library: every message cut into frames and joined, as the stream will
 * carry them. Then each way it must end early.
 */
@Suppress("TooManyFunctions") // One test for each way flow 1 ends, and the harness's helpers.
class AddDeviceFlowTest {
    private val crypto = NativeCryptoAdapter
    private val primitives = Primitives(crypto)
    private val codec = Statements(primitives)

    private fun random(size: Int = 32) = crypto.randomBytes(size)

    // The account on A: a private account, its genesis and A's deviceAdd.
    private val personSeed = random()
    private val person = crypto.personKey(primitives, personSeed)
    private val personSignKey = PublicBytes(crypto.ed25519PublicKey(personSeed))
    private val personPqSignKey = pqSignKeyOf(primitives, personSeed)
    private val sealingSecret = random()
    private val sealing = SealingKeys.of(primitives, sealingSecret)
    private val aSessionSecret = random()
    private val aSeed = random()
    private val made = (
        StatementWriter(primitives).newPrivateAccount(
            name = "Me",
            secrets = NewAccountSecrets(personSeed, sealingSecret, random(), aSeed, aSessionSecret),
            person = person,
            device = crypto.deviceKey(primitives, aSeed),
        ) as Signed.Done
        ).value
    private val acct = made.account
    private val aKey = x25519Half(SealingKeys.of(primitives, aSessionSecret).publicKey)
    private val held = StatementsHeld(
        account = Account(acct, AccountType.Private),
        person = acct,
        device = made.device,
        statements = listOf(made.genesis, made.deviceAdd).associate { it.statement.id to it.statement },
        keptBeside = emptyMap(),
        foundVoid = emptySet(),
    )
    private val basis = statementBasis(held)
    private val statements = listOf(made.genesis.bytes, made.deviceAdd.bytes)

    // B, its keys made before it pairs.
    private val bSeed = random()
    private val bSignKey = PublicBytes(crypto.ed25519PublicKey(bSeed))
    private val bSession = SealingKeys.of(primitives, random())
    private val bKey = x25519Half(bSession.publicKey)
    private val bPqSignKey = devicePqSignKeyOf(primitives, bSeed)
    private val bDevice = bDevice("Ann's phone", "android")

    /** B, with a [label] and a [platform] of its own. */
    private fun bDevice(
        label: String?,
        platform: String?,
    ) = JoiningDevice(bSignKey, bSession, bPqSignKey, crypto.deviceKey(primitives, bSeed), label, platform)

    private val code = NativePairingCode(random(), aKey, 1_794_816_000L, null, null, PairingPurpose.AddDevice)
    private val hh = PublicBytes(random())

    private fun x25519Half(sessionKey: PublicBytes) = PublicBytes(sessionKey.toByteArray().copyOf(32))

    private fun shower(
        peerKey: PublicBytes = bKey,
        statements: List<ByteArray> = this.statements,
    ) = AddDeviceMember(primitives, code, PairingHandshake(hh, aKey, peerKey), random(), statements, basis)

    private fun reader(
        handshakeHash: PublicBytes = hh,
        device: JoiningDevice = bDevice,
    ) = AddDeviceJoiner(primitives, code, PairingHandshake(handshakeHash, bKey, aKey), random(), device)

    private fun personKeys(seed: ByteArray = personSeed) = PairingInput.PersonKeys(
        PersonSigner(person, personSignKey, sealing.publicKey, personPqSignKey),
        seed.copyOf(),
        sealingSecret.copyOf(),
    )

    /** Either person may leave the digits unanswered. The shower uses [keys] when asked. */
    private inner class Run(
        val shower: AddDeviceMember = shower(),
        val reader: AddDeviceJoiner = reader(),
        val confirm: Map<Side, Boolean?> = mapOf(Side.Shower to true, Side.Reader to true),
        val keys: () -> PairingInput.PersonKeys = { personKeys() },
        val tamper: (Side, MessageBytes) -> MessageBytes = { _, message -> message },
    ) : PairingExchange(shower, reader) {
        val sent = mutableMapOf(Side.Shower to mutableListOf<Int>(), Side.Reader to mutableListOf())

        fun go(): Run = apply {
            exchange(
                deliver = { side, message ->
                    sent.getValue(side) += message.type
                    tamper(side, message)
                },
                answer = { side, ask ->
                    when (ask) {
                        is PairingAsk.ShowDigits -> confirm[side]?.let { yes ->
                            if (yes) PairingInput.DigitsConfirmed else PairingInput.DigitsRejected
                        }

                        PairingAsk.AppPassword -> keys()

                        is PairingAsk.AcceptAccount, PairingAsk.HeldNow -> null
                    }
                },
            )
        }
    }

    /** The host's `settings` that raises the minimum to 2, signed by a writer that plays a later build. */
    private val raise = run {
        val signer = PersonSigner(person, personSignKey, sealing.publicKey, personPqSignKey)
        val signed = StatementWriter(primitives, implemented = 2uL).settings(held, 2uL, signer, made.genesis.bytes)
        (signed as Signed.Done).value
    }

    /** A statement of a later format: it waits on every build of format 1. */
    private val later = encodeCbor(
        CborList(listOf(CborBytes(encodeCbor(cborMap(1 to CborUInt(2uL)))), CborBytes(ByteArray(64)))),
    )

    @Test
    fun `a device below the minimum helps no pairing - no code, and its side ends before Commit`() {
        val raised = held.copy(statements = held.statements + (raise.statement.id to raise.statement))
        assertNull(AddDeviceMember.refusal(held))
        assertEquals(PairingFailure.BelowMinimum, AddDeviceMember.refusal(raised))
        val start = shower(statements = statements + raise.bytes).start()
        assertEquals(PairingEnd.Failed(PairingFailure.BelowMinimum), start.end)
        assertTrue(start.send.isEmpty())
    }

    @Test
    fun `a new device too old for the account ends before it signs, not as bad statements`() {
        listOf(raise.bytes, later).forEach { extra ->
            val run = Run(
                tamper = { side, message ->
                    if (side == Side.Shower && message.type == PairingTypes.STATEMENTS) {
                        val read = PairingMessages.read(message) as PairingRead.Ok
                        val sent = read.message as PairingMessage.Statements
                        PairingMessages.write(PairingMessage.Statements(sent.statements + PublicBytes(extra)))
                    } else {
                        message
                    }
                },
            ).go()
            assertEquals(PairingFailure.BelowMinimum, run.failure(Side.Reader))
            // Nonce and Confirm, and no half of a deviceAdd: it signed nothing.
            assertEquals(with(PairingTypes) { listOf(NONCE, CONFIRM) }, run.sent.getValue(Side.Reader).toList())
            assertTrue(run.ends[Side.Shower] !is PairingEnd.Added)
        }
    }

    /** The items of a Flow message, changed by [change]. */
    private fun flow(
        message: MessageBytes,
        change: (MutableList<CborItem>) -> Unit,
    ): MessageBytes {
        val flow = (PairingMessages.read(message) as PairingRead.Ok).message as PairingMessage.Flow
        return PairingMessages.write(PairingMessage.Flow(flow.number, flow.items.toMutableList().also(change)))
    }

    // These are the machine's original messages, so a malformed Flow must fail the test.
    private fun isFlow(
        message: MessageBytes,
        number: Int,
    ): Boolean = message.type == PairingTypes.FLOW &&
        checkNotNull(flowOf(message)).number == number.toULong()

    @Test
    fun `flow 1 runs to its end, and B holds the account, the person's keys and its deviceAdd, signed by both`() {
        val run = Run().go()
        assertEquals(run.digits[Side.Shower], run.digits[Side.Reader])
        assertEquals(
            with(PairingTypes) { listOf(COMMIT, REVEAL, STATEMENTS, FLOW, FLOW) },
            run.sent.getValue(Side.Shower).toList(),
        )
        assertEquals(with(PairingTypes) { listOf(NONCE, CONFIRM, FLOW) }, run.sent.getValue(Side.Reader).toList())
        val added = assertIs<PairingEnd.Added>(run.ends[Side.Shower]).deviceAdd
        val joined = assertIs<PairingEnd.Joined>(run.ends[Side.Reader])
        assertContentEquals(added.bytes, joined.deviceAdd.bytes)
        assertEquals(acct, joined.account)
        assertEquals(acct, joined.person)
        assertEquals(statements.map(::PublicBytes), joined.statements)
        val history = assertIs<PairingHistory>(joined.statements)
        assertTrue(history.checked(acct, acct)?.person == true)
        assertNull(history.checked(added.statement.id, acct))
        assertNull(history.checked(acct, added.statement.id))
        assertContentEquals(personSeed, joined.secrets.signingSeed)
        assertContentEquals(sealingSecret, joined.secrets.sealingSecret)

        // The new deviceAdd reads like any other, carries B's keys, label and platform, and the rules take it.
        val read = (codec.read(joined.deviceAdd.bytes) as Read.Ok).value
        val fields = assertIs<DeviceAddFields>(read.fields.kind)
        assertEquals(bSignKey, fields.signKey)
        assertEquals(bSession.publicKey, fields.sessionKey)
        assertEquals("Ann's phone", fields.label)
        assertEquals("android", fields.platform)
        val statement = assertIs<DeviceAdd>(added.statement)
        assertEquals("Ann's phone", statement.label)
        assertEquals("android", statement.platform)
        assertEquals(StatementCommon(acct, acct, basis.n, basis.prev), read.fields.common)
        val holdings = Holdings(
            account = held.account,
            person = acct,
            device = null,
            statements = held.statements,
            keptBeside = emptyMap(),
            headers = emptyMap(),
            payloads = emptySet(),
            erased = emptySet(),
            foundVoid = emptySet(),
        )
        assertEquals(StatementAnswer.Take, takeStatement(holdings, joined.deviceAdd.statement).answer)
        val late = PairingInput.Arrived(PairingMessages.write(PairingMessage.Confirm))
        val again = run.shower.step(late)
        assertEquals(PairingEnd.Over, again.end)
        assertTrue(again.send.isEmpty())
        assertNull(again.store)
    }

    @Test
    fun `a finished pairing hands its secrets out once, and keeps only that it ended`() {
        val run = Run().go()
        assertIs<PairingEnd.Joined>(run.ends[Side.Reader])
        val again = run.reader.step(PairingInput.DigitsConfirmed)
        assertEquals(PairingEnd.Over, again.end)
        assertTrue(again.send.isEmpty())
        assertEquals(PairingEnd.Over, run.reader.step(PairingInput.Arrived(write(PairingMessage.Confirm))).end)
    }

    /** Where the reader ends in a run whose statements are [statements] and whose message 1 is out of turn. */
    private fun statementsRun(statements: List<PublicBytes>): PairingFailure? = Run(
        tamper = { side, message ->
            when {
                side == Side.Shower && message.type == PairingTypes.STATEMENTS ->
                    write(PairingMessage.Statements(statements))

                side == Side.Shower && isFlow(message, 1) -> write(PairingMessage.Confirm)

                else -> message
            }
        },
    ).go().failure(Side.Reader)

    @Test
    fun `a pairing keeps a bounded number of statements, none empty`() {
        // Each refused as it arrives, before message 1.
        assertEquals(PairingFailure.Malformed, statementsRun(List(1000) { PublicBytes(ByteArray(0)) }))
        val many = List(PAIRING_STATEMENTS_COUNT_LIMIT + 1) { PublicBytes(byteArrayOf(it.toByte())) }
        assertEquals(PairingFailure.BadStatements, statementsRun(many))
        // Within the bounds, the reader waits for message 1, and this one is out of turn.
        assertEquals(PairingFailure.OutOfTurn, statementsRun(statements.map(::PublicBytes)))
    }

    /** [reader], its digits confirmed by its person, by hand: it awaits the statements. */
    private fun awaitingStatements(reader: AddDeviceJoiner = reader()): AddDeviceJoiner {
        val shower = shower()
        var toReader = shower.start().send
        assertNull(reader.start().end)
        // Commit, Nonce; then Reveal, which shows the digits.
        repeat(2) {
            val fromReader = toReader.flatMap { reader.step(PairingInput.Arrived(it)).send }
            toReader = fromReader.flatMap { shower.step(PairingInput.Arrived(it)).send }
        }
        assertEquals(listOf(PairingTypes.CONFIRM), reader.step(PairingInput.DigitsConfirmed).send.map { it.type })
        return reader
    }

    /** Hands [reader] [statements] in as many Statements messages as they need; its end, where one came. */
    private fun takes(
        reader: AddDeviceJoiner,
        statements: List<PublicBytes>,
    ): PairingEnd? = PairingMessages.statements(statements).firstNotNullOfOrNull { message ->
        val step = reader.step(PairingInput.Arrived(write(message)))
        assertTrue(step.send.isEmpty())
        step.end
    }

    /** A reader that takes at most [bytes] of statements, and [count] of them. */
    private fun limited(
        bytes: Int = PAIRING_STATEMENTS_LIMIT,
        count: Int = PAIRING_STATEMENTS_COUNT_LIMIT,
    ) = AddDeviceJoiner(primitives, code, PairingHandshake(hh, bKey, aKey), random(), bDevice, bytes, count)

    @Test
    fun `a statement that does not read ends the pairing as it arrives, one that waits at message 1`() {
        val garbage = PublicBytes(byteArrayOf(1, 2))
        val (genesis, deviceAdd) = statements.map(::PublicBytes)
        val badStatements = PairingEnd.Failed(PairingFailure.BadStatements)
        // The Statements message that holds it ends the pairing: no message 1 comes here.
        assertEquals(badStatements, takes(awaitingStatements(), listOf(genesis, garbage, deviceAdd)))
        val split = awaitingStatements()
        assertNull(takes(split, listOf(genesis, deviceAdd)))
        assertEquals(badStatements, takes(split, listOf(garbage)))
        // One that waits is kept until message 1; and malformed comes before waiting.
        val waits = PublicBytes(later)
        assertNull(takes(awaitingStatements(), listOf(genesis, deviceAdd, waits)))
        assertEquals(badStatements, takes(awaitingStatements(), listOf(genesis, waits, garbage)))
        // The same through the frames, message 1 out of turn: an end there would say OutOfTurn.
        assertEquals(PairingFailure.BadStatements, statementsRun(listOf(genesis, garbage, deviceAdd)))
        assertEquals(PairingFailure.OutOfTurn, statementsRun(listOf(genesis, deviceAdd, waits)))
    }

    @Test
    fun `a reader drops the statements it read once message 1 checked them, before the password is asked`() {
        // Kept from their arrival until message 1.
        val waiting = awaitingStatements()
        assertNull(takes(waiting, statements.map(::PublicBytes)))
        assertEquals(statements.size, waiting.readsHeld)
        // Gone by the time the showing device asks its person for the app password.
        val reader = reader()
        val heldWhenAsked = mutableListOf<Int>()
        val run = Run(reader = reader, keys = { personKeys().also { heldWhenAsked += reader.readsHeld } }).go()
        assertIs<PairingEnd.Joined>(run.ends[Side.Reader])
        assertEquals(listOf(0), heldWhenAsked)
    }

    @Test
    fun `a pairing takes statements up to each of its limits, and refuses one past either as it arrives`() {
        assertEquals(16 * 1_048_576, PAIRING_STATEMENTS_LIMIT)
        assertEquals(16_384, PAIRING_STATEMENTS_COUNT_LIMIT)
        val (genesis, deviceAdd) = statements.map(::PublicBytes)
        val badStatements = PairingEnd.Failed(PairingFailure.BadStatements)
        // The bytes: copies of A's deviceAdd, which read as statements, up to 16 MiB in all; then one more.
        val fit = (PAIRING_STATEMENTS_LIMIT - genesis.size) / deviceAdd.size
        val upTo = listOf(genesis) + List(fit) { deviceAdd }
        assertNull(takes(awaitingStatements(), upTo))
        assertEquals(badStatements, takes(awaitingStatements(), upTo + deviceAdd))
        // To the byte, and the count apart from the bytes.
        val two = listOf(genesis, deviceAdd)
        val bytes = genesis.size + deviceAdd.size
        assertNull(takes(awaitingStatements(limited(bytes = bytes)), two))
        assertEquals(badStatements, takes(awaitingStatements(limited(bytes = bytes - 1)), two))
        assertNull(takes(awaitingStatements(limited(count = 3)), two + deviceAdd))
        assertEquals(badStatements, takes(awaitingStatements(limited(count = 3)), two + deviceAdd + deviceAdd))
        // Past the count with objects too short to read: refused all the same.
        val short = List(PAIRING_STATEMENTS_COUNT_LIMIT + 1) { PublicBytes(byteArrayOf(it.toByte())) }
        assertEquals(badStatements, takes(awaitingStatements(), short))
    }

    @Test
    fun `a shower whose statements a reader would refuse shows no code, and ends before it sends anything`() {
        val deviceAdd = made.deviceAdd.bytes
        val fit = (PAIRING_STATEMENTS_LIMIT - statements.sumOf { it.size }) / deviceAdd.size
        val upTo = statements + List(fit) { deviceAdd }
        assertNull(AddDeviceMember.refusal(held, upTo))
        assertNotNull(shower(statements = upTo).start().send.singleOrNull())
        val past = listOf(upTo + deviceAdd, statements + List(PAIRING_STATEMENTS_COUNT_LIMIT - 1) { byteArrayOf(1) })
        past.forEach { many ->
            assertEquals(PairingFailure.TooLarge, AddDeviceMember.refusal(held, many))
            val start = shower(statements = many).start()
            assertEquals(PairingEnd.Failed(PairingFailure.TooLarge), start.end)
            assertTrue(start.send.isEmpty())
        }
        // Below the minimum is said first.
        val raised = held.copy(statements = held.statements + (raise.statement.id to raise.statement))
        assertEquals(PairingFailure.BelowMinimum, AddDeviceMember.refusal(raised, past.first()))
    }

    @Test
    fun `the deviceAdd a pairing signs fits an object`() {
        val many = basis.prev + List(12_000) { Id.of(random(32)) }
        val handshake = PairingHandshake(hh, aKey, bKey)
        val shower = AddDeviceMember(primitives, code, handshake, random(), statements, basis.copy(prev = many))
        val run = Run(shower = shower).go()
        val joined = assertIs<PairingEnd.Joined>(run.ends[Side.Reader])
        assertIs<PairingEnd.Added>(run.ends[Side.Shower])
        assertTrue(joined.deviceAdd.bytes.size <= OBJECT_LIMIT)
        val prev = (codec.read(joined.deviceAdd.bytes) as Read.Ok).value.fields.common.prev
        assertTrue(prev.size in 1 until many.size)
        assertEquals(many.take(prev.size), prev)
        // A reader given a prev that would not let it fit ends the pairing before it signs.
        val tooMany = Run(
            tamper = { side, message ->
                if (side == Side.Shower && isFlow(message, 1)) flow(message) { it[1] = cborIds(many) } else message
            },
        ).go()
        assertEquals(PairingFailure.TooLarge, tooMany.failure(Side.Reader))
        assertTrue(tooMany.sent.getValue(Side.Reader).count { it == PairingTypes.FLOW } == 0)
    }

    @Test
    fun `the prev a shower gives leaves room for the largest label and platform`() {
        val many = basis.prev + List(12_000) { Id.of(random(32)) }
        val handshake = PairingHandshake(hh, aKey, bKey)
        val shower = AddDeviceMember(primitives, code, handshake, random(), statements, basis.copy(prev = many))
        val largest = bDevice("é".repeat(128), "x".repeat(32))
        val run = Run(shower = shower, reader = reader(device = largest)).go()
        val joined = assertIs<PairingEnd.Joined>(run.ends[Side.Reader])
        assertIs<PairingEnd.Added>(run.ends[Side.Shower])
        assertTrue(joined.deviceAdd.bytes.size <= OBJECT_LIMIT)
        val statement = assertIs<DeviceAdd>(joined.deviceAdd.statement)
        assertEquals("é".repeat(128), statement.label)
        assertEquals("x".repeat(32), statement.platform)
    }

    @Test
    fun `a label or a platform over its limit is refused on either side`() {
        // B signs none: it ends before message 2.
        listOf(bDevice("é".repeat(129), null), bDevice(null, "x".repeat(33))).forEach { device ->
            val run = Run(reader = reader(device = device)).go()
            assertEquals(PairingFailure.TooLarge, run.failure(Side.Reader))
            assertTrue(run.sent.getValue(Side.Reader).none { it == PairingTypes.FLOW })
        }
        // A body that carries one, or a label of another type, signed by B's key: A would not write it
        // again, so it is not as given.
        listOf<(MutableMap<ULong, CborItem>) -> Unit>(
            { it[27uL] = CborText("é".repeat(129)) },
            { it[29uL] = CborText("x".repeat(33)) },
            { it[27uL] = CborBytes(byteArrayOf(1)) },
        ).forEach { change ->
            val run = Run(
                tamper = { side, message ->
                    if (side == Side.Reader && isFlow(message, 2)) {
                        flow(message) { items ->
                            val body = (decodeCbor((items[0] as CborBytes).value) as Decoded.Item).item as CborMap
                            val changed = encodeCbor(CborMap(body.entries.toMutableMap().also(change)))
                            items[0] = CborBytes(changed)
                            items[1] = CborBytes(codec.signDeviceAdd(changed, bDevice.key))
                        }
                    } else {
                        message
                    }
                },
            ).go()
            assertEquals(PairingFailure.NotAsGiven, run.failure(Side.Shower))
        }
    }

    @Test
    fun `a peer can confirm first but cannot confirm twice while the shower waits`() {
        fun waiting() = Run(confirm = mapOf(Side.Reader to true)).go().shower

        val shower = waiting()
        val first = shower.step(PairingInput.DigitsConfirmed)
        assertEquals(PairingTypes.STATEMENTS, first.send.first().type)
        assertTrue(shower.step(PairingInput.DigitsConfirmed).send.isEmpty())

        val other = waiting()
        val duplicate = other.step(PairingInput.Arrived(write(PairingMessage.Confirm)))
        assertEquals(PairingEnd.Failed(PairingFailure.OutOfTurn), duplicate.end)
        val late = other.step(PairingInput.DigitsConfirmed)
        assertEquals(duplicate.end, late.end)
        assertTrue(late.send.isEmpty())
    }

    @Test
    fun `nothing moves before both confirmed`() {
        listOf(Side.Shower, Side.Reader).forEach { silent ->
            val run = Run(confirm = mapOf(Side.Shower to true, Side.Reader to true) + (silent to null)).go()
            assertTrue(PairingTypes.STATEMENTS !in run.sent.getValue(Side.Shower), "$silent did not confirm")
            assertTrue(run.ends.isEmpty(), "$silent did not confirm")
        }
        listOf(Side.Shower, Side.Reader).forEach { rejecting ->
            val run = Run(confirm = mapOf(Side.Shower to true, Side.Reader to true) + (rejecting to false)).go()
            assertEquals(PairingFailure.DigitsRejected, run.failure(rejecting))
            assertTrue(PairingTypes.STATEMENTS !in run.sent.getValue(Side.Shower))
        }
        // A message before its turn ends it: statements before the digits are shown.
        val early = Run(
            tamper = { side, message ->
                if (side == Side.Shower && message.type == PairingTypes.REVEAL) {
                    PairingMessages.write(PairingMessage.Statements(listOf(PublicBytes(statements[0]))))
                } else {
                    message
                }
            },
        ).go()
        assertEquals(PairingFailure.OutOfTurn, early.failure(Side.Reader))
    }

    @Test
    fun `an unusable device key in message 2 is refused before checking the signature`() {
        val body = codec.deviceAddBody(
            StatementCommon(acct, acct, basis.n, basis.prev),
            DeviceAddFields(PublicBytes(ByteArray(bSignKey.size)), bSession.publicKey, bPqSignKey),
        )
        val run = Run(
            tamper = { side, message ->
                if (side == Side.Reader && isFlow(message, 2)) flow(message) { it[0] = CborBytes(body) } else message
            },
        ).go()
        assertEquals(PairingFailure.UnusableKey, run.failure(Side.Shower))
    }

    @Test
    fun `a wrong key in message 2 ends it`() {
        val other = x25519Half(SealingKeys.of(primitives, random()).publicKey)
        assertEquals(PairingFailure.WrongKey, Run(shower = shower(peerKey = other)).go().failure(Side.Shower))
        // The reader checks the shower's key against the code.
        val wrongCode = AddDeviceJoiner(primitives, code, PairingHandshake(hh, bKey, other), random(), bDevice)
        assertEquals(PairingFailure.WrongKey, (wrongCode.start().end as PairingEnd.Failed).failure)
    }

    @Test
    fun `a deviceAdd whose n or prev is not the one given ends it`() {
        val changes = listOf<(MutableList<CborItem>) -> Unit>(
            { it[0] = CborUInt(basis.n + 1uL) },
            { it[1] = CborList(emptyList()) },
        )
        changes.forEach { change ->
            // B is handed other values than A gave; A sees a body other than the one it asked for.
            val run = Run(
                tamper = { side, message ->
                    if (side == Side.Shower && isFlow(message, 1)) flow(message, change) else message
                },
            ).go()
            assertEquals(PairingFailure.NotAsGiven, run.failure(Side.Shower))
        }
        // A finishes another deviceAdd than the one B signed: B sees a statement other than its own.
        val other = codec.deviceAddBody(
            StatementCommon(acct, acct, basis.n + 1uL, basis.prev),
            DeviceAddFields(bSignKey, bSession.publicKey, bPqSignKey),
        )
        val forged = codec.finishDeviceAdd(other, codec.signDeviceAdd(other, bDevice.key), person)
        val run = Run(
            tamper = { side, message ->
                if (side == Side.Shower && isFlow(message, 3)) flow(message) { it[0] = CborBytes(forged) } else message
            },
        ).go()
        assertEquals(PairingFailure.NotAsGiven, run.failure(Side.Reader))
    }

    @Test
    fun `a seal that does not open, or one opened for another hh, ends it`() {
        val flipped = Run(
            tamper = { side, message ->
                if (side == Side.Shower && isFlow(message, 3)) {
                    flow(message) { items ->
                        val sealed = (items[1] as CborBytes).value.copyOf()
                        sealed[sealed.lastIndex] = (sealed.last() + 1).toByte()
                        items[1] = CborBytes(sealed)
                    }
                } else {
                    message
                }
            },
        ).go()
        assertEquals(PairingFailure.SealDoesNotOpen, flipped.failure(Side.Reader))
        val otherHh = Run(reader = reader(handshakeHash = PublicBytes(random()))).go()
        assertEquals(PairingFailure.SealDoesNotOpen, otherHh.failure(Side.Reader))
    }

    @Test
    fun `a secret that does not fit the person's key ends it`() {
        val run = Run(
            tamper = { side, message ->
                if (side == Side.Shower && isFlow(message, 3)) {
                    flow(message) { items ->
                        val deviceAdd = (codec.read((items[0] as CborBytes).value) as Read.Ok).value.id
                        val wrong = personKeysPlaintext(random(), sealingSecret)
                        val context = personKeysContext(acct, acct, deviceAdd, hh)
                        items[1] = CborBytes(primitives.seal(bSession.publicKey, Labels.PERSON_KEYS, context, wrong))
                    }
                } else {
                    message
                }
            },
        ).go()
        assertEquals(PairingFailure.SecretsDoNotFit, run.failure(Side.Reader))
        // The shower's own caller handing in keys that are not the person's ends it too, before anything is sealed.
        val wrongKeys = Run(keys = { personKeys(seed = random()) }).go()
        assertEquals(PairingFailure.WrongPersonKeys, wrongKeys.failure(Side.Shower))
        assertTrue(wrongKeys.sent.getValue(Side.Shower).count { it == PairingTypes.FLOW } == 1)
    }

    @Test
    fun `a nonce that does not fit its commitment ends it`() {
        val run = Run(
            tamper = { side, message ->
                if (message.type == PairingTypes.REVEAL && side == Side.Shower) {
                    PairingMessages.write(PairingMessage.Reveal(PublicBytes(random())))
                } else {
                    message
                }
            },
        ).go()
        assertEquals(PairingFailure.CommitmentMismatch, run.failure(Side.Reader))
        assertNull(run.digits[Side.Reader])
    }

    @Test
    @Suppress("CyclomaticComplexMethod") // One tampering for each case.
    fun `a message of another number, out of turn, or of another type ends it`() {
        val cases = listOf<Pair<(Side, MessageBytes) -> MessageBytes, Side>>(
            { side: Side, message: MessageBytes ->
                if (side == Side.Shower && isFlow(message, 1)) renumber(flow(message) { it.clear() }, 3) else message
            } to Side.Reader,
            { side: Side, message: MessageBytes ->
                if (side == Side.Reader && isFlow(message, 2)) renumber(message, 4) else message
            } to Side.Shower,
            { side: Side, message: MessageBytes ->
                val commit = side == Side.Shower && message.type == PairingTypes.COMMIT
                if (commit) write(PairingMessage.Confirm) else message
            } to Side.Reader,
            { side: Side, message: MessageBytes ->
                val nonce = side == Side.Reader && message.type == PairingTypes.NONCE
                if (nonce) MessageBytes(1, ByteArray(0)) else message
            } to Side.Shower,
            { side: Side, message: MessageBytes ->
                val boxes = PairingMessage.Boxes(listOf(PublicBytes(ByteArray(3))))
                if (side == Side.Reader && message.type == PairingTypes.CONFIRM) write(boxes) else message
            } to Side.Shower,
        )
        cases.forEach { (tamper, side) ->
            assertEquals(PairingFailure.OutOfTurn, Run(tamper = tamper).go().failure(side))
        }
        val malformed = Run(
            tamper = { side, message ->
                if (side == Side.Reader && isFlow(message, 2)) flow(message) { it.removeAt(1) } else message
            },
        ).go()
        assertEquals(PairingFailure.Malformed, malformed.failure(Side.Shower))
    }

    @Test
    fun `statements that are not an account's, or that do not show the shower as its device, end it`() {
        val reversed = Run(
            tamper = { side, message ->
                if (side == Side.Shower && message.type == PairingTypes.STATEMENTS) {
                    PairingMessages.write(PairingMessage.Statements(statements.reversed().map(::PublicBytes)))
                } else {
                    message
                }
            },
        ).go()
        assertEquals(PairingFailure.BadStatements, reversed.failure(Side.Reader))
        val garbled = Run(
            tamper = { side, message ->
                if (side == Side.Shower && message.type == PairingTypes.STATEMENTS) {
                    write(PairingMessage.Statements(listOf(PublicBytes(statements[0]), PublicBytes(byteArrayOf(1, 2)))))
                } else {
                    message
                }
            },
        ).go()
        assertEquals(PairingFailure.BadStatements, garbled.failure(Side.Reader))
        val genesisAlone = Run(shower = shower(statements = statements.take(1))).go()
        assertEquals(PairingFailure.NotADevice, genesisAlone.failure(Side.Reader))
        assertNotNull(genesisAlone.digits[Side.Reader])
    }

    private fun write(message: PairingMessage) = PairingMessages.write(message)

    private fun renumber(
        message: MessageBytes,
        number: Int,
    ): MessageBytes {
        val flow = (PairingMessages.read(message) as PairingRead.Ok).message as PairingMessage.Flow
        return PairingMessages.write(PairingMessage.Flow(number.toULong(), flow.items))
    }
}
