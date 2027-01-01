package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.takeStatement
import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.CborItem
import com.artemchep.keyguard.feature.nativeaccount.codec.CborList
import com.artemchep.keyguard.feature.nativeaccount.codec.CborUInt
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecordFields
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecords
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeCryptoAdapter
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonPublicKey
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.Recovery
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.Signatures
import com.artemchep.keyguard.feature.nativeaccount.codec.SigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.cborMap
import com.artemchep.keyguard.feature.nativeaccount.codec.devicePqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.codec.encodeCbor
import com.artemchep.keyguard.feature.nativeaccount.codec.ok
import com.artemchep.keyguard.feature.nativeaccount.codec.pqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.FinishedStatement
import com.artemchep.keyguard.feature.nativeaccount.write.HostCodec
import com.artemchep.keyguard.feature.nativeaccount.write.HostFixture
import com.artemchep.keyguard.feature.nativeaccount.write.Invitee
import com.artemchep.keyguard.feature.nativeaccount.write.Named
import com.artemchep.keyguard.feature.nativeaccount.write.PersonSigner
import com.artemchep.keyguard.feature.nativeaccount.write.Signed
import com.artemchep.keyguard.feature.nativeaccount.write.StatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.TestPerson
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
 * Flow 2 of a pairing, between [InviteShower] on a
 * host's device and [InviteReader] on the invitee's, with real keys through the native
 * library, every message cut into frames and joined. Then each way it must end early, each by
 * itself.
 */
@Suppress("TooManyFunctions", "LargeClass") // One test for each way flow 2 ends, and the harness.
class InviteFlowTest {
    private val crypto = NativeCryptoAdapter
    private val codec = HostCodec(crypto, crypto::signingKey)
    private val primitives = codec.primitives

    private fun random(size: Int = 32) = crypto.randomBytes(size)

    private fun x25519Half(sessionKey: PublicBytes) = PublicBytes(sessionKey.toByteArray().copyOf(32))

    /** The host's account, its first device H, and the X25519 key H pairs with. */
    private val fixture = HostFixture(AccountType.Shareable, codec)
    private val acct = fixture.acct

    private fun sessionKeyOf(
        device: Id,
        of: HostFixture = fixture,
    ) = x25519Half(assertIs<DeviceAddFields>(of.read(device).fields.kind).sessionKey)

    private val hKey = sessionKeyOf(fixture.made.device)

    // G: the person's secrets and the device's keys, drawn before it pairs.
    private val personSeed = random()
    private val sealingSecret = random()
    private val kitCode = random()
    private val personKey = crypto.signingKey(personSeed)
    private val gPersonKey = crypto.personKey(primitives, personSeed)
    private val gPerson = JoiningPerson(personSeed, sealingSecret, kitCode, personKey)
    private val gSignKey = PublicBytes(crypto.ed25519PublicKey(personSeed))
    private val gSealKey = SealingKeys.of(primitives, sealingSecret).publicKey
    private val gKit = RecoveryKit(primitives).commitment(kitCode)
    private val gPqSignKey = pqSignKeyOf(primitives, personSeed)
    private val deviceSeed = random()
    private val sessionSecret = random()
    private val gSession = SealingKeys.of(primitives, sessionSecret)
    private val gKey = x25519Half(gSession.publicKey)
    private val gDevice = JoiningDevice(
        PublicBytes(crypto.ed25519PublicKey(deviceSeed)),
        gSession,
        devicePqSignKeyOf(primitives, deviceSeed),
        crypto.deviceKey(primitives, deviceSeed),
        label = "Grandmother's tablet",
        platform = "ios",
    )

    private val hh = PublicBytes(random())

    private fun code(
        showerKey: PublicBytes = hKey,
        purpose: PairingPurpose = PairingPurpose.Invite,
    ) = NativePairingCode(random(), showerKey, 1_794_816_000L, null, null, purpose)

    private fun statementsOf(of: HostFixture = fixture): List<ByteArray> {
        val ids = of.holdings.statements.keys.sortedBy { if (it == of.acct) 0 else 1 }
        return ids.map { of.bytes.getValue(it) }
    }

    private fun shower(
        code: NativePairingCode,
        of: HostFixture = fixture,
        ownKey: PublicBytes = code.showerKey,
    ) = InviteShower(
        primitives,
        code,
        PairingHandshake(hh, ownKey, gKey),
        random(),
        of.held,
        statementsOf(of),
        "Guest",
    )

    private fun reader(
        code: NativePairingCode,
        handshakeHash: PublicBytes = hh,
    ) = InviteReader(
        primitives,
        code,
        PairingHandshake(handshakeHash, gKey, code.showerKey),
        random(),
        gDevice,
        gPerson,
    )

    /** The host gives its key and the statements it holds at signing time, supplied by [atSign]. */
    private inner class Run(
        val code: NativePairingCode = code(),
        val shower: InviteShower = shower(code),
        val reader: InviteReader = reader(code),
        val signer: PersonSigner = fixture.host.signer,
        val atSign: () -> Pair<StatementsHeld, List<ByteArray>> = { fixture.held to statementsOf() },
        val tamper: (Side, MessageBytes) -> MessageBytes = { _, message -> message },
    ) : PairingExchange(shower, reader) {
        /** The type of the message whose arrival ended each side, where one did. */
        val endedBy = mutableMapOf<Side, Int>()
        val asked = mutableMapOf(Side.Shower to mutableListOf<PairingAsk>(), Side.Reader to mutableListOf())

        /** Each step, as its `toString` prints it. */
        val printed = mutableListOf<String>()
        val sent = mutableMapOf(Side.Shower to mutableListOf<MessageBytes>(), Side.Reader to mutableListOf())
        var stored: Named? = null

        /** The types the step that stored the `personAdd` sent. */
        var sentWithStore: List<Int> = emptyList()

        fun go(): Run = apply {
            exchange(
                deliver = { side, message -> tamper(side, message).also { sent.getValue(side) += it } },
                answer = { _, ask ->
                    when (ask) {
                        is PairingAsk.ShowDigits -> PairingInput.DigitsConfirmed

                        PairingAsk.AppPassword -> {
                            val (held, statements) = atSign()
                            PairingInput.Signer(signer, held, statements)
                        }

                        is PairingAsk.AcceptAccount, PairingAsk.HeldNow -> null
                    }
                },
                onStep = { side, input, step ->
                    if (step.end != null && side !in ends && input is PairingInput.Arrived) {
                        endedBy[side] = input.message.type
                    }
                    printed += step.toString()
                    step.ask?.let { asked.getValue(side) += it }
                    step.store?.let {
                        assertNull(stored, "a personAdd is stored once")
                        stored = it
                        sentWithStore = step.send.map { message -> message.type }
                    }
                },
            )
        }
    }

