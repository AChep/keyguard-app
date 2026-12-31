package com.artemchep.keyguard.provider.nativeaccount.history

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.FrameJoiner
import com.artemchep.keyguard.feature.nativeaccount.codec.FrameWriter
import com.artemchep.keyguard.feature.nativeaccount.codec.Joined
import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.give.takeStatements
import com.artemchep.keyguard.feature.nativeaccount.pair.AddDeviceJoiner
import com.artemchep.keyguard.feature.nativeaccount.pair.AddDeviceMember
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingAsk
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingEnd
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingHandshake
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingHistory
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingInput
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingStep
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingTypes
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.transport.ClosableKeyguardRelayConnector
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardIceServers
import com.artemchep.keyguard.provider.keyguard.transport.RelayDialer
import com.artemchep.keyguard.provider.keyguard.transport.RelayWire
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.link.NativeLinkConnection
import com.artemchep.keyguard.provider.nativeaccount.link.NativeLinkNetwork
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativePairingTimings
import com.artemchep.keyguard.provider.nativeaccount.pairing.PASSWORD_A
import com.artemchep.keyguard.provider.nativeaccount.pairing.PASSWORD_B
import com.artemchep.keyguard.provider.nativeaccount.pairing.ReadingVault
import com.artemchep.keyguard.provider.nativeaccount.pairing.ScriptedPassword
import com.artemchep.keyguard.provider.nativeaccount.pairing.awaitCode
import com.artemchep.keyguard.provider.nativeaccount.pairing.person
import com.artemchep.keyguard.provider.nativeaccount.pairing.testPairings
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.within
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeShowerInputs
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.testEnrolment
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.transport.TestRelayWire
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import io.ktor.websocket.Frame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * TEST ONLY: one side's share of a pairing, step by step: the time and the bytes allocated in
 * its steps, the bytes of the frames it wrote, and the most live heap during one of its steps or
 * right after it ([NativeHistoryMeter.measure]), above the heap before the pairing: that heap
 * holds both sides and the frames that wait, at that moment.
 */
internal class PairingSide(val name: String) {
    var time: Duration = Duration.ZERO
    var allocated = 0L
    var sent = 0L
    var peakLive = 0L
    var steps = 0
}

/**
 * TEST ONLY: flow 1 measured: each side's steps of the module's state machines ([shower],
 * [reader]), and around them what each app does: the showing device's inputs read under its
 * lock and the new `deviceAdd` taken ([showerApp]), the new device's install with relay storage
 * off ([install]) and on ([installRelayOn]), each null where not run. [timeline] tells each step.
 */
internal class PairingMeasure(
    val shower: PairingSide,
    val reader: PairingSide,
    val showerApp: PairingSide,
    val install: Installed?,
    val installRelayOn: Installed?,
    val timeline: List<String>,
    val takeAlone: TakenAlone? = null,
)

/**
 * TEST ONLY: one install of the new device ([measured]): the rows it wrote for the mailbox
 * ([outboxRows]), its reads of one device's `nativePeer` row ([peerReads]), and its reads of the
 * persons of many at once ([personChunkReads]).
 */
internal class Installed(
    val measured: Measured<Unit>,
    val outboxRows: Long,
    val peerReads: Long,
    val personChunkReads: Long,
)

/** TEST ONLY: a wrapping that is not made, so that no Argon2id runs. */
private val UNWRAPPED = NativeAccountToken.WrappedSecret(salt = "", memoryKib = 0, passes = 0, lanes = 0, wrapped = "")

/**
 * TEST ONLY: flow 1 between [shower] and a new device, both sides' state machines run in memory
 * on this thread, as `pairDevice` runs them, every message cut into frames and joined: the
 * showing device's app reads its inputs and takes the new `deviceAdd`; the new device's, where
 * [install], installs the account on an encrypted database in [work], with relay storage off.
 * Both sides go past
 * the format's limit of 16 MiB and 16,384 statements (`PAIRING_STATEMENTS_LIMIT`): it is the
 * pairing of an account that does not fit it yet, as the plan's streamed pairing would carry it.
 */
