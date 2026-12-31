package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.feature.auth.keyguard.pairing.KeyguardPairing
import com.artemchep.keyguard.feature.nativeaccount.codec.FrameJoiner
import com.artemchep.keyguard.feature.nativeaccount.codec.FrameWriter
import com.artemchep.keyguard.feature.nativeaccount.codec.Joined
import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.pair.CodeRead
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingAsk
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingHandshake
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingInput
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingMachine
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingRelay
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingStep
import com.artemchep.keyguard.feature.p2psync.enroll.DisplayMode
import com.artemchep.keyguard.feature.p2psync.enroll.EnrollmentRole
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayDefaults
import com.artemchep.keyguard.provider.keyguard.transport.RelayEndpoint
import com.artemchep.keyguard.provider.keyguard.transport.RelayError
import com.artemchep.keyguard.provider.keyguard.transport.RelayState
import com.artemchep.keyguard.provider.keyguard.transport.TransportException
import com.artemchep.keyguard.provider.nativeaccount.transport.NativePeerException
import com.artemchep.keyguard.provider.nativeaccount.transport.NativePeerRoom
import com.artemchep.keyguard.provider.nativeaccount.transport.NativePeerStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.time.Instant

/** What a side of a pairing waits for: its person, the other device, or its stream's end. */
internal sealed interface NativePairingEvent {
    /** The person confirmed the digits. */
    data object Confirmed : NativePairingEvent

    /** The person said the digits differ. */
    data object Rejected : NativePairingEvent

    /** The person handed over the text of a code. It holds the code's secret. */
    class Code(val text: String) : NativePairingEvent {
        override fun toString(): String = "Code"
    }

    /** A whole message arrived. */
    class Arrived(val message: MessageBytes) : NativePairingEvent

    /** The stream ended, or broke its framing. */
    data object Closed : NativePairingEvent

    /** The person answered a prompt of this device ([NativePairingRun.openPrompt]): [take] acts on the answer. */
    class Answered(val take: suspend () -> EnrollmentStep?) : NativePairingEvent {
        override fun toString(): String = "Answered"
    }
}

/**
 * The events of a pairing, in the order they were queued: what its person does, at once, and
 * what its stream gives, once fewer than [ahead] whole messages wait. A message read from the
 * stream that waits for room comes after what the person does meanwhile; the stream's messages,
 * and its end after them, keep their order. The listener reads the stream no further while one
 * waits ([NativePairingWire.listen]), so a peer that sends faster than the pairing checks costs
 * at most [ahead] messages queued, beside the rest of the frame that completed the waiting one
 * and what the joiner holds: those come to at most four messages.
 */
internal class NativePairingEvents(ahead: Int = ARRIVALS_AHEAD) {
    private val channel = Channel<NativePairingEvent>(Channel.UNLIMITED)

    /** One permit for each message that may wait; taken as it is handed on, given back as it is taken. */
    private val room = Semaphore(ahead)
    private val progress = Channel<Unit>(Channel.CONFLATED)

    /** Only the frame joiner reports progress, after accepting a non-final frame. */
    fun advanced() {
        progress.trySend(Unit)
    }

    /** Limit the wait for a complete message even when tiny fragments keep arriving. */
    suspend fun receiveTransfer(idleMs: Long): NativePairingEvent? = withTimeoutOrNull(idleMs * MAX_IDLE_INTERVALS) {
        var result: NativePairingEvent? = null
        while (result == null) {
            val advanced = withTimeoutOrNull(idleMs) {
                select {
                    channel.onReceive {
                        result = taken(it)
                        false
                    }
                    progress.onReceive { true }
                }
            }
            if (advanced != true) break
        }
        result
    }

    /** Hands on what the person did. */
    fun act(event: NativePairingEvent) {
        channel.trySend(event)
    }