    private fun write(message: PairingMessage) = PairingMessages.write(message)

    /** The host's signer, counting the signatures its key makes. */
    private class CountingSigner(of: PersonSigner) {
        var signed = 0
        val signer = PersonSigner(
            PersonSigningKey { message ->
                signed += 1
                of.key.sign(message)
            },
            of.signKey,
            of.sealKey,
            of.pqSignKey,
        )
    }

    /** The items of a Flow message, changed by [change]. */
    private fun flow(
        message: MessageBytes,
        change: (MutableList<CborItem>) -> Unit,
    ): MessageBytes {
        val flow = checkNotNull(flowOf(message))
        return write(PairingMessage.Flow(flow.number, flow.items.toMutableList().also(change)))
    }

    /** A tampering of the [number]th Flow message of [side] by [change]. */
    private fun tamperFlow(
        side: Side,
        number: Int,
        change: (MutableList<CborItem>) -> Unit,
    ): (Side, MessageBytes) -> MessageBytes = { from, message ->
        if (from == side && isFlow(message, number)) flow(message, change) else message
    }

    private fun bytesOf(item: CborItem) = (item as CborBytes).value

    // ------------------------------------------------------------------------ the whole flow

    @Test
    @Suppress("LongMethod") // The whole flow, and what both sides then hold.
    fun `flow 2 runs to its end, and the rules judge the new person active with one device, the host unchanged`() {
        val before = AccountState.of(fixture.holdings)
        val run = Run().go()
        assertEquals(run.digits[Side.Shower], run.digits[Side.Reader])
        assertEquals(
            with(PairingTypes) { listOf(COMMIT, REVEAL, FLOW, STATEMENTS, FLOW) },
            run.sent.getValue(Side.Shower).map { it.type },
        )
        assertEquals(
            with(PairingTypes) { listOf(NONCE, CONFIRM, FLOW, FLOW) },
            run.sent.getValue(Side.Reader).map { it.type },
        )
        // The personAdd is handed out to be stored in the step that sends message 3, with it.
        val stored = assertNotNull(run.stored)
        assertEquals(listOf(PairingTypes.STATEMENTS, PairingTypes.FLOW), run.sentWithStore)
        val invited = assertIs<PairingEnd.Added>(run.ends[Side.Shower])
        val joined = assertIs<PairingEnd.JoinedAsGuest>(run.ends[Side.Reader])
        val person = stored.statement.statement.id
        assertEquals(person, invited.person)
        assertEquals(person, joined.person)
        assertEquals(acct, joined.account)
        assertEquals(AccountType.Shareable, joined.type)
        assertContentEquals(invited.deviceAdd.bytes, joined.deviceAdd.bytes)
        assertContentEquals(stored.nameRecord, joined.nameRecord)
        assertEquals(statementsOf().map(::PublicBytes) + PublicBytes(stored.statement.bytes), joined.statements)
        val added = assertIs<PersonAddFields>(fixture.kindOf(stored.statement.bytes))
        assertEquals(
            Invitee(gSignKey, gSealKey, gKit, gPqSignKey),
            Invitee(added.signKey, added.sealKey, added.kit, added.pqSignKey),
        )
        assertEquals((NameRecords(primitives).read(stored.nameRecord) as Read.Ok).value.id, added.name)
        // The invitee's first deviceAdd carries its device's label and platform.
        val deviceAdd = assertIs<DeviceAddFields>(fixture.kindOf(joined.deviceAdd.bytes))
        assertEquals("Grandmother's tablet" to "ios", deviceAdd.label to deviceAdd.platform)
        val statement = assertIs<DeviceAdd>(invited.deviceAdd.statement)
        assertEquals("Grandmother's tablet" to "ios", statement.label to statement.platform)

        // The host's device takes both: the new person is active with one device; nothing else changed.
        fixture.hostTakes(stored.statement)
        fixture.hostTakes(invited.deviceAdd)
        val after = AccountState.of(fixture.holdings)
        assertEquals(true, after.people[person])
        val devices = after.devices.filterValues { it.person == person }
        assertEquals(setOf(invited.deviceAdd.statement.id), devices.keys)
        assertTrue(devices.values.single().active)
        assertEquals(before.people, after.people - person)
        assertEquals(before.devices, after.devices - invited.deviceAdd.statement.id)

        // The invitee's device, as the new person, takes every statement it was handed and its own.
        var guest = HostFixture.empty(acct, invited.deviceAdd.statement.id, AccountType.Shareable, person)
        (
            fixture.holdings.statements.values.filter { it.id != invited.deviceAdd.statement.id }
                .sortedBy { if (it.id == acct) 0 else 1 } + invited.deviceAdd.statement
            )
            .forEach { statement ->
                val taken = takeStatement(guest, statement)
                assertEquals(StatementAnswer.Take, taken.answer, statement::class.simpleName)
                guest = taken.holdings
            }
        val seen = AccountState.of(guest)
        assertEquals(true, seen.people[person])
        assertTrue(seen.isActiveDeviceOf(invited.deviceAdd.statement.id, person))
        assertTrue(seen.isActive(fixture.made.device))

        // The recovery box is the person's, signed by their new key, and opens with the kit.
        val box = RecoveryKit(primitives).readBox(joined.recoveryBox).ok()
        assertEquals(person, box.fields.person)
        assertTrue(Signatures(primitives).checkRecoveryBox(box, PersonPublicKey(gSignKey, gPqSignKey)))
        val maker = fixture.codec.statements.read(stored.statement.bytes).ok()
        val recovered = assertIs<Recovery.Recovered>(RecoveryKit(primitives).recover(kitCode, box, maker)).secrets
        assertContentEquals(personSeed, recovered.signingSeed)
        assertContentEquals(sealingSecret, recovered.sealingSecret)

        // After the end, a step gives Over: nothing more to store or send.
        val late = run.shower.step(PairingInput.Arrived(write(PairingMessage.Confirm)))
        assertEquals(PairingEnd.Over, late.end)
        assertTrue(late.send.isEmpty())
        val lateReader = run.reader.step(PairingInput.Arrived(write(PairingMessage.Confirm)))
        assertEquals(PairingEnd.Over, lateReader.end)
        assertTrue(lateReader.send.isEmpty())
    }

