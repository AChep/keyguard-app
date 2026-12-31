package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.takeStatement
import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.CborItem
import com.artemchep.keyguard.feature.nativeaccount.codec.CborList
import com.artemchep.keyguard.feature.nativeaccount.codec.CborUInt
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.Labels
import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeCryptoAdapter
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSecrets
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Recovery
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.SigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementCommon
import com.artemchep.keyguard.feature.nativeaccount.codec.cborMap
import com.artemchep.keyguard.feature.nativeaccount.codec.devicePqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.codec.encodeCbor
import com.artemchep.keyguard.feature.nativeaccount.codec.ok
import com.artemchep.keyguard.feature.nativeaccount.codec.pqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.FinishedStatement
import com.artemchep.keyguard.feature.nativeaccount.write.HostCodec
import com.artemchep.keyguard.feature.nativeaccount.write.HostFixture
import com.artemchep.keyguard.feature.nativeaccount.write.Invitee
import com.artemchep.keyguard.feature.nativeaccount.write.Named
import com.artemchep.keyguard.feature.nativeaccount.write.PersonSigner
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.nativeaccount.write.Signed
import com.artemchep.keyguard.feature.nativeaccount.write.StatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.settings
import com.artemchep.keyguard.feature.nativeaccount.write.statementBasis
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Flow 3 of a pairing, between [RecoverShower] on a device of anyone in the account and
 * [RecoverReader] on a new device with a kit's code, with real keys through the native library,
 * every message cut into frames and joined. Then each way it must end early, each by itself, as
 * a peer that sends what an honest one would not makes it end.
 */
@Suppress("TooManyFunctions", "LargeClass") // One test for each way flow 3 ends, and the harness.
class RecoverFlowTest {
    private val crypto = NativeCryptoAdapter
    private val codec = HostCodec(crypto, crypto::signingKey)
    private val primitives = codec.primitives
    private val kit = RecoveryKit(primitives)

    private fun random(size: Int = 32) = crypto.randomBytes(size)

    private fun x25519Half(sessionKey: PublicBytes) = PublicBytes(sessionKey.toByteArray().copyOf(32))

    /** The host's account and its first device, which helps by default. */
    private val fixture = HostFixture(AccountType.Shareable, codec)
    private val acct = fixture.acct

    /** A person of the account, with the two secrets a recovery box holds and their kit's code. */
    private class Member(
        val id: Id,
        val seed: ByteArray,
        val sealing: ByteArray,
        val signer: PersonSigner,
        val kitCode: ByteArray,
    ) {
        val secrets: PersonSecrets get() = PersonSecrets(seed.copyOf(), sealing.copyOf())
    }

    private val host = Member(acct, codec.personSeed, codec.sealingSecret, fixture.host.signer, random())

    /** A guest the host adds, with a kit of their own; the host's first device takes the `personAdd`. */
    private fun guest(name: String = "Guest"): Member {
        val seed = random()
        val sealing = random()
        val kitCode = random()
        val signKey = PublicBytes(crypto.ed25519PublicKey(seed))
        val sealKey = SealingKeys.of(primitives, sealing).publicKey
        val invitee = Invitee(signKey, sealKey, kit.commitment(kitCode), pqSignKeyOf(primitives, seed))
        val added = assertIs<Signed.Done<Named>>(
            fixture.hosts.personAdd(fixture.held, invitee, name, fixture.host.signer, fixture.genesis),
        ).value
        fixture.hostTakes(added.statement)
        val signer = PersonSigner(crypto.personKey(primitives, seed), signKey, sealKey, pqSignKeyOf(primitives, seed))
        return Member(added.statement.statement.id, seed, sealing, signer, kitCode)
    }

    /** The statement that makes [this] member's person, as the device holds it. */
    private fun Member.maker() = codec.statements.read(checkNotNull(fixture.bytes[id])).ok()

    /** [member]'s recovery box, as the device that drew their code made it. */
    private fun boxOf(member: Member): ByteArray =
        kit.writeBox(acct, member.id, member.kitCode, member.secrets, member.signer.key)

    /**
     * A recovery box made by hand, with the account and person
     * [outside] in the clear and [binding] as the context under [code]'s box key, signed by
     * [key]: what a dishonest helper could hand.
     */
    @Suppress("LongParameterList") // Each part of a box that a test changes.
    private fun craftedBox(
        outside: Pair<Id, Id>,
        binding: Pair<Id, Id>,
        code: ByteArray,
        secrets: PersonSecrets,
        key: PersonSigningKey,
        /** More fields of what is sealed, as a later format would write them. */
        innerMore: List<Pair<Int, CborItem>> = emptyList(),
    ): ByteArray {
        val inner = encodeCbor(
            cborMap(
                3 to CborBytes(secrets.signingSeed),
                4 to CborBytes(secrets.sealingSecret),
                *innerMore.toTypedArray(),
            ),
        )
        val context = binding.first.toByteArray() + binding.second.toByteArray()
        val sealed = primitives.box(kit.boxKey(code), Labels.KIT_BOX, context, inner)
        val body = encodeCbor(
            cborMap(
                1 to CborUInt(1uL),
                2 to CborBytes(outside.first.toByteArray()),
                3 to CborBytes(outside.second.toByteArray()),
                4 to CborBytes(sealed),
            ),
        )
        val signature = primitives.signPerson(key, Labels.SIG_KIT_BOX, body)
        return encodeCbor(CborList(listOf(CborBytes(body), CborBytes(signature))))
    }

    /** A helping device: what it holds, and the X25519 half of its `sessionKey`, the key it pairs with. */
    private class Helper(
        val holdings: Holdings,
        val key: PublicBytes,
    )

    private fun sessionKeyOf(device: Id) =
        x25519Half(assertIs<DeviceAddFields>(fixture.read(device).fields.kind).sessionKey)

    /** The host's first device, as it holds the account now. */
    private fun hostHelper() = Helper(fixture.holdings, sessionKeyOf(fixture.made.device))