    /** Hands on [message], once fewer than `ahead` wait. */
    suspend fun arrived(message: MessageBytes) {
        room.acquire()
        progress.tryReceive()
        channel.send(NativePairingEvent.Arrived(message))
    }

    /** Hands on the end of the stream. */
    suspend fun closed() {
        channel.send(NativePairingEvent.Closed)
    }

    /** The next event, in the order they were queued. */
    suspend fun receive(): NativePairingEvent = taken(channel.receive())

    private fun taken(input: NativePairingEvent): NativePairingEvent = input.also { event ->
        if (event is NativePairingEvent.Arrived) room.release()
    }

    companion object {
        private const val MAX_IDLE_INTERVALS = 4L

        /** The whole messages of the stream that wait at most: each at most 1 MiB. */
        const val ARRIVALS_AHEAD = 2
    }
}

/**
 * One pairing of a native account as the pairing screens drive it ([KeyguardPairing]): its
 * [run] goes from the first step to its last, [EnrollmentStep.Done] or [EnrollmentStep.Failed],
 * and what the person does, and what the stream gives ([NativePairingWire.listen]), reaches it
 * as [events]. The side that read the code pinned the other one's key from it: it shows the
 * digits, and its person confirms them. The side that showed the code can not know who read it:
 * its person types the digits the other device shows, as linked devices do.
 */