    @Test
    fun `after its end a message 2, 3 or 4 that arrives again carries nothing to store or send`() {
        val run = Run().go()
        assertIs<PairingEnd.Added>(run.ends[Side.Shower])
        assertIs<PairingEnd.JoinedAsGuest>(run.ends[Side.Reader])
        val fromReader = run.sent.getValue(Side.Reader).filter { isFlow(it, 2) || isFlow(it, 4) }
        assertEquals(2, fromReader.size)
        fromReader.forEach { message ->
            val late = run.shower.step(PairingInput.Arrived(message))
            assertEquals(PairingEnd.Over, late.end)
            assertNull(late.store)
            assertTrue(late.send.isEmpty())
        }
        val third = run.sent.getValue(Side.Shower).single { isFlow(it, 3) }
        val late = run.reader.step(PairingInput.Arrived(third))
        assertEquals(PairingEnd.Over, late.end)
        assertTrue(late.send.isEmpty())
        // A failed end is given again: it holds nothing to store.
        val failed = Run(signer = fixture.guest("Other").signer).go()
        val again = failed.shower.step(PairingInput.Arrived(write(PairingMessage.Confirm)))
        assertEquals(PairingEnd.Failed(PairingFailure.WrongPersonKeys), again.end)
        assertNull(again.store)
    }

    @Test
    fun `no step prints the digits`() {
        val run = Run().go()
        val digits = checkNotNull(run.digits[Side.Shower])
        assertTrue(run.printed.isNotEmpty())
        assertTrue(run.printed.none { digits in it }, run.printed.toString())
        assertEquals("ShowDigits", PairingAsk.ShowDigits(digits).toString())
    }

    @Test
    fun `nothing secret of the invitee's is in any message`() {
        val run = Run().go()
        assertIs<PairingEnd.JoinedAsGuest>(run.ends[Side.Reader])
        val personSealing = SealingKeys.of(primitives, sealingSecret)
        val secrets = mapOf(
            "signing seed" to personSeed,
            "sealing secret" to sealingSecret,
            "kit code" to kitCode,
            "device seed" to deviceSeed,
            "session secret" to sessionSecret,
            "person's X25519 secret" to personSealing.x25519Secret,
            "person's ML-KEM key" to personSealing.mlKemDecapsulationKey.copyOf(64),
            "device's X25519 secret" to gSession.x25519Secret,
            "device's ML-KEM key" to gSession.mlKemDecapsulationKey.copyOf(64),
            "kit's signing seed" to RecoveryKit(primitives).signingSeed(kitCode),
            "kit's box key" to RecoveryKit(primitives).boxKey(kitCode),
        )
        val messages = run.sent.values.flatten().map { it.bytes } + listOfNotNull(run.stored?.statement?.bytes)
        secrets.forEach { (name, secret) ->
            assertTrue(messages.none { contains(it, secret) }, "$name is in a message")
        }
    }

    private fun contains(
        haystack: ByteArray,
        needle: ByteArray,
    ): Boolean = (0..haystack.size - needle.size).any { start ->
        needle.indices.all { haystack[start + it] == needle[it] }
    }

    // ------------------------------------------------------------------------ the state H signs for

    @Test
    fun `a removal of the host's device taken while its person compared digits ends it before signing`() {
        val run = Run(
            atSign = {
                val removal = fixture.writer.deviceRemove(fixture.held, fixture.made.device, false, fixture.host.signer)
                fixture.hostTakes(assertIs<Signed.Done<FinishedStatement>>(removal).value)
                fixture.held to statementsOf()
            },
        ).go()
        assertEquals(PairingFailure.StateChanged, run.failure(Side.Shower))
        assertNull(run.stored)
        assertTrue(run.sent.getValue(Side.Shower).none { isFlow(it, 3) || it.type == PairingTypes.STATEMENTS })
    }

    @Test
    fun `what the host's device took meanwhile is what it signs for and sends`() {
        val reads = mutableListOf<Int>()
        val run = Run(
            atSign = {
                fixture.create()
                val current = statementsOf()
                fixture.held to indexed(current.size) { index ->
                    reads += index
                    current[index]
                }
            },
        ).go()
        // Read caller-owned bytes once. Validation and sending both use that frozen copy.
        assertEquals(statementsOf().indices.toList(), reads)
        val joined = assertIs<PairingEnd.JoinedAsGuest>(run.ends[Side.Reader])
        val stored = assertNotNull(run.stored)
        // The collection made while the person typed the password went to the invitee...
        assertEquals(statementsOf().map(::PublicBytes) + PublicBytes(stored.statement.bytes), joined.statements)
        // ... and the personAdd names it in its `prev`, as one signed after it.
        val prev = fixture.codec.statements.read(stored.statement.bytes).ok().fields.common.prev
        assertEquals(statementBasis(fixture.held).prev.toSet(), prev.toSet())
    }

    @Test
    fun `the holdings of an active host device with another device's handshake key show no code and sign nothing`() {
        // Before a code is shown: a key that is not this device's.
        val stranger = x25519Half(SealingKeys.of(primitives, random()).publicKey)
        assertEquals(PairingFailure.WrongKey, InviteShower.refusal(primitives, fixture.held, statementsOf(), stranger))
        val started = shower(code(showerKey = stranger)).start()
        assertEquals(PairingFailure.WrongKey, (started.end as PairingEnd.Failed).failure)

        // Then, with the state read under the lock: that of another device of the host.
        val second = fixture.secondHostDevice()
        val run = Run(atSign = { StatementsHeld.of(second) to statementsOf() }).go()
        assertEquals(PairingFailure.StateChanged, run.failure(Side.Shower))
        assertNull(run.stored)
        // Or of another account, a shareable one: only the account tells it apart.
        val other = HostFixture(AccountType.Shareable, codec)
        val elsewhere = Run(atSign = { other.held to statementsOf(other) }).go()
        assertEquals(PairingFailure.StateChanged, elsewhere.failure(Side.Shower))
        assertNull(elsewhere.stored)
    }