@Suppress("LongMethod", "CyclomaticComplexMethod") // Both sides, step by step, and both apps around them.
internal fun measureAddDevicePairing(
    shower: SyncDevice,
    work: File,
    install: Boolean,
): PairingMeasure {
    val crypto = testNativeCrypto
    val primitives = testEnrolment.primitives
    val sides = listOf(PairingSide("shower"), PairingSide("reader"))
    val app = PairingSide("shower app")
    val timeline = mutableListOf<String>()
    val base = NativeHistoryMeter.usedAfterGc()

    fun <T> step(
        side: PairingSide,
        label: String,
        block: () -> T,
    ): T {
        // Each step's own base is the heap before it: the pairing's is taken off again.
        val before = NativeHistoryMeter.usedAfterGc() - base
        val measured = NativeHistoryMeter.measure(retain = true, block = block)
        val during = (measured.peakLive ?: 0L) + before
        val after = checkNotNull(measured.retained) + before
        side.time += measured.time
        side.allocated += measured.allocated
        side.peakLive = maxOf(side.peakLive, during, after)
        side.steps++
        timeline += "${side.name}: $label, ${measured.time.pretty()}, ${measured.allocated.bytes()} allocated, " +
            "${during.bytes()} live at most during, ${after.bytes()} after"
        return measured.value
    }

    val keys = testEnrolment.newDeviceKeys("Benchmark", "linux")
    // In a transaction, on the vault's snapshot, as the app reads them (`NativeMemberPairing.prepare`).
    val inputs = step(app, "inputs under the lock") {
        checkNotNull(
            shower.locked { database ->
                database.transactionWithResult<NativeShowerInputs?> {
                    testEnrolment.showerInputs(database, shower.accountId, shower.snapshots.within(this))
                }
            },
        )
    }
    val code = NativePairingCode(
        crypto.randomBytes(KEY_SIZE),
        inputs.handshakeKey,
        CODE_EXPIRY,
        null,
        null,
        PairingPurpose.AddDevice,
    )
    val hh = PublicBytes(crypto.randomBytes(KEY_SIZE))
    val showerSide = step(sides[0], "made of the statements") {
        AddDeviceMember(
            primitives,
            code,
            PairingHandshake(hh, inputs.handshakeKey, keys.handshakeKey),
            crypto.randomBytes(KEY_SIZE),
            inputs.statements,
            inputs.basis,
            statementsLimit = Int.MAX_VALUE,
            countLimit = Int.MAX_VALUE,
        )
    }
    val readerSide = AddDeviceJoiner(
        primitives,
        code,
        PairingHandshake(hh, keys.handshakeKey, inputs.handshakeKey),
        crypto.randomBytes(KEY_SIZE),
        keys.joining,
        statementsLimit = Int.MAX_VALUE,
        countLimit = Int.MAX_VALUE,
    )
    val writers = listOf(FrameWriter(), FrameWriter())
    val joiners = listOf(FrameJoiner(), FrameJoiner())
    val queue = ArrayDeque<Pair<Int, PairingInput>>()
    val ends = arrayOfNulls<PairingEnd>(2)

    fun handle(
        side: Int,
        out: PairingStep,
    ) {
        out.send.forEach { message ->
            writers[side].frames(message).forEach { frame ->
                sides[side].sent += frame.size
                when (val joined = joiners[1 - side].accept(frame)) {
                    is Joined.Message -> joined.messages.forEach { queue += (1 - side) to PairingInput.Arrived(it) }
                    Joined.More -> Unit
                    is Joined.Refused -> error("The frames broke: ${joined.reason}")
                }
            }
        }
        when (out.ask) {
            is PairingAsk.ShowDigits -> queue += side to PairingInput.DigitsConfirmed
            PairingAsk.AppPassword -> queue += side to shower.personKeys()
            PairingAsk.HeldNow -> error("Flow 1 never asks for the holdings")
            is PairingAsk.AcceptAccount -> error("A device that read the code never asks to accept the account")
            null -> Unit
        }
        out.end?.let { ends[side] = it }
    }

    step(sides[0], "start") { handle(0, showerSide.start()) }
    step(sides[1], "start") { handle(1, readerSide.start()) }
    var count = 0
    while (queue.isNotEmpty() && count++ < PAIRING_STEPS) {
        val (side, input) = queue.removeAt(0)
        val label = input::class.simpleName.orEmpty()
        step(sides[side], label) {
            handle(side, if (side == 0) showerSide.step(input) else readerSide.step(input))
        }
        if (input is PairingInput.PersonKeys) {
            input.signingSeed.fill(0)
            input.sealingSecret.fill(0)
        }
    }
    val added = ends[0] as? PairingEnd.Added ?: error("The showing device ended with ${ends[0]}.")
    val joined = ends[1] as? PairingEnd.Joined ?: error("The new device ended with ${ends[1]}.")
    step(app, "the new deviceAdd taken") {
        shower.locked { database ->
            database.transactionWithResult {
                testEnrolment.takeAdded(database, shower.accountId, added, shower.now, shower.snapshots.within(this))
            }
        }
    }
    shower.sessions.changed(shower.accountId)
    // Relay storage off, as on every device of the benchmark; then on, as the app has it by
    // default: the store writes for the mailbox what the install takes (`NativeAccountStore.toLeave`).
    val installed = if (install) installPaired(work, "paired", joined, keys, shower, relayStorage = false) else null
    val installedOn = if (install) installPaired(work, "paired-on", joined, keys, shower, relayStorage = true) else null
    val takeAlone = if (install) takeStatementsAlone(work, joined, keys) else null
    keys.close()
    return PairingMeasure(sides[0], sides[1], app, installed, installedOn, timeline, takeAlone)
}