@Suppress("TooManyFunctions") // What a person does, the code's two sides, the steps, and the bounded wait.
internal abstract class NativePairingRun(
    protected val parts: NativePairingParts,
    scope: CoroutineScope,
    private val peerLabel: String,
) : KeyguardPairing {
    private companion object {
        const val MILLIS_PER_SECOND = 1_000L

        /** The bytes of a code's secret. */
        const val SECRET_SIZE = 32
    }

    /** What the person waits at while the pairing goes on, and how the pairing ends where they never answer. */
    private class Prompt(
        val job: Job,
        val unanswered: EnrollmentStep.Failed,
    )

    /** The side of the code this device takes, once its person chose. */
    private val display = MutableStateFlow<DisplayMode?>(null)

    /** `true` where this device shows the code, `false` where it reads the other one's. */
    protected val showsCode: Boolean get() = display.value == DisplayMode.DISPLAYER

    private val stepSink = MutableStateFlow<EnrollmentStep>(EnrollmentStep.Method)

    override val step: StateFlow<EnrollmentStep> get() = stepSink

    protected val events = NativePairingEvents()

    /** `true` once this side showed the digits. */
    private var digitsShown = false

    /** The prompt of this device that is open: none before both persons confirmed the digits. */
    private var prompt: Prompt? = null

    /**
     * How the pairing ends once this device installed the account, from the moment the install's
     * transaction committed ([markInstalled]): every way out after it ends so, whatever it is.
     */
    @Volatile
    private var installedEnd: EnrollmentStep.Done? = null

    protected val stages: NativePairingStages = NativePairingStages(parts.staging) { pairingJob.ensureActive() }

    private val job: Job = scope.launch(start = CoroutineStart.LAZY) {
        val end = try {
            stages.use { run() }
        } catch (e: CancellationException) {
            installedEnd?.let { stepSink.value = it }
            throw e
        } catch (e: NativePairingException) {
            when (e.reason) {
                NativePairingException.Reason.HISTORY_FULL,
                NativePairingException.Reason.BOXES_FULL,
                -> EnrollmentStep.Failed(KeyguardPairingError.TOO_LARGE, e)

                else -> failedStep(e.reason)
            }
        } catch (e: NativePeerException) {
            // Nothing of the failure is kept: it may name a room.
            val wrongKey = e.reason == NativePeerException.Reason.PEER_KEY
            failedStep(if (wrongKey) KeyguardPairingError.MISMATCH else KeyguardPairingError.NETWORK)
        } catch (_: TransportException) {
            failedStep(KeyguardPairingError.NETWORK)
        } catch (_: NativePairingIdleException) {
            // The other device took no frame for the idle bound: as one where nothing arrives.
            failedStep(KeyguardPairingError.NETWORK)
        } catch (_: Exception) {
            failedStep(KeyguardPairingError.FAILED)
        }
        val installed = installedEnd
        stepSink.value = if (installed != null && end !is EnrollmentStep.Done) installed else end
    }

    /** The job that runs the pairing: a removal that ends it cancels it, and waits for it. */
    protected val pairingJob: Job get() = job

    /** Runs the pairing; returns its last step. */
    protected abstract suspend fun run(): EnrollmentStep

    /**
     * Called right after the transaction that installed the account here committed, still in
     * the hold of the lock: from now on the pairing ends with [end], unless [run] returns another
     * [EnrollmentStep.Done]; a cancel, a cancelled scope, a failure all end with [end].
     */
    protected fun markInstalled(end: EnrollmentStep.Done) {
        installedEnd = end
    }

    /**
     * Runs [block] once the pairing's job is over, whichever way it ends: a job that never
     * started, cancelled with its scope or by [cancel], included.
     */
    protected fun whenOver(block: () -> Unit) {
        job.invokeOnCompletion { block() }
    }

    /** Bound silence after the handshake, including the wait for a prompt of this device. */
    private suspend fun nextEvent(transferring: Boolean): NativePairingEvent? {
        val timings = parts.timings
        val timeout = timings.promptIdleMs?.takeIf { prompt != null } ?: timings.idleMs
        return if (transferring) events.receiveTransfer(timeout) else withTimeoutOrNull(timeout) { events.receive() }
    }

    /**
     * Hears removals of the pairing's account, where this side does: a removal ends the wait
     * for what the room queued, see [NativePairingGuard.drain].
     */
    protected open val drainGuard: NativePairingGuard? get() = null

    /**
     * Runs [pair] with a new code of [purpose], which names this device's key [ownKey] and the
     * [relay] the devices meet at. The code's secret is wiped on every way out.
     */
    protected suspend fun withNewCode(
        purpose: PairingPurpose,
        ownKey: PublicBytes,
        relay: PairingRelay,
        lifetimeMs: Long = parts.timings.codeLifetimeMs,
        pair: suspend (NativePairingCode) -> EnrollmentStep,
    ): EnrollmentStep {
        val expiresAt = (parts.nowMillis() + lifetimeMs) / MILLIS_PER_SECOND
        val secret = parts.crypto.randomBytes(SECRET_SIZE)
        try {
            val code = NativePairingCode(
                secret = secret,
                showerKey = ownKey,
                expiresAt = expiresAt,
                relay = relay.url,
                ice = relay.ice,
                relayStorage = relay.storage,
                purpose = purpose,
            )
            return pair(code)
        } finally {
            secret.fill(0)
        }
    }

    /**
     * Waits for the text of a code, and runs [pair] with it where this device [accepts] it and it
     * has not expired. The code's secret is wiped on every way out.
     */
    @Suppress("ReturnCount") // Each refusal of a code ends the pairing.
    protected suspend fun withScannedCode(
        accepts: (NativePairingCode) -> Boolean,
        pair: suspend (NativePairingCode) -> EnrollmentStep,
    ): EnrollmentStep {
        show(EnrollmentStep.Scanning)
        var text: String? = null
        while (text == null) {
            text = (events.receive() as? NativePairingEvent.Code)?.text
        }
        val code = when (val read = NativePairingCode.readText(text)) {
            is CodeRead.Ok -> read.code
            is CodeRead.Refused -> return failedStep(read.reason.toError())
        }
        try {
            // The person chose what this device does: a code of another purpose does not change it.
            if (!accepts(code)) return failedStep(KeyguardPairingError.WRONG_KIND)
            if (code.isExpired(parts.nowMillis())) return failedStep(KeyguardPairingError.EXPIRED)
            return pair(code)
        } finally {
            code.secret.fill(0)
        }
    }

    /**
     * Runs [meet] at [endpoint], the relay of [code]. Where the relay refuses this device before
     * it joins the room, it asks [relayToken] for an access token and tries again with it, until
     * the code expires. A failure after that, during enrolment, is never retried.
     */
    @Suppress("ReturnCount") // The pairing's end, a cancelled prompt, or the expiry.
    protected suspend fun atRelay(
        endpoint: RelayEndpoint,
        code: NativePairingCode,
        relayToken: NativeRelayTokenPrompt?,
        meet: suspend (RelayEndpoint) -> EnrollmentStep,
    ): EnrollmentStep {
        var current = endpoint
        while (!code.isExpired(parts.nowMillis())) {
            try {
                return meet(current)
            } catch (e: NativePairingException) {
                val token = current.requestTokenAfter(e, relayToken)
                    ?: return failedStep(KeyguardPairingError.CANCELLED)
                current = KeyguardRelayDefaults.endpoint(code.relay, code.ice, token)
            }
        }
        return failedStep(KeyguardPairingError.EXPIRED)
    }

    /**
     * Meets the other device in the room of [code], this one with [ownKey] and its secret half
     * [privateKey]. The showing side shows the code, and retries any failed handshake. The side
     * that read it must stop where the other one does not have the code's key.
     */
    protected suspend fun inPairingRoom(
        endpoint: RelayEndpoint,
        code: NativePairingCode,
        privateKey: ByteArray,
        ownKey: PublicBytes,
        drive: suspend CoroutineScope.(PairingHandshake, NativePairingWire) -> EnrollmentStep,
    ): EnrollmentStep {
        if (showsCode) {
            show(EnrollmentStep.ShowCode(code.toText(), Instant.fromEpochSeconds(code.expiresAt)))
        } else {
            show(EnrollmentStep.Connecting)
        }
        return parts.inRoom(
            endpoint = endpoint,
            codeSecret = code.secret,
            showsCode = showsCode,
            privateKey = privateKey,
            expectedPeerKey = if (showsCode) null else code.showerKey.toByteArray(),
            purpose = code.purpose,
            profile = code.profile,
            drain = { wait ->
                val guard = drainGuard
                if (guard != null) guard.drain(wait) else wait()
            },
        ) { room ->
            val stream = room.connectUntil(parts, code.expiresAt * MILLIS_PER_SECOND) { e ->
                showsCode || e.reason == NativePeerException.Reason.CONNECT
            } ?: return@inRoom failedStep(KeyguardPairingError.EXPIRED)
            try {
                show(EnrollmentStep.Connecting)
                val handshake = PairingHandshake(
                    hh = PublicBytes(stream.handshakeHash),
                    ownKey = ownKey,
                    peerKey = PublicBytes(stream.remoteStatic),
                )
                val wire = NativePairingWire(stream, parts.timings.idleMs)
                val listening = wire.listen(this, events)
                try {
                    drive(handshake, wire)
                } finally {
                    listening.cancel()
                    prompt?.job?.cancel()
                }
            } finally {
                stream.close()
            }
        }
    }

    /** Each role decides when to store and send a step. The next input is common to all sides. */
    @Suppress("ReturnCount") // A terminal step, timeout, closed stream or a prompt's answer ends the loop.
    protected suspend fun converse(
        machine: PairingMachine,
        role: EnrollmentRole,
        handle: suspend (PairingStep) -> EnrollmentStep?,
    ): EnrollmentStep {
        var step = machine.start()
        var transferring = false
        while (true) {
            handle(step)?.let { return it }
            (step.ask as? PairingAsk.ShowDigits)?.let { showDigits(it.digits, role) }
            step = when (val event = nextEvent(transferring)) {
                null -> return idleStep()

                NativePairingEvent.Confirmed -> {
                    showConfirmed()
                    transferring = role == EnrollmentRole.JOINER
                    machine.step(PairingInput.DigitsConfirmed)
                }

                NativePairingEvent.Rejected -> machine.step(PairingInput.DigitsRejected)

                is NativePairingEvent.Arrived -> machine.step(PairingInput.Arrived(event.message))

                NativePairingEvent.Closed -> return closedStep()

                is NativePairingEvent.Code -> PairingStep()

                is NativePairingEvent.Answered -> {
                    prompt = null
                    event.take()?.let { return it }
                    PairingStep()
                }
            }
        }
    }

    /**
     * Opens [prompt] for this device's person in [scope], that of the room, while [converse] goes
     * on: the other device that leaves, or nobody doing anything, still ends the pairing, and
     * dismisses the prompt. [take] acts on the answer in the pairing's own turn, and returns the
     * last step where it ends the pairing. Where no answer comes in time it ends as [unanswered].
     */
    protected fun <T> openPrompt(
        scope: CoroutineScope,
        prompt: suspend () -> T,
        unanswered: EnrollmentStep.Failed = failedStep(KeyguardPairingError.NETWORK),
        take: suspend (T) -> EnrollmentStep?,
    ) {
        val job = scope.launch {
            val answer = prompt()
            events.act(NativePairingEvent.Answered { take(answer) })
        }
        this.prompt = Prompt(job, unanswered)
    }

    private fun idleStep(): EnrollmentStep = prompt?.unanswered ?: failedStep(KeyguardPairingError.NETWORK)

    protected suspend fun awaitClose() {
        withTimeoutOrNull(parts.timings.lingerMs) {
            while (events.receive() != NativePairingEvent.Closed) {
                // A close drains the wire but says nothing about the peer's commit.
            }
        }
    }

    /** Starts the pairing with this device on the [side] of the code its person chose; the first choice stays. */
    protected fun begin(side: DisplayMode) {
        display.compareAndSet(null, side)
        job.start()
    }

    protected fun show(step: EnrollmentStep) {
        stepSink.value = step
    }

    /** Shows the [digits] the module asks this side to show. */
    private fun showDigits(
        digits: String,
        role: EnrollmentRole,
    ) {
        digitsShown = true
        stepSink.value = EnrollmentStep.Verify(
            sas = digits,
            peerLabel = peerLabel,
            role = role,
            display = if (showsCode) DisplayMode.DISPLAYER else DisplayMode.SCANNER,
        )
    }

    /** Shows that this side's person confirmed the digits. */
    private fun showConfirmed() {
        val verify = stepSink.value as? EnrollmentStep.Verify ?: return
        stepSink.value = verify.copy(confirmed = true)
    }

    /** A close during a prompt cannot be a rejection of the digits: both persons confirmed them. */
    private fun closedStep(): EnrollmentStep.Failed = failedStep(
        if (digitsShown && prompt == null) KeyguardPairingError.REJECTED else KeyguardPairingError.NETWORK,
    )

    /** The side that read the code confirms the digits; the side that showed it types them. */
    override fun approve() {
        val verify = stepSink.value as? EnrollmentStep.Verify
        if (verify?.display == DisplayMode.SCANNER && !verify.confirmed) {
            events.act(NativePairingEvent.Confirmed)
        }
    }

    /**
     * The person of the side that showed the code typed the digits the other device shows: the
     * right ones confirm them, others count as a miss. The digits never change, so typing again
     * tells an attacker nothing.
     */
    override fun enterDigits(digits: String) {
        val verify = stepSink.value as? EnrollmentStep.Verify
        if (verify?.display != DisplayMode.DISPLAYER || verify.confirmed) return
        if (digits.filterNot(Char::isWhitespace) == verify.sas) {
            events.act(NativePairingEvent.Confirmed)
        } else {
            stepSink.update { now ->
                if (now is EnrollmentStep.Verify) now.copy(misses = now.misses + 1) else now
            }
        }
    }

    override fun reject() {
        events.act(NativePairingEvent.Rejected)
    }

    /** Ends the pairing as cancelled; once the account was installed here, as installed. */
    override fun cancel() {
        stepSink.update { now ->
            if (now is EnrollmentStep.Done || now is EnrollmentStep.Failed) {
                now
            } else {
                installedEnd ?: failedStep(KeyguardPairingError.CANCELLED)
            }
        }
        job.cancel()
    }

    /** The persons's text of a code; only the side that reads codes takes it. */
    override fun submitCode(text: String) {
        events.act(NativePairingEvent.Code(text))
    }
}