    @Test
    fun `the bytes at signing are the state - every statement read, exactly the holdings' statements`() {
        val counting = CountingSigner(fixture.host.signer)
        val refused = { atSign: () -> Pair<StatementsHeld, List<ByteArray>> ->
            val run = Run(signer = counting.signer, atSign = atSign).go()
            assertEquals(PairingFailure.StateChanged, run.failure(Side.Shower))
            assertNull(run.stored)
            assertTrue(run.sent.getValue(Side.Shower).none { isFlow(it, 3) || it.type == PairingTypes.STATEMENTS })
        }
        // Holdings with a collection made meanwhile, and bytes that lack it.
        refused {
            val older = statementsOf()
            fixture.create()
            fixture.held to older
        }
        // A statement of another shareable account added to the bytes.
        val other = HostFixture(AccountType.Shareable, codec)
        refused { fixture.held to statementsOf() + other.bytes.getValue(other.made.device) }
        // A statement twice, or one of a later format, which the holdings cannot hold.
        refused { fixture.held to statementsOf() + statementsOf().last() }
        refused { fixture.held to statementsOf() + LATER }
        assertEquals(0, counting.signed, "the host's key signed nothing")
    }

    @Test
    fun `the device at signing is the device at the start - another of the host with the same key signs nothing`() {
        // A second device of the host whose sessionKey is that of the device that shows the code.
        val seed = random()
        val basis = statementBasis(fixture.held)
        val hSession = assertIs<DeviceAddFields>(fixture.read(fixture.made.device).fields.kind).sessionKey
        val half = checkNotNull(
            fixture.writer.deviceAddHalf(
                acct, basis.by, basis.n, basis.prev, PublicBytes(crypto.ed25519PublicKey(seed)), hSession,
                devicePqSignKeyOf(primitives, seed), crypto.deviceKey(primitives, seed),
                minimum = 1uL,
            ),
        )
        val finished = fixture.writer.finishDeviceAdd(half, fixture.host.signer, minimum = 1uL)
        val twin = fixture.hostTakes(checkNotNull(finished))
        val counting = CountingSigner(fixture.host.signer)
        val run = Run(
            signer = counting.signer,
            atSign = {
                // The showing device is removed meanwhile; the state read is the twin's.
                val removal = fixture.writer.deviceRemove(fixture.held, fixture.made.device, false, fixture.host.signer)
                fixture.hostTakes(assertIs<Signed.Done<FinishedStatement>>(removal).value)
                fixture.held.copy(device = twin.statement.id) to statementsOf()
            },
        ).go()
        assertEquals(PairingFailure.StateChanged, run.failure(Side.Shower))
        assertNull(run.stored)
        assertEquals(0, counting.signed)
    }

    @Test
    fun `statements that do not fit a message end it before the host's key signs`() {
        val counting = CountingSigner(fixture.host.signer)
        val big = ByteArray(MESSAGE_ABOVE_LIMIT)
        val run = Run(signer = counting.signer, atSign = { fixture.held to statementsOf() + big }).go()
        assertEquals(PairingFailure.TooLarge, run.failure(Side.Shower))
        assertNull(run.stored)
        val ones = List(PAIRING_STATEMENTS_COUNT_LIMIT) { ByteArray(1) }
        val many = Run(signer = counting.signer, atSign = { fixture.held to statementsOf() + ones })
        assertEquals(PairingFailure.TooLarge, many.go().failure(Side.Shower))
        assertNull(many.stored)
        assertEquals(0, counting.signed, "the host's key signed nothing")
        // The same signer signs where the history fits: what is counted is its every signature.
        assertIs<PairingEnd.Added>(Run(signer = counting.signer).go().ends[Side.Shower])
        assertEquals(1, counting.signed)
    }

    // ------------------------------------------------------------------------ message 2, on H

    @Test
    fun `a wrong sig ends it on the host's device`() {
        val run = Run(
            tamper = tamperFlow(Side.Reader, 2) { items ->
                val sig = bytesOf(items[4]).copyOf()
                sig[0] = (sig[0] + 1).toByte()
                items[4] = CborBytes(sig)
            },
        ).go()
        assertEquals(PairingFailure.BadSignature, run.failure(Side.Shower))
        assertNull(run.stored)
    }

    @Test
    fun `a message 2 without pqSignKey, or with another, ends it on the host's device`() {
        // Removing pqSignKey leaves too few fields in message 2.
        val withoutPqKey = Run(
            tamper = tamperFlow(Side.Reader, 2) { items -> items.removeAt(3) },
        ).go()
        assertEquals(PairingFailure.Malformed, withoutPqKey.failure(Side.Shower))
        assertNull(withoutPqKey.stored)
        // The signature covers pqSignKey: another one does not check.
        val otherPqKey = Run(
            tamper = tamperFlow(Side.Reader, 2) { items ->
                items[3] = CborBytes(pqSignKeyOf(primitives, random()).toByteArray())
            },
        ).go()
        assertEquals(PairingFailure.BadSignature, otherPqKey.failure(Side.Shower))
        assertNull(otherPqKey.stored)
    }

    @Test
    fun `a sig of another handshake ends it on the host's device`() {
        val code = code()
        val run = Run(code = code, reader = reader(code, handshakeHash = PublicBytes(random()))).go()
        assertEquals(PairingFailure.BadSignature, run.failure(Side.Shower))
        assertNull(run.stored)
    }

    @Test
    fun `a public key that does not check ends it on the host's device, though signed`() {
        // The X25519 half of the sealing key all zeros: a point of small order. Signed as G would.
        val bad = gSealKey.toByteArray().also { it.fill(0, 0, 32) }
        val run = Run(
            tamper = tamperFlow(Side.Reader, 2) { items ->
                val invitee = Invitee(gSignKey, PublicBytes(bad), gKit, gPqSignKey)
                items[1] = CborBytes(bad)
                items[4] = CborBytes(JoinSignatures(primitives).sign(gPersonKey, acct, hh, invitee).toByteArray())
            },
        ).go()
        assertEquals(PairingFailure.UnusableKey, run.failure(Side.Shower))
        assertNull(run.stored)
        // Refused on message 2 itself, not later by the writer: the password is never asked for.
        assertTrue(PairingAsk.AppPassword !in run.asked.getValue(Side.Shower))
    }