    /** A new device of [member], added by the host's first device; it holds every statement that one holds. */
    private fun deviceOf(member: Member): Helper {
        val seed = random()
        val session = SealingKeys.of(primitives, random())
        val basis = statementBasis(fixture.held.copy(person = member.id))
        val half = checkNotNull(
            fixture.writer.deviceAddHalf(
                acct, basis.by, basis.n, basis.prev, PublicBytes(crypto.ed25519PublicKey(seed)), session.publicKey,
                devicePqSignKeyOf(primitives, seed), crypto.deviceKey(primitives, seed),
                minimum = 1uL,
            ),
        )
        val added = fixture.hostTakes(checkNotNull(fixture.writer.finishDeviceAdd(half, member.signer, minimum = 1uL)))
        val start = HostFixture.empty(acct, added.statement.id, AccountType.Shareable, member.id)
        val holdings = fixture.holdings.statements.keys.fold(start) { held, id -> fixture.takeBytes(held, id) }
        return Helper(holdings, x25519Half(session.publicKey))
    }

    private fun statementsOf(
        holdings: Holdings,
        of: HostFixture = fixture,
    ): List<ByteArray> {
        val ids = holdings.statements.keys.sortedBy { if (it == holdings.account.host) 0 else 1 }
        return ids.map { of.bytes.getValue(it) }
    }

    // N: the new device's keys, made before it pairs.
    private val nSeed = random()
    private val nSessionSecret = random()
    private val nSession = SealingKeys.of(primitives, nSessionSecret)
    private val nKey = x25519Half(nSession.publicKey)
    private val nDevice = JoiningDevice(
        PublicBytes(crypto.ed25519PublicKey(nSeed)),
        nSession,
        devicePqSignKeyOf(primitives, nSeed),
        crypto.deviceKey(primitives, nSeed),
        label = "New laptop",
        platform = "linux",
    )

    private val hh = PublicBytes(random())

    private fun code(
        showerKey: PublicBytes,
        purpose: PairingPurpose = PairingPurpose.Recover,
    ) = NativePairingCode(random(), showerKey, 1_794_816_000L, null, null, purpose)

    private fun shower(
        code: NativePairingCode,
        helper: Helper,
        of: HostFixture = fixture,
    ) = RecoverShower(
        primitives,
        code,
        PairingHandshake(hh, code.showerKey, nKey),
        random(),
        StatementsHeld.of(helper.holdings),
        statementsOf(helper.holdings, of),
    )

    private fun reader(
        code: NativePairingCode,
        typed: ByteArray,
    ) = RecoverReader(
        primitives,
        code,
        PairingHandshake(hh, nKey, code.showerKey),
        random(),
        nDevice,
        typed,
        crypto::signingKey,
    )

    /** The helper supplies [atSend] when asked, by default its own statements and [boxes]. */
    private inner class Run(
        val helper: Helper,
        val typed: ByteArray,
        val boxes: List<ByteArray>,
        val code: NativePairingCode = code(helper.key),
        val shower: RecoverShower = shower(code, helper),
        val reader: RecoverReader = reader(code, typed),
        val atSend: () -> PairingInput.Held = {
            PairingInput.Held(StatementsHeld.of(helper.holdings), statementsOf(helper.holdings), boxes)
        },
        val tamper: (Side, MessageBytes) -> MessageBytes = { _, message -> message },
    ) : PairingExchange(shower, reader) {
        /** Each step, as its `toString` prints it, and each input given. */
        val printed = mutableListOf<String>()
        val sent = mutableMapOf(Side.Shower to mutableListOf<MessageBytes>(), Side.Reader to mutableListOf())

        fun go(): Run = apply {
            exchange(
                deliver = { side, message -> tamper(side, message).also { sent.getValue(side) += it } },
                answer = { _, ask ->
                    when (ask) {
                        is PairingAsk.ShowDigits -> PairingInput.DigitsConfirmed
                        PairingAsk.HeldNow -> atSend()
                        PairingAsk.AppPassword -> error("Flow 3 never asks for the app password")
                        is PairingAsk.AcceptAccount -> error("Flow 3 never asks to accept the account")
                    }
                },
                onInput = { printed += it.toString() },
                onStep = { _, _, step -> printed += step.toString() },
            )
        }

        /** `true` if the reader sent its `deviceAdd`. */
        val readerSigned: Boolean get() = sent.getValue(Side.Reader).any { isFlow(it, 2) }
    }

    /** The host's `settings` that raises the minimum to 2, signed by a writer that plays a later build; not taken. */
    private fun raise(): FinishedStatement {
        val later = StatementWriter(primitives, implemented = 2uL)
        return assertIs<Signed.Done<FinishedStatement>>(
            later.settings(fixture.held, 2uL, fixture.host.signer, fixture.genesis),
        ).value
    }

    @Test
    fun `a helper below the minimum helps no kit - no code, and its side ends before Commit`() {
        val helper = hostHelper()
        assertNull(RecoverShower.refusal(primitives, fixture.held, statementsOf(helper.holdings), helper.key))
        fixture.hostTakes(raise())
        val raised = hostHelper()
        val statements = statementsOf(raised.holdings)
        assertEquals(
            PairingFailure.BelowMinimum,
            RecoverShower.refusal(primitives, fixture.held, statements, raised.key),
        )
        val start = shower(code(raised.key), raised).start()
        assertEquals(PairingEnd.Failed(PairingFailure.BelowMinimum), start.end)
        assertTrue(start.send.isEmpty())
    }