/** A frame of a pairing was not written within the idle bound: the other device stopped reading. */
internal class NativePairingIdleException : Exception("native_pairing_idle")

/**
 * The messages of a pairing on its [stream]: each cut into frames by a
 * writer of its own and joined by a joiner of its own. A frame that the
 * stream does not take within [idleMs] ends the pairing ([NativePairingIdleException]): a peer
 * that stops reading while this side sends does not keep it, and its keys, for as long as the
 * screen is open. The bound is of each frame, not of a whole send: the statements may be
 * megabytes.
 */
internal class NativePairingWire(
    private val stream: ByteStream,
    private val idleMs: Long,
) {
    private val writer = FrameWriter()

    private val joiner = FrameJoiner()

    suspend fun send(messages: List<MessageBytes>) {
        send(messages) { true }
    }

    /**
     * Sends [messages] while [mayWrite] says so, asked directly before each frame is written,
     * with nothing that suspends in between. Returns `false`, with the rest not written, once it
     * says no.
     *
     * @throws NativePairingIdleException where a frame is not written within [idleMs].
     */
    suspend fun send(
        messages: List<MessageBytes>,
        mayWrite: () -> Boolean,
    ): Boolean {
        messages.forEach { message ->
            writer.frames(message).forEach { frame ->
                if (!mayWrite()) return false
                withTimeoutOrNull(idleMs) { stream.write(frame) } ?: throw NativePairingIdleException()
            }
        }
        return true
    }

    /**
     * Hands every whole message to [events], then [NativePairingEvent.Closed]: it reads the next
     * frame only once [events] has room for what it gave.
     */
    fun listen(
        scope: CoroutineScope,
        events: NativePairingEvents,
    ): Job = scope.launch {
        runCatchingUnlessCancelled {
            var open = true
            while (open) {
                val frame = stream.read()
                open = when (val joined = frame?.let(joiner::accept)) {
                    is Joined.Message -> {
                        joined.messages.forEach { events.arrived(it) }
                        true
                    }

                    Joined.More -> {
                        events.advanced()
                        true
                    }

                    // The end of the stream, or a frame that breaks its framing.
                    is Joined.Refused, null -> false
                }
            }
        }
        events.closed()
    }
}

/**
 * Waits for the other device in the room, connects and runs the handshake, again after an
 * attempt that failed and [retry] lets go on, until [deadlineMs] by the clock of [parts]; null
 * once it passed.
 */
internal suspend fun NativePeerRoom.connectUntil(
    parts: NativePairingParts,
    deadlineMs: Long,
    retry: (NativePeerException) -> Boolean,
): NativePeerStream? {
    val left = deadlineMs - parts.nowMillis()
    if (left <= 0) return null
    return withTimeoutOrNull(left) {
        // A rejected token cannot be fixed by waiting for peer presence.
        relay.state.first { state ->
            if (state is RelayState.Disconnected && state.error == RelayError.Unauthorized) {
                throw NativePairingException(NativePairingException.Reason.RELAY_TOKEN)
            }
            state is RelayState.Joined
        }
        var stream: NativePeerStream? = null
        while (stream == null) {
            try {
                stream = connect()
            } catch (e: NativePeerException) {
                if (!retry(e)) throw e
                delay(parts.timings.retryMs)
            }
        }
        stream
    }
}