    // ------------------------------------------------------------------------ message 3, on G

    /** A tampering of message 3 that puts [personAdd] and [nameRecord] in its places. */
    private fun replacePersonAdd(
        personAdd: ByteArray,
        nameRecord: ByteArray? = null,
    ) = tamperFlow(Side.Shower, 3) { items ->
        items[0] = CborBytes(personAdd)
        nameRecord?.let { items[1] = CborBytes(it) }
    }

    /** A `personAdd` the host signs, from a copy of its state, for [invitee]. */
    private fun otherPersonAdd(invitee: Invitee): Named {
        val signed = fixture.hosts.personAdd(fixture.held, invitee, "Guest", fixture.host.signer, fixture.genesis)
        return assertIs<Signed.Done<Named>>(signed).value
    }

    @Test
    fun `a personAdd with another key or kit ends it on the invitee's device`() {
        val otherSeed = random()
        val others = listOf(
            Invitee(PublicBytes(crypto.ed25519PublicKey(otherSeed)), gSealKey, gKit, gPqSignKey),
            Invitee(gSignKey, SealingKeys.of(primitives, random()).publicKey, gKit, gPqSignKey),
            Invitee(gSignKey, gSealKey, RecoveryKit(primitives).commitment(random()), gPqSignKey),
            Invitee(gSignKey, gSealKey, gKit, pqSignKeyOf(primitives, otherSeed)),
        )
        others.forEach { invitee ->
            val other = otherPersonAdd(invitee)
            val run = Run(tamper = replacePersonAdd(other.statement.bytes, other.nameRecord)).go()
            assertEquals(PairingFailure.NotAsGiven, run.failure(Side.Reader), invitee.toString())
            assertTrue(run.sent.getValue(Side.Reader).none { isFlow(it, 4) })
        }
    }

    @Test
    fun `a personAdd of another signer ends it on the invitee's device`() {
        val run = Run(
            tamper = { side, message ->
                if (side == Side.Shower && isFlow(message, 3)) {
                    flow(message) { items ->
                        val fields = fixture.codec.statements.read(bytesOf(items[0])).ok().fields
                        val other = crypto.personKey(primitives, random())
                        items[0] = CborBytes(fixture.codec.statements.write(fields, other))
                    }
                } else {
                    message
                }
            },
        ).go()
        assertEquals(PairingFailure.BadSignature, run.failure(Side.Reader))
        // A personAdd whose `by` is a guest, though the host's key signed it: only its `by`
        // refuses it (were it not checked, the rules would refuse it as not the host's).
        val guest = fixture.guest("Other")
        val byGuest = Run(
            tamper = { side, message ->
                if (side == Side.Shower && isFlow(message, 3)) {
                    flow(message) { items ->
                        val fields = fixture.codec.statements.read(bytesOf(items[0])).ok().fields
                        val common = fields.common.copy(by = guest.id)
                        val forged = fixture.codec.statements.write(fields.copy(common = common), fixture.codec.person)
                        items[0] = CborBytes(forged)
                    }
                } else {
                    message
                }
            },
        ).go()
        assertEquals(PairingFailure.BadSignature, byGuest.failure(Side.Reader))
    }

    @Test
    fun `a name record that does not match ends it on the invitee's device`() {
        val other = NameRecords(primitives).write(NameRecordFields(PublicBytes(random(16)), "Guest"))
        val run = Run(tamper = tamperFlow(Side.Shower, 3) { items -> items[1] = CborBytes(other) }).go()
        assertEquals(PairingFailure.NameMismatch, run.failure(Side.Reader))
    }

    @Test
    fun `what does not read ends it as malformed when it arrives, on the invitee's device`() {
        // A statement of the account's that does not read: refused with its message, before message 3.
        val statement = Run(
            tamper = { side, message ->
                if (side == Side.Shower && message.type == PairingTypes.STATEMENTS) {
                    val garbled = listOf(PublicBytes(fixture.genesis), PublicBytes(byteArrayOf(1, 2)))
                    write(PairingMessage.Statements(garbled))
                } else {
                    message
                }
            },
        )
        statement.go()
        assertEquals(PairingFailure.Malformed, statement.failure(Side.Reader))
        assertEquals(PairingTypes.STATEMENTS, statement.endedBy[Side.Reader], "ended by the batch itself")
        assertEquals(3, statement.sent.getValue(Side.Reader).size, "Nonce, Confirm, message 2, and nothing more")
        // A personAdd, or a name record, that does not read.
        val personAdd = Run(tamper = tamperFlow(Side.Shower, 3) { items -> items[0] = CborBytes(byteArrayOf(1)) }).go()
        assertEquals(PairingFailure.Malformed, personAdd.failure(Side.Reader))
        val name = Run(tamper = tamperFlow(Side.Shower, 3) { items -> items[1] = CborBytes(byteArrayOf(1)) }).go()
        assertEquals(PairingFailure.Malformed, name.failure(Side.Reader))
    }