/**
 * TEST ONLY: the new device's reader of flow 1 alone, as the app's wire hands it the messages:
 * one whole message at a time (`NativePairingEvents`), each of its steps measured on its own
 * ([NativeHistoryMeter.measure]). The heap of the showing side, and of the messages that still
 * wait to be taken, is taken off; the message a step takes is counted with the reader.
 *
 * @property retained the most heap the reader held after one of its steps, after full collections.
 * @property beforeFirst the same, right after the last Statements message: every statement taken,
 * none checked yet as an account's.
 * @property afterFirst the same, right after message 1: the statements checked as an account's,
 * while the showing device asks its person for the app password.
 * @property peakLive the most heap in use during one of its steps, as sampled.
 */
internal class ReaderAlone(
    val retained: Long,
    val beforeFirst: Long,
    val afterFirst: Long,
    val peakLive: Long,
    val time: Duration,
    val allocated: Long,
    val messages: Int,
    val end: PairingEnd?,
)

/** TEST ONLY: flow 1 from [shower] to a new device, its reader measured alone: see [ReaderAlone]. */
@Suppress("LongMethod", "CyclomaticComplexMethod") // Both sides driven, the reader's steps measured.
internal fun measureReaderAlone(shower: SyncDevice): ReaderAlone {
    val crypto = testNativeCrypto
    val primitives = testEnrolment.primitives
    val keys = testEnrolment.newDeviceKeys("Benchmark", "linux")
    val inputs = checkNotNull(
        shower.locked { database ->
            database.transactionWithResult<NativeShowerInputs?> {
                testEnrolment.showerInputs(database, shower.accountId, shower.snapshots.within(this))
            }
        },
    )
    val code = NativePairingCode(
        crypto.randomBytes(KEY_SIZE),
        inputs.handshakeKey,
        CODE_EXPIRY,
        null,
        null,
        PairingPurpose.AddDevice,
    )
    val hh = PublicBytes(crypto.randomBytes(KEY_SIZE))
    val showing = AddDeviceMember(
        primitives,
        code,
        PairingHandshake(hh, inputs.handshakeKey, keys.handshakeKey),
        crypto.randomBytes(KEY_SIZE),
        inputs.statements,
        inputs.basis,
    )
    val reader = AddDeviceJoiner(
        primitives,
        code,
        PairingHandshake(hh, keys.handshakeKey, inputs.handshakeKey),
        crypto.randomBytes(KEY_SIZE),
        keys.joining,
    )
    // What the showing side sent and the reader has not taken: the showing side's, as the stream's.
    val waiting = ArrayDeque<MessageBytes>()
    var end: PairingEnd? = null
    var retained = 0L
    var beforeFirst = 0L
    var afterFirst: Long? = null
    var peakLive = 0L
    var time = Duration.ZERO
    var allocated = 0L
    var messages = 0
    // The showing side, its statements and its messages: every measure below is above it.
    val base = NativeHistoryMeter.usedAfterGc()

    fun fromShower(step: PairingStep) {
        waiting += step.send
        when (step.ask) {
            is PairingAsk.ShowDigits -> fromShower(showing.step(PairingInput.DigitsConfirmed))

            PairingAsk.AppPassword -> {
                val given = shower.personKeys()
                fromShower(showing.step(given))
                given.signingSeed.fill(0)
                given.sealingSecret.fill(0)
            }

            is PairingAsk.AcceptAccount, PairingAsk.HeldNow, null -> Unit
        }
    }

    fun measured(input: PairingInput): PairingStep {
        val queued = waiting.sumOf { it.bytes.size.toLong() }
        val before = NativeHistoryMeter.usedAfterGc() - base - queued
        val measure = NativeHistoryMeter.measure(retain = true) { reader.step(input) }
        val after = checkNotNull(measure.retained) + before
        retained = maxOf(retained, after)
        peakLive = maxOf(peakLive, (measure.peakLive ?: 0L) + before, after)
        time += measure.time
        allocated += measure.allocated
        val arrived = (input as? PairingInput.Arrived)?.message
        if (arrived?.type == PairingTypes.STATEMENTS) beforeFirst = after
        // Flow 1's first Flow message is message 1.
        if (arrived?.type == PairingTypes.FLOW && afterFirst == null) afterFirst = after
        if (arrived != null) messages++
        return measure.value
    }

    fun fromReader(step: PairingStep) {
        step.end?.let { end = it }
        val replies = step.send
        if (step.ask is PairingAsk.ShowDigits) fromReader(measured(PairingInput.DigitsConfirmed))
        replies.forEach { fromShower(showing.step(PairingInput.Arrived(it))) }
    }

    fromShower(showing.start())
    fromReader(reader.start())
    while (end == null && waiting.isNotEmpty()) {
        fromReader(measured(PairingInput.Arrived(waiting.removeFirst())))
    }
    (end as? PairingEnd.Joined)?.secrets?.let { secrets ->
        secrets.signingSeed.fill(0)
        secrets.sealingSecret.fill(0)
    }
    keys.close()
    return ReaderAlone(retained, beforeFirst, afterFirst ?: 0L, peakLive, time, allocated, messages, end)
}