    @Test
    fun `a new device too old for the account ends before it signs, and recovers nothing`() {
        val member = guest()
        val boxes = listOf(boxOf(host), boxOf(member))
        val raised = raise()
        val run = Run(
            hostHelper(),
            member.kitCode.copyOf(),
            boxes,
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
        // No deviceAdd went: only Nonce and Confirm.
        assertEquals(with(PairingTypes) { listOf(NONCE, CONFIRM) }, run.sent.getValue(Side.Reader).map { it.type })
    }

    private fun write(message: PairingMessage) = PairingMessages.write(message)

    /** A tampering of the new device's message 2 that puts [deviceAdd] in its place. */
    private fun replaceDeviceAdd(deviceAdd: ByteArray): (Side, MessageBytes) -> MessageBytes = { side, message ->
        if (side == Side.Reader && isFlow(message, 2)) {
            write(PairingMessage.Flow(2uL, listOf(CborBytes(deviceAdd))))
        } else {
            message
        }
    }

    /**
     * A `deviceAdd` for [member] with N's device key and [sessionKey], signed by the device and by
     * [member]'s key, with the `n` and `prev` of a statement of theirs by the host's first device.
     */
    private fun deviceAddOf(
        member: Member,
        sessionKey: PublicBytes = nSession.publicKey,
    ): FinishedStatement {
        val basis = statementBasis(fixture.held.copy(person = member.id))
        val half = checkNotNull(
            fixture.writer.deviceAddHalf(
                acct, basis.by, basis.n, basis.prev, nDevice.signKey, sessionKey, nDevice.pqSignKey, nDevice.key,
                minimum = 1uL,
            ),
        )
        return checkNotNull(fixture.writer.finishDeviceAdd(half, member.signer, minimum = 1uL))
    }

    /**
     * Drives [reader] as a scripted helper would: Commit and Reveal of its own nonce, the reader's
     * person confirms, then [messages] in order. The last step.
     */
    private fun scripted(
        reader: RecoverReader,
        messages: List<PairingMessage>,
    ): PairingStep {
        reader.start()
        val nonce = random()
        reader.step(PairingInput.Arrived(write(PairingMessage.Commit(Handshakes(primitives).commitment(nonce)))))
        reader.step(PairingInput.Arrived(write(PairingMessage.Reveal(PublicBytes(nonce)))))
        var step = reader.step(PairingInput.DigitsConfirmed)
        messages.forEach { step = reader.step(PairingInput.Arrived(write(it))) }
        return step
    }

    /** What an honest helper sends of [statements] and [boxes], then `[1]`. */
    private fun messageOne(
        statements: List<ByteArray>,
        boxes: List<ByteArray>,
    ): List<PairingMessage> = PairingMessages.statements(statements.map(::PublicBytes)) +
        PairingMessages.boxes(boxes.map(::PublicBytes)) + PairingMessage.Flow(1uL, emptyList())

    // ------------------------------------------------------------------------ the whole flow

    /** The checks of a run that restored [member]: what each side ends with, and that it counts. */
    @Suppress("LongMethod") // What both sides end with, and how the rules judge it.
    private fun assertRestored(
        run: Run,
        member: Member,
        boxes: List<ByteArray>,
    ) {
        assertEquals(run.digits[Side.Shower], run.digits[Side.Reader])
        assertEquals(
            with(PairingTypes) { listOf(COMMIT, REVEAL, STATEMENTS, BOXES, FLOW) },
            run.sent.getValue(Side.Shower).map { it.type },
        )
        assertEquals(
            with(PairingTypes) { listOf(NONCE, CONFIRM, FLOW) },
            run.sent.getValue(Side.Reader).map { it.type },
        )
        val restored = assertIs<PairingEnd.Added>(run.ends[Side.Shower])
        val recovered = assertIs<PairingEnd.Recovered>(run.ends[Side.Reader])
        assertEquals(member.id, restored.person)
        assertEquals(member.id, recovered.person)
        assertEquals(acct, recovered.account)
        assertContentEquals(restored.deviceAdd.bytes, recovered.deviceAdd.bytes)
        assertEquals(statementsOf(run.helper.holdings).map(::PublicBytes), recovered.statements)
        assertEquals(boxes.map(::PublicBytes), recovered.boxes)
        assertContentEquals(member.seed, recovered.secrets.signingSeed)
        assertContentEquals(member.sealing, recovered.secrets.sealingSecret)
        // The code typed in is wiped at the end.
        assertTrue(run.typed.all { it == 0.toByte() }, "the kit's code is wiped")

        // The deviceAdd: by the person, of N's two keys, its label and platform, signed by both.
        val read = fixture.codec.statements.read(recovered.deviceAdd.bytes).ok()
        val fields = assertIs<DeviceAddFields>(read.fields.kind)
        assertEquals(member.id, read.by)
        assertEquals(nDevice.signKey, fields.signKey)
        assertEquals(nSession.publicKey, fields.sessionKey)
        assertEquals("New laptop" to "linux", fields.label to fields.platform)
        val statement = assertIs<DeviceAdd>(restored.deviceAdd.statement)
        assertEquals("New laptop" to "linux", statement.label to statement.platform)

        // The helper's rules take it, and the new device counts there.
        val taken = takeStatement(run.helper.holdings, restored.deviceAdd.statement)
        assertEquals(StatementAnswer.Take, taken.answer)
        assertTrue(AccountState.of(taken.holdings).isActiveDeviceOf(restored.deviceAdd.statement.id, member.id))

        // The new device, as the person, takes every statement it was handed and its own.
        val start = HostFixture.empty(acct, recovered.deviceAdd.statement.id, AccountType.Shareable, member.id)
        val held = recovered.statements.fold(start) { holdings, bytes ->
            val statement = fixture.codec.statements.read(bytes.toByteArray()).ok()
            takeStatement(holdings, fixture.finished(statement.id).statement).holdings
        }
        val own = takeStatement(held, recovered.deviceAdd.statement)
        assertEquals(StatementAnswer.Take, own.answer)
        assertTrue(AccountState.of(own.holdings).isActiveDeviceOf(recovered.deviceAdd.statement.id, member.id))

        // After the end, a step gives Over: nothing more to store or send.
        listOf(
            run.shower.step(PairingInput.Arrived(write(PairingMessage.Confirm))),
            run.reader.step(
                PairingInput.Arrived(write(PairingMessage.Confirm)),
            ),
        ).forEach { late ->
            assertEquals(PairingEnd.Over, late.end)
            assertTrue(late.send.isEmpty())
            assertNull(late.store)
        }
    }

    @Test
    fun `a guest's kit next to the host's device restores the guest`() {
        val member = guest()
        val other = guest("Other")
        val boxes = listOf(boxOf(host), boxOf(other), boxOf(member))
        val run = Run(hostHelper(), member.kitCode.copyOf(), boxes).go()
        assertRestored(run, member, boxes)
    }

    @Test
    fun `the host's kit next to a guest's device restores the host`() {
        val member = guest()
        val helper = deviceOf(member)
        val boxes = listOf(boxOf(member), boxOf(host))
        val run = Run(helper, host.kitCode.copyOf(), boxes).go()
        assertRestored(run, host, boxes)
    }

    @Test
    fun `a guest's kit next to another guest's device restores the guest`() {
        val member = guest()
        val other = guest("Other")
        val helper = deviceOf(other)
        val boxes = listOf(boxOf(host), boxOf(member), boxOf(other))
        val run = Run(helper, member.kitCode.copyOf(), boxes).go()
        assertRestored(run, member, boxes)
    }

    @Test
    fun `a box made by hand as the format lays it out restores, so the boxes below differ only where they say`() {
        val member = guest()
        val box = craftedBox(acct to member.id, acct to member.id, member.kitCode, member.secrets, member.signer.key)
        val run = Run(hostHelper(), member.kitCode.copyOf(), listOf(box)).go()
        assertIs<PairingEnd.Recovered>(run.ends[Side.Reader])
        assertIs<PairingEnd.Added>(run.ends[Side.Shower])
    }

    @Test
    fun `no step, input, end or failure prints a secret`() {
        val member = guest()
        val typed = member.kitCode.copyOf()
        val run = Run(hostHelper(), typed, listOf(boxOf(member))).go()
        val recovered = assertIs<PairingEnd.Recovered>(run.ends[Side.Reader])
        val digits = checkNotNull(run.digits[Side.Reader])
        val secrets = mapOf(
            "signing seed" to member.seed,
            "sealing secret" to member.sealing,
            "kit code" to member.kitCode,
            "box key" to kit.boxKey(member.kitCode),
            "kit's signing seed" to kit.signingSeed(member.kitCode),
            "device seed" to nSeed,
            "session secret" to nSessionSecret,
            "code's secret" to run.code.secret,
        )
        val printed = run.printed + recovered.toString() + run.ends.values.map { it.toString() } +
            PairingFailure.entries.map { PairingEnd.Failed(it).toString() }
        secrets.forEach { (name, secret) ->
            val forms = forms(secret)
            assertTrue(printed.none { line -> forms.any { it in line } }, "$name is printed")
        }
        assertTrue(printed.none { digits in it }, "the digits are printed")
        // What crossed the wire holds none of them either.
        val messages = run.sent.values.flatten().map { it.bytes }
        secrets.filterKeys { it != "code's secret" }.forEach { (name, secret) ->
            assertTrue(messages.none { contains(it, secret) }, "$name is in a message")
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun forms(secret: ByteArray): List<String> {
        val hex = secret.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        return listOf(hex, hex.uppercase(), Base64.encode(secret), secret.contentToString())
    }

    private fun contains(
        haystack: ByteArray,
        needle: ByteArray,
    ): Boolean = (0..haystack.size - needle.size).any { start ->
        needle.indices.all { haystack[start + it] == needle[it] }
    }

    // ------------------------------------------------------------------------ the code's purpose

    @Test
    fun `a code of this purpose is refused by the other flows, and theirs by this one, before anything is done`() {
        val helper = hostHelper()
        val recover = code(helper.key)
        // Flow 1's machines take no code of another purpose.
        assertFailsWith<IllegalArgumentException> {
            AddDeviceJoiner(primitives, recover, PairingHandshake(hh, nKey, recover.showerKey), random(), nDevice)
        }
        assertFailsWith<IllegalArgumentException> {
            AddDeviceMember(
                primitives,
                recover,
                PairingHandshake(hh, recover.showerKey, nKey),
                random(),
                statementsOf(helper.holdings),
                statementBasis(fixture.held),
            )
        }
        // Flow 2's end at their start, sending nothing.
        val seed = random()
        val person = JoiningPerson(seed, random(), random(), crypto.signingKey(seed))
        val inviteReader = InviteReader(
            primitives,
            recover,
            PairingHandshake(hh, nKey, recover.showerKey),
            random(),
            nDevice,
            person,
        )
        val inviteShower = InviteShower(
            primitives,
            recover,
            PairingHandshake(hh, recover.showerKey, nKey),
            random(),
            fixture.held,
            statementsOf(helper.holdings),
            "Guest",
        )
        listOf(inviteReader.start(), inviteShower.start()).forEach { step ->
            assertEquals(PairingEnd.Failed(PairingFailure.OtherPurpose), step.end)
            assertTrue(step.send.isEmpty())
        }
        // Flow 3's end at their start for the codes of flows 1 and 2.
        listOf(PairingPurpose.AddDevice, PairingPurpose.Invite).forEach { purpose ->
            val other = code(helper.key, purpose)
            val typed = random()
            listOf(reader(other, typed).start(), shower(other, helper).start()).forEach { step ->
                assertEquals(PairingEnd.Failed(PairingFailure.OtherPurpose), step.end, purpose.name)
                assertTrue(step.send.isEmpty())
            }
            assertTrue(typed.all { it == 0.toByte() }, "the kit's code is wiped")
        }
    }

    // ------------------------------------------------------------------------ P, before it shows a code

    @Test
    fun `the helper shows no code for a private account`() {
        val private = HostFixture(AccountType.Private, codec)
        val key = x25519Half(assertIs<DeviceAddFields>(private.read(private.made.device).fields.kind).sessionKey)
        val statements = statementsOf(private.holdings, private)
        assertEquals(PairingFailure.PrivateAccount, RecoverShower.refusal(primitives, private.held, statements, key))
        val started = shower(code(key), Helper(private.holdings, key), private).start()
        assertEquals(PairingEnd.Failed(PairingFailure.PrivateAccount), started.end)
        assertTrue(started.send.isEmpty())
    }

    @Test
    fun `the helper shows no code on a device that is not active, or with another device's key`() {
        val helper = hostHelper()
        val stranger = x25519Half(SealingKeys.of(primitives, random()).publicKey)
        val statements = statementsOf(helper.holdings)
        assertEquals(PairingFailure.WrongKey, RecoverShower.refusal(primitives, fixture.held, statements, stranger))
        assertEquals(PairingEnd.Failed(PairingFailure.WrongKey), shower(code(stranger), helper).start().end)
        assertNull(RecoverShower.refusal(primitives, fixture.held, statements, helper.key))

        val removal = fixture.writer.deviceRemove(fixture.held, fixture.made.device, false, fixture.host.signer)
        fixture.hostTakes(assertIs<Signed.Done<FinishedStatement>>(removal).value)
        val stopped = hostHelper()
        assertEquals(
            PairingFailure.NotADevice,
            RecoverShower.refusal(primitives, fixture.held, statementsOf(stopped.holdings), stopped.key),
        )
        assertEquals(PairingEnd.Failed(PairingFailure.NotADevice), shower(code(stopped.key), stopped).start().end)
    }

    @Test
    fun `the helper sends what it holds when both confirmed, and only that`() {
        val member = guest()
        val helper = hostHelper()
        // A collection made while the persons compared digits goes to the new device.
        val run = Run(
            helper,
            member.kitCode.copyOf(),
            listOf(boxOf(member)),
            atSend = {
                fixture.create()
                PairingInput.Held(fixture.held, statementsOf(fixture.holdings), listOf(boxOf(member)))
            },
        ).go()
        val recovered = assertIs<PairingEnd.Recovered>(run.ends[Side.Reader])
        assertEquals(statementsOf(fixture.holdings).map(::PublicBytes), recovered.statements)
        assertIs<PairingEnd.Added>(run.ends[Side.Shower])

        // Bytes that are not the holdings, or the holdings of another device, send nothing.
        val other = deviceOf(member)
        listOf(
            PairingInput.Held(fixture.held, statementsOf(fixture.holdings).dropLast(1), emptyList()),
            PairingInput.Held(StatementsHeld.of(other.holdings), statementsOf(other.holdings), emptyList()),
        ).forEach { held ->
            val changed = Run(hostHelper(), member.kitCode.copyOf(), emptyList(), atSend = { held }).go()
            assertEquals(PairingFailure.StateChanged, changed.failure(Side.Shower))
            assertTrue(changed.sent.getValue(Side.Shower).none { it.type == PairingTypes.STATEMENTS })
        }
        // The holdings of a second device of the host with this device's session key: only the
        // device's id tells them apart, and the helper sends nothing.
        val basis = statementBasis(fixture.held)
        val seed = random()
        val session = assertIs<DeviceAddFields>(fixture.read(fixture.made.device).fields.kind).sessionKey
        val half = checkNotNull(
            fixture.writer.deviceAddHalf(
                acct, basis.by, basis.n, basis.prev, PublicBytes(crypto.ed25519PublicKey(seed)), session,
                devicePqSignKeyOf(primitives, seed), crypto.deviceKey(primitives, seed),
                minimum = 1uL,
            ),
        )
        val finished = fixture.writer.finishDeviceAdd(half, fixture.host.signer, minimum = 1uL)
        val twin = fixture.hostTakes(checkNotNull(finished))
        val twinHeld = fixture.held.copy(device = twin.statement.id)
        val atTwin = Run(
            hostHelper(),
            member.kitCode.copyOf(),
            emptyList(),
            atSend = { PairingInput.Held(twinHeld, statementsOf(fixture.holdings), emptyList()) },
        ).go()
        assertEquals(PairingFailure.StateChanged, atTwin.failure(Side.Shower))
        assertTrue(atTwin.sent.getValue(Side.Shower).none { it.type == PairingTypes.STATEMENTS })
        // More boxes than a reader takes: too large, and nothing is sent.
        val many = List(PAIRING_STATEMENTS_COUNT_LIMIT + 1) { ByteArray(1) }
        val large = Run(hostHelper(), member.kitCode.copyOf(), many).go()
        assertEquals(PairingFailure.TooLarge, large.failure(Side.Shower))
        assertTrue(large.sent.getValue(Side.Shower).none { it.type == PairingTypes.STATEMENTS })
    }

    // ------------------------------------------------------------------------ N, on message 1

    /** A run of [member]'s kit next to the host's device with [boxes]; the new device must end with [failure]. */
    private fun assertReaderFails(
        failure: PairingFailure,
        run: Run,
    ) {
        assertEquals(failure, run.failure(Side.Reader))
        assertTrue(!run.readerSigned, "the new device signed nothing")
        assertTrue(run.typed.all { it == 0.toByte() }, "the kit's code is wiped")
        // The helper heard nothing more: it waits, and nothing of the person is stored.
        assertNull(run.ends[Side.Shower])
    }

    @Test
    fun `the new device counts the boxes apart from the statements, each kind up to the limits`() {
        val member = guest()
        val statements = statementsOf(hostHelper().holdings)
        val statementBytes = statements.sumOf { it.size }
        val box = boxOf(member)

        /** A run of [member]'s kit with [boxes], whose new device takes at most [bytes] and [count] of each kind. */
        fun limited(
            boxes: List<ByteArray>,
            bytes: Int,
            count: Int,
            helper: Helper = hostHelper(),
        ): Run {
            val code = code(helper.key)
            val typed = member.kitCode.copyOf()
            val reader = RecoverReader(
                primitives,
                code,
                PairingHandshake(hh, nKey, code.showerKey),
                random(),
                nDevice,
                typed,
                crypto::signingKey,
                statementsLimit = bytes,
                countLimit = count,
            )
            return Run(helper, typed, boxes, code = code, reader = reader).go()
        }

        // Each kind within the limits, both together past them: restored.
        val boxes = listOf(boxOf(host), box)
        val bytes = maxOf(statementBytes, boxes.sumOf { it.size })
        val count = maxOf(statements.size, boxes.size)
        assertTrue(statementBytes + boxes.sumOf { it.size } > bytes && statements.size + boxes.size > count)
        assertRestored(limited(boxes, bytes, count), member, boxes)
        // Boxes past the count, or past the bytes, the statements within both: too large, nothing signed.
        assertReaderFails(PairingFailure.TooLarge, limited(List(count + 1) { box }, PAIRING_STATEMENTS_LIMIT, count))
        val pastBytes = List(statementBytes / box.size + 1) { box }
        assertReaderFails(PairingFailure.TooLarge, limited(pastBytes, statementBytes, PAIRING_STATEMENTS_COUNT_LIMIT))

        // Another active helper with the same box and less statement history can still restore it.
        val shorter = deviceOf(guest("Helper"))
        val shortStatements = statementsOf(shorter.holdings)
        val shortBytes = shortStatements.sumOf { it.size }
        guest("Later")
        assertReaderFails(PairingFailure.TooLarge, limited(boxes, shortBytes, PAIRING_STATEMENTS_COUNT_LIMIT))
        assertReaderFails(PairingFailure.TooLarge, limited(boxes, PAIRING_STATEMENTS_LIMIT, shortStatements.size))
        assertRestored(limited(boxes, shortBytes, shortStatements.size, shorter), member, boxes)
    }

    @Test
    fun `a box whose inside holds a field this build does not know that is needed tells the build is too old`() {
        val member = guest()
        val box = craftedBox(
            acct to member.id,
            acct to member.id,
            member.kitCode,
            member.secrets,
            member.signer.key,
            innerMore = listOf(6 to CborUInt(1uL)),
        )
        assertEquals(Recovery.Waits, kit.recover(member.kitCode, kit.readBox(box).ok(), member.maker()))
        val run = Run(hostHelper(), member.kitCode.copyOf(), listOf(box)).go()
        assertReaderFails(PairingFailure.BelowMinimum, run)
        // An odd key it does not know is let through: that box restores.
        val odd = craftedBox(
            acct to member.id,
            acct to member.id,
            member.kitCode,
            member.secrets,
            member.signer.key,
            innerMore = listOf(7 to CborUInt(1uL)),
        )
        assertIs<Recovery.Recovered>(kit.recover(member.kitCode, kit.readBox(odd).ok(), member.maker()))
    }

    @Test
    fun `a box whose inside is malformed and holds an even key it does not know is malformed first`() {
        val member = guest()
        val broken = PersonSecrets(member.secrets.signingSeed.copyOf(16), member.secrets.sealingSecret)
        val box = craftedBox(
            acct to member.id,
            acct to member.id,
            member.kitCode,
            broken,
            member.signer.key,
            innerMore = listOf(6 to CborUInt(1uL)),
        )
        assertIs<Recovery.Refused>(kit.recover(member.kitCode, kit.readBox(box).ok(), member.maker()))
        val run = Run(hostHelper(), member.kitCode.copyOf(), listOf(box)).go()
        assertReaderFails(PairingFailure.NothingToRecover, run)
    }

    @Test
    fun `a box with an even key it does not know is refused, not waiting, where another check fails first`() {
        val member = guest()
        val other = guest("Other")
        val later = listOf(6 to CborUInt(1uL))
        // Bind the sealed secrets to another person or account.
        val otherPerson = craftedBox(
            acct to member.id,
            acct to other.id,
            member.kitCode,
            member.secrets,
            member.signer.key,
            later,
        )
        val otherAccount = craftedBox(
            acct to member.id,
            Id.of(random()) to member.id,
            member.kitCode,
            member.secrets,
            member.signer.key,
            later,
        )
        // Right context, wrong secrets.
        val otherSecrets = craftedBox(
            acct to member.id,
            acct to member.id,
            member.kitCode,
            other.secrets,
            member.signer.key,
            later,
        )
        listOf(otherPerson, otherAccount, otherSecrets).forEach { box ->
            assertIs<Recovery.Refused>(kit.recover(member.kitCode, kit.readBox(box).ok(), member.maker()))
            val run = Run(hostHelper(), member.kitCode.copyOf(), listOf(box)).go()
            assertReaderFails(PairingFailure.NothingToRecover, run)
        }
    }

    @Test
    fun `a box for another account restores nobody`() {
        val member = guest()
        val elsewhere = Id.of(random())
        val box = craftedBox(
            elsewhere to member.id,
            elsewhere to member.id,
            member.kitCode,
            member.secrets,
            member.signer.key,
        )
        val run = Run(hostHelper(), member.kitCode.copyOf(), listOf(boxOf(host), box)).go()
        assertReaderFails(PairingFailure.NothingToRecover, run)
    }

    @Test
    fun `a box sealed for another person restores nobody`() {
        val member = guest()
        val other = guest("Other")
        val box = craftedBox(acct to member.id, acct to other.id, member.kitCode, member.secrets, member.signer.key)
        val run = Run(hostHelper(), member.kitCode.copyOf(), listOf(box)).go()
        assertReaderFails(PairingFailure.NothingToRecover, run)
    }

    @Test
    fun `a box signed by another key restores nobody`() {
        val member = guest()
        val box = kit.writeBox(acct, member.id, member.kitCode, member.secrets, crypto.personKey(primitives, random()))
        val run = Run(hostHelper(), member.kitCode.copyOf(), listOf(box)).go()
        assertReaderFails(PairingFailure.NothingToRecover, run)
    }

    @Test
    fun `a box that opens and whose seed gives another signKey restores nobody`() {
        val member = guest()
        val box = kit.writeBox(
            acct,
            member.id,
            member.kitCode,
            PersonSecrets(random(), member.sealing.copyOf()),
            member.signer.key,
        )
        val run = Run(hostHelper(), member.kitCode.copyOf(), listOf(box)).go()
        assertReaderFails(PairingFailure.NothingToRecover, run)
    }

    @Test
    fun `a box that opens and whose sealing secret gives another sealKey restores nobody`() {
        val member = guest()
        val box = kit.writeBox(
            acct,
            member.id,
            member.kitCode,
            PersonSecrets(member.seed.copyOf(), random()),
            member.signer.key,
        )
        val run = Run(hostHelper(), member.kitCode.copyOf(), listOf(box)).go()
        assertReaderFails(PairingFailure.NothingToRecover, run)
    }

    @Test
    fun `a wrong code opens no box and restores nobody`() {
        val member = guest()
        val run = Run(hostHelper(), random(), listOf(boxOf(host), boxOf(member))).go()
        assertReaderFails(PairingFailure.NothingToRecover, run)
    }

    @Test
    fun `statements without the statement that makes the person restore nobody`() {
        val member = guest()
        val run = Run(
            hostHelper(),
            member.kitCode.copyOf(),
            listOf(boxOf(member)),
            tamper = { side, message ->
                val read = (PairingMessages.read(message) as? PairingRead.Ok)?.message
                if (side == Side.Shower && read is PairingMessage.Statements) {
                    val left = read.statements.filter {
                        Id.of(primitives.hash(Labels.ID_STATEMENT, it.toByteArray())) != member.id
                    }
                    write(PairingMessage.Statements(left))
                } else {
                    message
                }
            },
        ).go()
        assertReaderFails(PairingFailure.NothingToRecover, run)
    }

    @Test
    fun `a private account's genesis restores nobody`() {
        val private = HostFixture(AccountType.Private, codec)
        val key = x25519Half(assertIs<DeviceAddFields>(private.read(private.made.device).fields.kind).sessionKey)
        val typed = host.kitCode.copyOf()
        val box = kit.writeBox(private.acct, private.acct, host.kitCode, host.secrets, codec.person)
        val step = scripted(reader(code(key), typed), messageOne(statementsOf(private.holdings, private), listOf(box)))
        assertEquals(PairingEnd.Failed(PairingFailure.PrivateAccount), step.end)
        assertTrue(step.send.isEmpty())
        assertTrue(typed.all { it == 0.toByte() }, "the kit's code is wiped")
    }

    @Test
    fun `the first passing box chooses the person before checking whether they are active`() {
        val member = guest()
        val guestBox = boxOf(member)
        val hostBox = kit.writeBox(acct, host.id, member.kitCode, host.secrets, host.signer.key)
        fixture.remove(RemovalTarget.PersonRemove(member.id))

        val guestFirst = Run(hostHelper(), member.kitCode.copyOf(), listOf(guestBox, hostBox)).go()
        assertReaderFails(PairingFailure.PersonNotActive, guestFirst)

        val hostFirst = Run(hostHelper(), member.kitCode.copyOf(), listOf(hostBox, guestBox)).go()
        assertEquals(host.id, assertIs<PairingEnd.Added>(hostFirst.ends[Side.Shower]).person)
    }

    @Test
    fun `a removed person's box restores nobody`() {
        val member = guest()
        fixture.remove(RemovalTarget.PersonRemove(member.id))
        val run = Run(hostHelper(), member.kitCode.copyOf(), listOf(boxOf(host), boxOf(member))).go()
        assertReaderFails(PairingFailure.PersonNotActive, run)
    }

    @Test
    fun `a helper whose deviceAdd does not hold its handshake key is no device of the account`() {
        val member = guest()
        val helper = hostHelper()
        val stranger = x25519Half(SealingKeys.of(primitives, random()).publicKey)
        val typed = member.kitCode.copyOf()
        val one = messageOne(statementsOf(helper.holdings), listOf(boxOf(member)))
        val step = scripted(reader(code(stranger), typed), one)
        assertEquals(PairingEnd.Failed(PairingFailure.NotADevice), step.end)
        assertTrue(step.send.isEmpty())
        assertTrue(typed.all { it == 0.toByte() }, "the kit's code is wiped")
    }

    // ------------------------------------------------------------------------ P, on message 2

    /** A run whose new device's message 2 is replaced with [deviceAdd]; the helper must end with [failure]. */
    private fun assertHelperFails(
        failure: PairingFailure,
        member: Member,
        deviceAdd: ByteArray,
    ) {
        val boxes = listOf(boxOf(member))
        val run = Run(hostHelper(), member.kitCode.copyOf(), boxes, tamper = replaceDeviceAdd(deviceAdd)).go()
        assertEquals(failure, run.failure(Side.Shower))
        val again = run.shower.step(PairingInput.Arrived(write(PairingMessage.Confirm)))
        assertEquals(PairingEnd.Failed(failure), again.end)
        assertNull(again.store)
        assertTrue(again.send.isEmpty())
    }

    @Test
    fun `a deviceAdd whose session key is not the new device's handshake key is refused`() {
        val member = guest()
        val other = SealingKeys.of(primitives, random()).publicKey
        assertHelperFails(PairingFailure.WrongKey, member, deviceAddOf(member, other).bytes)
    }

    @Test
    fun `a deviceAdd without the person's signature is refused`() {
        val member = guest()
        val bytes = deviceAddOf(member).bytes.copyOf()
        // The person's signature is the last 64 bytes; another in its place is no signature of theirs.
        bytes[bytes.size - 1] = (bytes[bytes.size - 1] + 1).toByte()
        assertHelperFails(PairingFailure.BadSignature, member, bytes)
    }

    @Test
    fun `a deviceAdd without the device's signature is refused, though the person signed it`() {
        val member = guest()
        val basis = statementBasis(fixture.held.copy(person = member.id))
        val body = fixture.codec.statements.deviceAddBody(
            StatementCommon(acct, member.id, basis.n, basis.prev),
            DeviceAddFields(nDevice.signKey, nSession.publicKey, nDevice.pqSignKey),
        )
        val notTheDevice = fixture.codec.statements.signDeviceAdd(body, crypto.deviceKey(primitives, random()))
        val bytes = fixture.codec.statements.finishDeviceAdd(body, notTheDevice, member.signer.key)
        assertHelperFails(PairingFailure.BadSignature, member, bytes)
    }

    @Test
    fun `a deviceAdd of another account is refused, though by the person and signed by both`() {
        val member = guest()
        val basis = statementBasis(fixture.held.copy(person = member.id))
        val body = fixture.codec.statements.deviceAddBody(
            StatementCommon(Id.of(random()), member.id, basis.n, basis.prev),
            DeviceAddFields(nDevice.signKey, nSession.publicKey, nDevice.pqSignKey),
        )
        val deviceSignature = fixture.codec.statements.signDeviceAdd(body, nDevice.key)
        val bytes = fixture.codec.statements.finishDeviceAdd(body, deviceSignature, member.signer.key)
        assertHelperFails(PairingFailure.NotAsGiven, member, bytes)
    }

    @Test
    fun `a deviceAdd by a person the helper's statements do not make active is refused`() {
        val removed = guest("Removed")
        fixture.remove(RemovalTarget.PersonRemove(removed.id))
        val member = guest()
        assertHelperFails(PairingFailure.PersonNotActive, member, deviceAddOf(removed).bytes)
    }

    @Test
    fun `a deviceAdd the helper holds already is not taken again`() {
        val member = guest()
        val first = Run(hostHelper(), member.kitCode.copyOf(), listOf(boxOf(member))).go()
        val restored = assertIs<PairingEnd.Added>(first.ends[Side.Shower])
        fixture.hostTakes(restored.deviceAdd)
        assertHelperFails(PairingFailure.NotTaken, member, restored.deviceAdd.bytes)
    }

    // ------------------------------------------------------------------------ order and the end

    @Test
    fun `a message out of order, or of another number, ends either side`() {
        val member = guest()
        // A Flow message before the digits, on the new device.
        val early = Run(
            hostHelper(),
            member.kitCode.copyOf(),
            listOf(boxOf(member)),
            tamper = { side, message ->
                if (side == Side.Shower && message.type == PairingTypes.COMMIT) {
                    write(PairingMessage.Flow(1uL, emptyList()))
                } else {
                    message
                }
            },
        ).go()
        assertEquals(PairingFailure.OutOfTurn, early.failure(Side.Reader))
        // A message 2 of another number, on the helper.
        val numbered = Run(
            hostHelper(),
            member.kitCode.copyOf(),
            listOf(boxOf(member)),
            tamper = { side, message ->
                if (side == Side.Reader && isFlow(message, 2)) write(PairingMessage.Flow(3uL, emptyList())) else message
            },
        ).go()
        assertEquals(PairingFailure.OutOfTurn, numbered.failure(Side.Shower))
        // Statements after Boxes, on the new device.
        val helper = hostHelper()
        val statements = PairingMessages.statements(statementsOf(helper.holdings).map(::PublicBytes))
        val boxes = PairingMessages.boxes(listOf(PublicBytes(boxOf(member))))
        val typed = member.kitCode.copyOf()
        val step = scripted(reader(code(helper.key), typed), boxes + statements)
        assertEquals(PairingEnd.Failed(PairingFailure.OutOfTurn), step.end)
        assertTrue(typed.all { it == 0.toByte() }, "the kit's code is wiped")
        // A message 2 before the helper sent message 1.
        val shower = shower(code(helper.key), helper)
        shower.start()
        val out = shower.step(PairingInput.Arrived(write(PairingMessage.Flow(2uL, listOf(CborBytes(ByteArray(1)))))))
        assertEquals(PairingEnd.Failed(PairingFailure.OutOfTurn), out.end)
    }

    @Test
    fun `after its end a message that arrives again carries nothing to store or send`() {
        val member = guest()
        val run = Run(hostHelper(), member.kitCode.copyOf(), listOf(boxOf(member))).go()
        assertIs<PairingEnd.Added>(run.ends[Side.Shower])
        assertIs<PairingEnd.Recovered>(run.ends[Side.Reader])
        val second = run.sent.getValue(Side.Reader).single { isFlow(it, 2) }
        val late = run.shower.step(PairingInput.Arrived(second))
        assertEquals(PairingEnd.Over, late.end)
        assertTrue(late.send.isEmpty())
        run.sent.getValue(Side.Shower).forEach { message ->
            val again = run.reader.step(PairingInput.Arrived(message))
            assertEquals(PairingEnd.Over, again.end)
            assertTrue(again.send.isEmpty())
        }
        // A failed end is given again: it holds nothing to store.
        val failed = Run(hostHelper(), random(), listOf(boxOf(member))).go()
        val again = failed.reader.step(PairingInput.Arrived(write(PairingMessage.Flow(1uL, emptyList()))))
        assertEquals(PairingEnd.Failed(PairingFailure.NothingToRecover), again.end)
        assertTrue(again.send.isEmpty())
    }

    @Test
    fun `the box opened by the code is the one the kit made, and the module reads it as the format says`() {
        // A guard on the fixture: the box this test file makes recovers by the codec's own checks.
        val member = guest()
        val box = kit.readBox(boxOf(member)).ok()
        val maker = fixture.read(member.id)
        val recovered = assertIs<Recovery.Recovered>(kit.recover(member.kitCode, box, maker)).secrets
        assertContentEquals(member.seed, recovered.signingSeed)
    }
}