    @Test
    fun `what does not read ends it, larger than an object as too large, else malformed - each object of flow 2`() {
        // The genesis of message 1.
        val genesis = { bytes: ByteArray -> Run(tamper = tamperFlow(Side.Shower, 1) { it[0] = CborBytes(bytes) }).go() }
        for ((bytes, failure) in listOf(byteArrayOf(1) to PairingFailure.Malformed, OVER to PairingFailure.TooLarge)) {
            val run = genesis(bytes)
            assertEquals(failure, run.failure(Side.Reader))
            assertEquals(PairingTypes.FLOW, run.endedBy[Side.Reader])
            assertEquals(2, run.sent.getValue(Side.Reader).size, "Nonce, Confirm, and no message 2")
        }
        // A statement of a Statements message: told by the message's reader, before message 3.
        val statement = Run(
            tamper = { side, message ->
                if (side == Side.Shower && message.type == PairingTypes.STATEMENTS) {
                    write(PairingMessage.Statements(listOf(PublicBytes(fixture.genesis), PublicBytes(OVER))))
                } else {
                    message
                }
            },
        ).go()
        assertEquals(PairingFailure.TooLarge, statement.failure(Side.Reader))
        assertEquals(PairingTypes.STATEMENTS, statement.endedBy[Side.Reader])
        // The personAdd and the name record of message 3.
        val personAdd = Run(tamper = tamperFlow(Side.Shower, 3) { items -> items[0] = CborBytes(OVER) }).go()
        assertEquals(PairingFailure.TooLarge, personAdd.failure(Side.Reader))
        val name = Run(tamper = tamperFlow(Side.Shower, 3) { items -> items[1] = CborBytes(OVER) }).go()
        assertEquals(PairingFailure.TooLarge, name.failure(Side.Reader))
        // On the host's device, a Statements message with an object above the limit, out of turn.
        val shower = shower(code())
        shower.start()
        val step = shower.step(PairingInput.Arrived(write(PairingMessage.Statements(listOf(PublicBytes(OVER))))))
        assertEquals(PairingFailure.TooLarge, (step.end as PairingEnd.Failed).failure)
    }

    @Test
    fun `more statements than the invitee's device takes end it as too large`() {
        val code = code()
        val small = InviteReader(
            primitives,
            code,
            PairingHandshake(hh, gKey, code.showerKey),
            random(),
            gDevice,
            gPerson,
            statementsLimit = fixture.genesis.size,
        )
        assertEquals(PairingFailure.TooLarge, Run(code = code, reader = small).go().failure(Side.Reader))
        val few = InviteReader(
            primitives,
            code,
            PairingHandshake(hh, gKey, code.showerKey),
            random(),
            gDevice,
            gPerson,
            countLimit = 1,
        )
        assertEquals(PairingFailure.TooLarge, Run(code = code, reader = few).go().failure(Side.Reader))
    }

    @Test
    fun `a statement of a later format ends the invitee's pairing, its build too old, before it signs`() {
        // A new device does not join an account it is too old for. It ends
        // with its own reason, not as bad statements, installs nothing and signs no deviceAdd.
        val run = Run(
            tamper = { side, message ->
                if (side == Side.Shower && message.type == PairingTypes.STATEMENTS) {
                    val read = PairingMessages.read(message) as PairingRead.Ok
                    val sent = assertIs<PairingMessage.Statements>(read.message)
                    write(PairingMessage.Statements(sent.statements + PublicBytes(LATER)))
                } else {
                    message
                }
            },
        ).go()
        assertEquals(PairingFailure.BelowMinimum, run.failure(Side.Reader))
        assertTrue(run.ends[Side.Shower] !is PairingEnd.Added)
    }

    @Test
    fun `a guest's device that repeats the host's device's key hides nothing`() {
        // A guest's deviceAdd whose sessionKey is that of the host's device, first in the list sent.
        val guest = fixture.guest("Other")
        val seed = random()
        val basis = statementBasis(fixture.held.copy(person = guest.id))
        val hSession = assertIs<DeviceAddFields>(fixture.read(fixture.made.device).fields.kind).sessionKey
        val half = checkNotNull(
            fixture.writer.deviceAddHalf(
                acct, basis.by, basis.n, basis.prev, PublicBytes(crypto.ed25519PublicKey(seed)), hSession,
                devicePqSignKeyOf(primitives, seed), crypto.deviceKey(primitives, seed),
                minimum = 1uL,
            ),
        )
        val copy = fixture.hostTakes(checkNotNull(fixture.writer.finishDeviceAdd(half, guest.signer, minimum = 1uL)))
        val first = listOf(fixture.genesis, fixture.bytes.getValue(guest.id), copy.bytes)
        val ordered = first + statementsOf().filter { bytes -> first.none { it.contentEquals(bytes) } }
        assertEquals(statementsOf().size, ordered.size)
        val code = code()
        val handshake = PairingHandshake(hh, hKey, gKey)
        val shower = InviteShower(primitives, code, handshake, random(), fixture.held, ordered, "G")
        val run = Run(code = code, shower = shower, atSign = { fixture.held to ordered }).go()
        assertIs<PairingEnd.JoinedAsGuest>(run.ends[Side.Reader])
        assertIs<PairingEnd.Added>(run.ends[Side.Shower])
    }

    @Test
    fun `a host's device that is not the host's, not active, or of another handshake key ends it`() {
        // The invitee's device sees the key of the code it read; the host's device here is
        // honest about its own, so that only the invitee's check can refuse the key.
        val lying = { key: PublicBytes -> Run(code = code(showerKey = key), shower = shower(code())) }
        // A guest's device shows the code: its statements are the host's, its key a guest device's.
        val guest = fixture.guest("Other")
        val guestDevice = fixture.device(guest)
        val guestKey = sessionKeyOf(guestDevice.id)
        assertEquals(PairingFailure.NotADevice, lying(guestKey).go().failure(Side.Reader))

        // A second device of the host, removed.
        val second = fixture.secondHostDevice()
        val secondId = checkNotNull(second.device)
        val secondKey = sessionKeyOf(secondId)
        val removal = fixture.writer.deviceRemove(fixture.held, secondId, lost = true, fixture.host.signer)
        fixture.hostTakes(assertIs<Signed.Done<FinishedStatement>>(removal).value)
        assertEquals(PairingFailure.NotADevice, lying(secondKey).go().failure(Side.Reader))

        // A key no device of the account holds.
        val stranger = x25519Half(SealingKeys.of(primitives, random()).publicKey)
        assertEquals(PairingFailure.NotADevice, lying(stranger).go().failure(Side.Reader))
    }

    // ------------------------------------------------------------------------ message 4, on H

    /** A `deviceAdd` by [person], whose key is [signer], with [sessionKey]: G's device's keys otherwise. */
    private fun deviceAddBy(
        person: Id,
        signer: PersonSigner,
        sessionKey: PublicBytes = gSession.publicKey,
    ): ByteArray {
        val half = checkNotNull(
            fixture.writer.deviceAddHalf(
                acct, person, 1uL, emptyList(), gDevice.signKey, sessionKey, gDevice.pqSignKey, gDevice.key,
                minimum = 1uL,
            ),
        )
        return checkNotNull(fixture.writer.finishDeviceAdd(half, signer, minimum = 1uL)).bytes
    }