/**
 * TEST ONLY: the new device of [joined] installs the account on an encrypted database of its
 * own in [work], with its [relayStorage]: the install alone is measured, the database made
 * before it.
 */
@Suppress("LongParameterList") // Where, what, whose keys, from whom, and how.
private fun installPaired(
    work: File,
    name: String,
    joined: PairingEnd.Joined,
    keys: com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceKeys,
    shower: SyncDevice,
    relayStorage: Boolean,
): Installed {
    val driver = CountingDriver(encryptedHistoryDriver(File(work, "$name.sqlite")))
    Database.Schema.create(driver)
    val database = createUploadTestDatabase(driver)
    val token = testEnrolment.token(joined, keys) { _, _ -> UNWRAPPED }.copy(relayStorage = relayStorage)
    val measured = NativeHistoryMeter.measure(retain = false) {
        database.transaction { testEnrolment.install(database, token, joined, shower.now) }
    }
    val rows = database.nativeOutboxQueries.countByAccountId(token.id).executeAsOne()
    driver.close()
    return Installed(measured, rows, driver.peerReads.get(), driver.personChunkReads.get())
}

/**
 * TEST ONLY: the new device's `takeStatements` alone, see [takeStatementsAlone].
 *
 * @property install the install's call; its value is the number of statements answered.
 * @property nothing [NOTHING_CALLS] calls that offer nothing, on the [held] statements the
 * install took: what a call costs before it takes anything, its check of what is held included.
 */
internal class TakenAlone(
    val install: Measured<Int>,
    val nothing: Measured<Unit>,
    val held: Int,
)

/**
 * TEST ONLY: the new device's `takeStatements` of [joined] alone, as its install runs it
 * (`NativeDeviceEnrolment.installStatements`): the same statements, typed the same way first,
 * taken into a store of its own with nothing in it, in a transaction. Only the call is measured,
 * inside the transaction. Then calls that offer nothing, on what it took.
 */
private fun takeStatementsAlone(
    work: File,
    joined: PairingEnd.Joined,
    keys: com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceKeys,
): TakenAlone {
    val file = File(work, "take-alone.sqlite")
    val driver = encryptedHistoryDriver(file)
    try {
        Database.Schema.create(driver)
        val database = createUploadTestDatabase(driver)
        val token = testEnrolment.token(joined, keys) { _, _ -> UNWRAPPED }
        database.accountQueries.insert(accountId = token.id, data = token)
        database.nativeAccountStateQueries.insert(accountId = token.id, rowsModel = 0L)
        val store = NativeAccountStore(database, token, testEnrolment.primitives)
        val codec = Statements(testEnrolment.primitives)
        val readOf = { bytes: ByteArray -> (codec.read(bytes) as? Read.Ok)?.value }
        val reads = joined.statements.mapNotNull { readOf(it.toByteArray()) } +
            listOfNotNull(readOf(joined.deviceAdd.bytes))
        val history = joined.statements as? PairingHistory
        val typed = reads.distinctBy { it.id }.map { read ->
            history?.checked(store.account.host, read.id)?.let(read::toStatement)
                ?: checkNotNull(store.typedStatement(read, reads)).first
        }
        val install = database.transactionWithResult {
            NativeHistoryMeter.measure(retain = false) { takeStatements(store, typed) }
        }
        val held = install.value.statements
        val holding = object : GiveQuestions by store {
            override fun statements(): StatementsHeld = held
        }
        val nothing = NativeHistoryMeter.measure(warm = true) {
            repeat(NOTHING_CALLS) { takeStatements(holding, emptyList()) }
        }
        val answered = install.value.answers.size
        return TakenAlone(
            install = Measured(answered, install.time, install.allocated, install.peakLive, install.retained),
            nothing = nothing,
            held = held.statements.size,
        )
    } finally {
        driver.close()
        file.delete()
    }
}