    @Test
    fun `the invitee's deviceAdd by another person ends it on the host's device`() {
        val other: TestPerson = fixture.guest("Other")
        val run = Run(
            tamper = tamperFlow(Side.Reader, 4) { items -> items[0] = CborBytes(deviceAddBy(other.id, other.signer)) },
        ).go()
        assertEquals(PairingFailure.NotAsGiven, run.failure(Side.Shower))
    }

    @Test
    fun `the invitee's deviceAdd with another session key ends it on the host's device`() {
        val run = Run(
            tamper = { side, message ->
                if (side == Side.Reader && isFlow(message, 4)) {
                    flow(message) { items ->
                        val person = fixture.codec.statements.read(bytesOf(items[0])).ok().by
                        val signer = PersonSigner(gPersonKey, gSignKey, gSealKey, gPqSignKey)
                        val other = SealingKeys.of(primitives, random()).publicKey
                        items[0] = CborBytes(deviceAddBy(person, signer, other))
                    }
                } else {
                    message
                }
            },
        ).go()
        assertEquals(PairingFailure.WrongKey, run.failure(Side.Shower))
    }

    @Test
    fun `a deviceAdd that does not read, or is larger than an object, ends it as such on the host's device`() {
        val garbled = Run(tamper = tamperFlow(Side.Reader, 4) { items -> items[0] = CborBytes(byteArrayOf(1)) }).go()
        assertEquals(PairingFailure.Malformed, garbled.failure(Side.Shower))
        val large = Run(
            tamper = tamperFlow(Side.Reader, 4) { items -> items[0] = CborBytes(ByteArray(OBJECT_LIMIT + 1)) },
        ).go()
        assertEquals(PairingFailure.TooLarge, large.failure(Side.Shower))
    }

    @Test
    fun `the invitee's deviceAdd with a bad signature ends it on the host's device`() {
        val run = Run(
            tamper = tamperFlow(Side.Reader, 4) { items ->
                val bytes = bytesOf(items[0]).copyOf()
                bytes[bytes.lastIndex] = (bytes.last() + 1).toByte()
                items[0] = CborBytes(bytes)
            },
        ).go()
        assertEquals(PairingFailure.BadSignature, run.failure(Side.Shower))
        // The device's signature changed, and the person's made again over it: only the
        // device's check refuses it.
        val device = Run(
            tamper = tamperFlow(Side.Reader, 4) { items ->
                val read = fixture.codec.statements.read(bytesOf(items[0])).ok()
                val bad = checkNotNull(read.deviceSignature).toByteArray()
                bad[0] = (bad[0] + 1).toByte()
                items[0] = CborBytes(fixture.codec.statements.finishDeviceAdd(read.body, bad, gPersonKey))
            },
        ).go()
        assertEquals(PairingFailure.BadSignature, device.failure(Side.Shower))
    }

    // ------------------------------------------------------------------------ the account's type

    @Test
    fun `a private account ends it on either side`() {
        val private = HostFixture(AccountType.Private, codec)
        val privateKey = sessionKeyOf(private.made.device, private)
        assertEquals(
            PairingFailure.PrivateAccount,
            InviteShower.refusal(primitives, private.held, statementsOf(private), privateKey),
        )
        val shower = shower(code(showerKey = privateKey), of = private)
        assertEquals(PairingFailure.PrivateAccount, (shower.start().end as PairingEnd.Failed).failure)

        // The invitee's device handed a private account's genesis.
        val run = Run(
            tamper = tamperFlow(Side.Shower, 1) { items -> items[0] = CborBytes(private.made.genesis.bytes) },
        ).go()
        assertEquals(PairingFailure.PrivateAccount, run.failure(Side.Reader))
        assertTrue(run.sent.getValue(Side.Reader).none { isFlow(it, 2) })
    }

    @Test
    fun `only an active device of the host shows a code`() {
        assertNull(InviteShower.refusal(primitives, fixture.held, statementsOf(), hKey))
        val guest = fixture.guest("Other")
        val device = fixture.device(guest)
        val held = fixture.held.copy(person = guest.id, device = device.id)
        val refusal = InviteShower.refusal(primitives, held, statementsOf(), sessionKeyOf(device.id))
        assertEquals(PairingFailure.NotHost, refusal)
        val code = code(showerKey = sessionKeyOf(device.id))
        val handshake = PairingHandshake(hh, code.showerKey, gKey)
        val shower = InviteShower(primitives, code, handshake, random(), held, statementsOf(), "G")
        assertEquals(PairingFailure.NotHost, (shower.start().end as PairingEnd.Failed).failure)
    }

    // ------------------------------------------------------------------------ out of turn

    @Test
    fun `a code of another purpose ends it on either side`() {
        val code = code(purpose = PairingPurpose.AddDevice)
        assertEquals(PairingFailure.OtherPurpose, (shower(code).start().end as PairingEnd.Failed).failure)
        assertEquals(PairingFailure.OtherPurpose, (reader(code).start().end as PairingEnd.Failed).failure)
    }

    @Test
    @Suppress("LongMethod", "CyclomaticComplexMethod") // One tampering for each message out of turn.
    fun `each message out of turn, twice, of another number or of flow 1 ends it`() {
        val renumber = { message: MessageBytes, number: Int ->
            write(PairingMessage.Flow(number.toULong(), checkNotNull(flowOf(message)).items))
        }
        val cases = listOf<Triple<String, (Side, MessageBytes) -> MessageBytes, Side>>(
            Triple(
                "message 3 in place of 1",
                { side, message -> if (side == Side.Shower && isFlow(message, 1)) renumber(message, 3) else message },
                Side.Reader,
            ),
            Triple(
                "message 4 in place of 2",
                { side, message -> if (side == Side.Reader && isFlow(message, 2)) renumber(message, 4) else message },
                Side.Shower,
            ),
            Triple(
                "message 1 twice, in place of the statements",
                { side, message ->
                    if (side == Side.Shower && message.type == PairingTypes.STATEMENTS) {
                        write(PairingMessage.Flow(1uL, listOf(CborBytes(fixture.made.genesis.bytes))))
                    } else {
                        message
                    }
                },
                Side.Reader,
            ),
            Triple(
                "statements before message 1",
                { side, message ->
                    if (side == Side.Shower && isFlow(message, 1)) {
                        write(PairingMessage.Statements(listOf(PublicBytes(fixture.made.genesis.bytes))))
                    } else {
                        message
                    }
                },
                Side.Reader,
            ),
            Triple(
                "message 2 twice, in place of 4",
                { side, message -> if (side == Side.Reader && isFlow(message, 4)) renumber(message, 2) else message },
                Side.Shower,
            ),
            run {
                // The good message 2 the reader sent, sent again in place of message 4.
                var second: MessageBytes? = null
                Triple(
                    "the same good message 2 twice",
                    { side: Side, message: MessageBytes ->
                        when {
                            side == Side.Reader && isFlow(message, 2) -> message.also { second = it }
                            side == Side.Reader && isFlow(message, 4) -> checkNotNull(second)
                            else -> message
                        }
                    },
                    Side.Shower,
                )
            },
            Triple(
                "boxes in place of Confirm",
                { side, message ->
                    if (side == Side.Reader && message.type == PairingTypes.CONFIRM) {
                        write(PairingMessage.Boxes(listOf(PublicBytes(ByteArray(3)))))
                    } else {
                        message
                    }
                },
                Side.Shower,
            ),
            Triple(
                "a type that is not a pairing's",
                { side, message ->
                    if (side == Side.Reader && isFlow(message, 2)) MessageBytes(1, ByteArray(0)) else message
                },
                Side.Shower,
            ),
        )
        cases.forEach { (name, tamper, side) ->
            assertEquals(PairingFailure.OutOfTurn, Run(tamper = tamper).go().failure(side), name)
        }
        // Flow 1's messages, whose places are not flow 2's.
        val flowOne = listOf<Pair<(Side, MessageBytes) -> MessageBytes, Side>>(
            { side: Side, message: MessageBytes ->
                if (side == Side.Shower && isFlow(message, 1)) {
                    write(PairingMessage.Flow(1uL, listOf(CborUInt(2uL), CborList(emptyList()))))
                } else {
                    message
                }
            } to Side.Reader,
            tamperFlow(Side.Reader, 2) { items -> items.subList(2, items.size).clear() } to Side.Shower,
        )
        flowOne.forEach { (tamper, side) ->
            assertEquals(PairingFailure.Malformed, Run(tamper = tamper).go().failure(side))
        }
        // After the last message, each side gives Over and sends nothing.
        val done = Run().go()
        val late = done.reader.step(PairingInput.Arrived(write(PairingMessage.Flow(3uL, emptyList()))))
        assertEquals(PairingEnd.Over, late.end)
        assertTrue(late.send.isEmpty())
        // The host's device given its key out of turn signs nothing.
        val early = shower(code())
        early.start()
        val step = early.step(PairingInput.Signer(fixture.host.signer, fixture.held, statementsOf()))
        assertNull(step.store)
        assertTrue(step.send.isEmpty())
    }

    @Test
    fun `the host's device given another person's key ends it before signing`() {
        val guest = fixture.guest("Other")
        val run = Run(signer = guest.signer).go()
        assertEquals(PairingFailure.WrongPersonKeys, run.failure(Side.Shower))
        assertNull(run.stored)
    }

    /** The host's `settings` that raises the minimum to 2, signed by a writer that plays a later build; not taken. */
    private fun raise(): FinishedStatement {
        val later = StatementWriter(primitives, implemented = 2uL)
        return assertIs<Signed.Done<FinishedStatement>>(
            later.settings(fixture.held, 2uL, fixture.host.signer, fixture.genesis),
        ).value
    }

    @Test
    fun `a host's device below the minimum invites nobody - no code, and its side ends before Commit`() {
        assertNull(InviteShower.refusal(primitives, fixture.held, statementsOf(), hKey))
        fixture.hostTakes(raise())
        assertEquals(PairingFailure.BelowMinimum, InviteShower.refusal(primitives, fixture.held, statementsOf(), hKey))
        val start = shower(code()).start()
        assertEquals(PairingEnd.Failed(PairingFailure.BelowMinimum), start.end)
        assertTrue(start.send.isEmpty())
    }

    @Test
    fun `an invitee too old for the account ends before it signs - a genesis that waits`() {
        val run = Run(
            tamper = { side, message ->
                if (side == Side.Shower && isFlow(message, 1)) {
                    write(PairingMessage.Flow(InviteMessages.GENESIS, listOf(CborBytes(LATER))))
                } else {
                    message
                }
            },
        ).go()
        assertEquals(PairingFailure.BelowMinimum, run.failure(Side.Reader))
        // Not even the join signature of message 2.
        assertEquals(
            with(PairingTypes) { listOf(NONCE, CONFIRM) },
            run.sent.getValue(Side.Reader).map { it.type },
        )
    }

    @Test
    fun `an invitee too old for the account ends before it signs - statements that raise the minimum`() {
        val raised = raise()
        val run = Run(
            tamper = { side, message ->
                if (side == Side.Shower && message.type == PairingTypes.STATEMENTS) {
                    val read = PairingMessages.read(message) as PairingRead.Ok
                    val sent = assertIs<PairingMessage.Statements>(read.message)
                    write(PairingMessage.Statements(sent.statements + PublicBytes(raised.bytes)))
                } else {
                    message
                }
            },
        ).go()
        assertEquals(PairingFailure.BelowMinimum, run.failure(Side.Reader))
        // It sent message 2 and nothing after: no deviceAdd, no recovery box.
        assertTrue(run.sent.getValue(Side.Reader).none { isFlow(it, 4) })
        assertTrue(run.ends[Side.Shower] !is PairingEnd.Added)
    }

    private companion object {
        /** A statement that does not fit one Statements message. */
        const val MESSAGE_ABOVE_LIMIT = 1_048_576

        /** An object one byte larger than an object may be. */
        val OVER = ByteArray(OBJECT_LIMIT + 1)

        /** A statement of a later format. */
        val LATER = encodeCbor(
            CborList(listOf(CborBytes(encodeCbor(cborMap(1 to CborUInt(2uL)))), CborBytes(ByteArray(64)))),
        )
    }
}