/** TEST ONLY: what flow 1 over the relay cost, the app's path on both sides: see [measureRelayPairing]. */
internal class RelayPairing(
    val measured: Measured<Pair<EnrollmentStep, EnrollmentStep>>,
    /** The bytes of the frames the showing device gave its WebSockets. */
    val showerSent: Long,
)

/**
 * TEST ONLY: flow 1 as the app runs it on both sides (`NativeAccountPairings`), [shower] showing
 * the code and a new vault reading it, over the in-memory relay of the pairing tests through its
 * real socket path, with the app's timings and the production relay's limits; the persons
 * confirm the digits. Measured whole, both sides in one JVM.
 */
internal fun measureRelayPairing(
    shower: SyncDevice,
    /** The round trip of a forwarded frame, see [TestRelay.forwardDelayMs]. */
    rttMs: Long = 0L,
): RelayPairing {
    val relay = TestRelay()
    relay.forwardDelayMs = rttMs / 2
    val sent = AtomicLong()
    val timings = NativePairingTimings()
    val reading = ReadingVault("B", relay, timings = timings)
    val pairings = testPairings(
        db = shower.manager,
        clock = shower.clock,
        changed = shower.sessions,
        relay = relay,
        timings = timings,
        sessions = shower.sessions,
        network = CountingNetwork(relay, sent),
    )
    val measured = NativeHistoryMeter.measure {
        runBlocking(Dispatchers.Default) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val showing = pairings.show(shower.accountId, "B", ScriptedPassword(PASSWORD_A).prompt, scope)
                showing.showCode()
                val password = ScriptedPassword(PASSWORD_B).prompt
                val reader = reading.pairings.read(PairingPurpose.AddDevice, "A", password, scope)
                scope.person(showing)
                scope.person(reader)
                reader.scanCode()
                withTimeout(RELAY_TIMEOUT) { reader.step.first { it == EnrollmentStep.Scanning } }
                reader.submitCode(withTimeout(RELAY_TIMEOUT) { showing.awaitCode() })
                withTimeout(RELAY_TIMEOUT) {
                    val readerEnd = reader.step.first { it is EnrollmentStep.Done || it is EnrollmentStep.Failed }
                    val showerEnd = showing.step.first { it is EnrollmentStep.Done || it is EnrollmentStep.Failed }
                    readerEnd to showerEnd
                }
            } finally {
                scope.cancel()
            }
        }
    }
    reading.driver.close()
    return RelayPairing(measured, sent.get())
}

/** TEST ONLY: the WebSockets of the pairing tests' network, with the bytes of each frame sent counted into [sent]. */
private class CountingNetwork(
    private val relay: TestRelay,
    private val sent: AtomicLong,
) : NativeLinkNetwork {
    override fun open(
        accountId: String,
        unlocked: Job,
    ): NativeLinkConnection {
        val wire = TestRelayWire(relay)
        val dialer = RelayDialer { session ->
            wire.dial { inner ->
                session(
                    object : RelayWire by inner {
                        override suspend fun send(frame: Frame) {
                            sent.addAndGet(frame.data.size.toLong())
                            inner.send(frame)
                        }
                    },
                )
            }
        }
        val connector = ClosableKeyguardRelayConnector(dialerOf = { dialer }, parent = unlocked)
        return NativeLinkConnection(
            relayConnector = connector,
            iceServers = KeyguardIceServers(httpClient),
            onClose = { connector.close() },
        )
    }

    private companion object {
        /** No ICE servers: the pairing goes over relay forwarding. */
        val httpClient: HttpClient by lazy { HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) }) }
    }
}

private const val KEY_SIZE = 32

/** The calls that offer nothing of [TakenAlone.nothing]. */
internal const val NOTHING_CALLS = 100
private const val CODE_EXPIRY = 1_794_816_000L
private const val PAIRING_STEPS = 200
private val RELAY_TIMEOUT = 30.minutes
