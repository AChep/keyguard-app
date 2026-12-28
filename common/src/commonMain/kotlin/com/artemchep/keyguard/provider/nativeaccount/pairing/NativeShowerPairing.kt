package com.artemchep.keyguard.provider.nativeaccount.pairing

import app.cash.sqldelight.TransactionCallbacks
import com.artemchep.keyguard.common.exception.PasswordMismatchException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.P2pGroupId
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.AddDeviceShower
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.nativeaccount.pair.PAIRING_STATEMENTS_COUNT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.pair.PAIRING_STATEMENTS_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingAsk
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingEnd
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingFailure
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingHandshake
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingInput
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingMachine
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingSize
import com.artemchep.keyguard.feature.nativeaccount.write.PersonSigner
import com.artemchep.keyguard.feature.nativeaccount.write.statementBasis
import com.artemchep.keyguard.feature.p2psync.enroll.EnrollmentRole
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingNotice
import com.artemchep.keyguard.provider.keyguard.transport.RelayEndpoint
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativePersonSigningKey
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.provider.nativeaccount.keys.sameSigningKey
import com.artemchep.keyguard.provider.nativeaccount.link.handshakeSecret
import com.artemchep.keyguard.provider.nativeaccount.link.linkableToken
import com.artemchep.keyguard.provider.nativeaccount.link.relayEndpoint
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeKeptPeersListener
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeRemovals
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeShowerInputs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.io.encoding.Base64
import kotlin.time.Instant

/** The bytes of a code's secret and of a nonce of the digits. */
private const val SECRET_SIZE = 32

/** How many times the app password is asked for before the pairing ends. */
private const val PASSWORD_ATTEMPTS = 3

private const val MILLIS_PER_SECOND = 1_000L

/** Registers the guard before reading the account and keeps it until the room closes. */
internal abstract class NativeShowingPairing(
    parts: NativePairingParts,
    scope: CoroutineScope,
    protected val accountId: String,
    peerLabel: String,
    protected val purpose: PairingPurpose,
) : NativePairingRun(parts, scope, peerLabel) {
    protected val guard = NativePairingGuard(accountId)
    protected open val statementsLimit: Int = PAIRING_STATEMENTS_LIMIT
    protected open val countLimit: Int = PAIRING_STATEMENTS_COUNT_LIMIT

    /**
     * What the device reads under the lock before it shows a code. No secret byte is made under
     * the lock: the X25519 secret is made from [sessionSecret], the token's text, after.
     */
    private class Prepared(
        val inputs: NativeShowerInputs,
        val endpoint: RelayEndpoint,
        val sessionSecret: String,
        val iceUrl: String?,
        val relayStorage: Boolean,
    ) {
        override fun toString(): String = "Prepared"
    }

    override fun showCode() = begin()

    override fun scanCode() = Unit

    override suspend fun run(): EnrollmentStep {
        val stopListening = parts.sessions.addKeptListener(guard)
        try {
            return runShowing()
        } finally {
            stopListening()
        }
    }

    override val drainGuard: NativePairingGuard get() = guard

    protected open fun watch(
        database: Database,
        token: NativeAccountToken,
    ) = Unit

    protected abstract fun refusal(inputs: NativeShowerInputs): EnrollmentStep?

    protected abstract fun machine(
        inputs: NativeShowerInputs,
        code: NativePairingCode,
        handshake: PairingHandshake,
        nonce: ByteArray,
    ): PairingMachine

    protected abstract suspend fun drive(
        scope: CoroutineScope,
        machine: PairingMachine,
        wire: NativePairingWire,
        inputs: NativeShowerInputs,
    ): EnrollmentStep

    @Suppress("ReturnCount") // Missing account, refused pairing, or the result from the room.
    private suspend fun runShowing(): EnrollmentStep {
        val prepared = parts.locked { database ->
            database.transactionWithResult<Prepared?> { prepare(database, this) }
        } ?: return failedStep(NativePairingException.Reason.GONE)
        val inputs = prepared.inputs
        refusal(inputs)?.let { return it }
        parts.pairingRefusal(purpose, inputs.relayUrl)?.let { return it }
        val lifetime = if (purpose == PairingPurpose.Invite) {
            parts.timings.inviteLifetimeMs
        } else {
            parts.timings.codeLifetimeMs
        }
        val expiresAt = (parts.nowMillis() + lifetime) / MILLIS_PER_SECOND
        val secret = parts.crypto.randomBytes(SECRET_SIZE)
        var nonce: ByteArray? = null
        var privateKey: ByteArray? = null
        try {
            val code = NativePairingCode(
                secret = secret,
                showerKey = inputs.handshakeKey,
                expiresAt = expiresAt,
                relay = inputs.relayUrl,
                ice = prepared.iceUrl,
                relayStorage = prepared.relayStorage,
                purpose = purpose,
            )
            nonce = parts.crypto.randomBytes(SECRET_SIZE)
            privateKey = handshakeKeyOf(prepared.sessionSecret)
            show(EnrollmentStep.ShowCode(code.toText(), Instant.fromEpochSeconds(expiresAt)))
            return inPairingRoom(prepared.endpoint, code, privateKey, readerKey = null) { handshake, wire ->
                drive(this, machine(inputs, code, handshake, nonce), wire, inputs)
            }
        } finally {
            secret.fill(0)
            nonce?.fill(0)
            privateKey?.fill(0)
        }
    }

    /** The X25519 secret of this device's handshakes, from the token's [sessionSecret]: the caller wipes it. */
    private fun handshakeKeyOf(sessionSecret: String): ByteArray {
        val secret = Base64.decode(sessionSecret)
        return try {
            handshakeSecret(parts.primitives, secret)
        } finally {
            secret.fill(0)
        }
    }

    @Suppress("ReturnCount") // No account, in an unsupported format, or not on a device of its own.
    private fun prepare(
        database: Database,
        transaction: TransactionCallbacks,
    ): Prepared? {
        val token = linkableToken(database, accountId) ?: return null
        watch(database, token)
        val endpoint = token.relayEndpoint() ?: return null
        database.checkPairingCapacity(accountId, purpose, statementsLimit, countLimit)
        val inputs = parts.enrolment.showerInputs(
            database,
            accountId,
            parts.snapshotsIn(transaction),
            history = { stages.initial(it, purpose) },
        ) ?: return null
        val sessionSecret = (token.deviceKeys as? NativeAccountToken.DeviceKeys.InVault)
            ?.sessionSecret
            ?: return null
        return Prepared(inputs, endpoint, sessionSecret, token.iceUrl, token.relayStorage)
    }

    /** The last message of an invitation or recovery can also arrive through sync. */
    protected suspend fun takeLastDevice(
        end: PairingEnd.Added,
        recovery: Boolean = false,
    ): EnrollmentStep {
        // Told to the link whether or not this is cancelled once it was taken.
        var taken = false
        try {
            parts.sessions.takingRemovals { removals ->
                parts.locked { database ->
                    taken = database.transactionWithResult<Boolean> {
                        if (recovery) {
                            val token = linkableToken(database, accountId) ?: return@transactionWithResult false
                            val store = parts.storeOf(database, token, this)
                            if (guard.removed || store.isStopped()) return@transactionWithResult false
                        }
                        val now = parts.clock.now()
                        val answer = parts.enrolment.takeAdded(database, accountId, end, now, parts.snapshotsIn(this))
                        val token = linkableToken(database, accountId)
                        val store = token?.let { parts.storeOf(database, it, this) }
                        when {
                            store == null -> rollback(false)

                            answer == StatementAnswer.Take -> {
                                removals.statementsTaken(database, store, now)
                                true
                            }

                            // Held already: nothing of this answer is kept, whatever it recorded.
                            else -> rollback(
                                answer == StatementAnswer.Have && AccountState.of(store.statementHoldings())
                                    .isActiveDeviceOf(end.deviceAdd.statement.id, end.person),
                            )
                        }
                    }
                }
            }
        } finally {
            if (taken) parts.changed.changed(accountId)
        }
        if (!taken) return failedStep(NativePairingException.Reason.REFUSED)
        return parts.locked { it.completedPairing(accountId) }
    }
}

/** Adding a device and inviting a person both commit a signed statement before sending message 3. */
internal abstract class NativeSigningPairing(
    parts: NativePairingParts,
    scope: CoroutineScope,
    accountId: String,
    peerLabel: String,
    purpose: PairingPurpose,
    private val password: NativePairApproval,
) : NativeShowingPairing(parts, scope, accountId, peerLabel, purpose) {
    protected sealed interface Signing {
        data object WrongPassword : Signing
        class Stop(val step: EnrollmentStep) : Signing

        /** An invitation also checks the exact statement set before registering its writer. */
        class Stored(
            val send: List<MessageBytes>,
            val statements: Set<Id> = emptySet(),
        ) : Signing
    }

    private val action = NativeSigningAction.Pair()
    private var prompting: Job? = null

    protected abstract fun notSent(): EnrollmentStep

    /** Signs and stores the statement inside the caller's [transaction], under the lock. */
    @Suppress("LongParameterList") // The machine, the seed, what was shown, and where it is stored.
    protected abstract fun signLocked(
        database: Database,
        machine: PairingMachine,
        seed: ByteArray,
        inputs: NativeShowerInputs,
        taking: NativeRemovals,
        transaction: TransactionCallbacks,
    ): Signing

    protected abstract suspend fun sent(
        wire: NativePairingWire,
        stored: Signing.Stored,
        handshakeKey: PublicBytes,
    ): EnrollmentStep?

    override suspend fun drive(
        scope: CoroutineScope,
        machine: PairingMachine,
        wire: NativePairingWire,
        inputs: NativeShowerInputs,
    ): EnrollmentStep {
        var attempts = 0
        suspend fun onPassword(given: NativeApproval?): EnrollmentStep? {
            prompting = null
            if (given == null) return failedStep(KeyguardPairingError.CANCELLED)
            show(EnrollmentStep.Transferring)
            return when (val signing = sign(machine, given, inputs)) {
                Signing.WrongPassword -> {
                    attempts += 1
                    if (attempts >= PASSWORD_ATTEMPTS) {
                        EnrollmentStep.Failed(KeyguardPairingError.FAILED, PasswordMismatchException())
                    } else {
                        askPassword(scope, retry = true)
                        null
                    }
                }

                is Signing.Stop -> signing.step

                is Signing.Stored -> sent(wire, signing, inputs.handshakeKey)
            }
        }
        try {
            return converse(machine, EnrollmentRole.MEMBER, ::onPassword) { step ->
                if (!guard.send(wire, step.send)) return@converse notSent()
                if (step.ask == PairingAsk.AppPassword) {
                    parts.pairingRefusal(purpose, inputs.relayUrl)?.let { return@converse it }
                    askPassword(scope)
                }
                when (val end = step.end) {
                    null -> null
                    is PairingEnd.Failed -> end.failure.toStep()
                    is PairingEnd.Added if purpose == PairingPurpose.Invite -> takeLastDevice(end)
                    else -> failedStep(KeyguardPairingError.FAILED)
                }
            }
        } finally {
            prompting?.cancel()
        }
    }

    override val waitingForPassword: Boolean get() = prompting != null

    private fun askPassword(
        scope: CoroutineScope,
        retry: Boolean = false,
    ) {
        prompting = scope.launch {
            events.act(NativePairingEvent.Password(password(action, retry)))
        }
    }

    /**
     * Opens the person's seed with [password] outside the lock, then signs and stores the
     * statement under it, for the state as it is then. The seed is opened and used inside one
     * block that owns it: no way out leaves it unwiped. A statement stored is told to the link
     * by [sent]; where this is cancelled or fails after the store, here.
     */
    private suspend fun sign(
        machine: PairingMachine,
        password: NativeApproval,
        inputs: NativeShowerInputs,
    ): Signing {
        val token = parts.db.get().bind().nativeAccountToken(accountId)
            ?: return Signing.Stop(failedStep(NativePairingException.Reason.GONE))
        var stored = false
        var returned = false
        try {
            return withContext(Dispatchers.Default) {
                parts.pairingRefusal(purpose, token.relayUrl)?.let { return@withContext Signing.Stop(it) }
                // Argon2id: never under the lock.
                val opened = password.open(token, parts.wrapping, action)
                    ?: return@withContext when (password) {
                        is NativeApproval.Device -> Signing.Stop(failedStep(NativePairingException.Reason.CHANGED))
                        is NativeApproval.Password -> Signing.WrongPassword
                    }
                opened.use { seed ->
                    // The operation that stores the statement may also
                    // take one, and returns once each writer it stopped is over.
                    parts.sessions.takingRemovals { taking ->
                        parts.locked { database ->
                            database.transactionWithResult<Signing> {
                                if (!token.sameSigningKey(database.nativeAccountToken(accountId))) {
                                    rollback(Signing.Stop(failedStep(NativePairingException.Reason.GONE)))
                                }
                                when (val signing = signLocked(database, machine, seed.secret, inputs, taking, this)) {
                                    is Signing.Stored -> signing

                                    // Nothing of a pairing that stops here is kept.
                                    else -> rollback(signing)
                                }
                            }.also { stored = it is Signing.Stored }
                        }
                    }
                }
            }.also { returned = true }
        } finally {
            if (stored && !returned) parts.changed.changed(accountId)
        }
    }
}

/**
 * The device that has the account [accountId] and shows a code: the code, with the X25519 half
 * of its `sessionKey` and the account's relay; the first completed handshake in the room of the
 * code, which uses it up; then `AddDeviceShower` step by step. When the module asks, the app
 * [password] is asked for outside the lock and opens the person's signing seed; under the lock
 * the account's state is read again, and where the `n` and `prev` the other device signed no
 * longer fit, the pairing ends and a new code is needed. Else the finished `deviceAdd` is taken
 * as this device's own statement with a rebuild, in one transaction, before it is sent; then the
 * account's link is told, which gives the new device its room. The seed is wiped on every way
 * out.
 *
 * Message 3 holds the person's keys, sealed to the new device. The transaction that takes a
 * removal tells this pairing, as it tells the sessions, which devices are active by the
 * account's state ([NativeKeptPeersListener]): once the new device is not among them, the job
 * that writes message 3 is cancelled, whoever took the removal waits for it to be over, no frame
 * of message 3 is written after, and the pairing fails. The removal of the account from this
 * vault tells it the same way ([NativePairingGuard]): no device is active then. Whether the account keeps a room with
 * the new device does not count: of many devices, one not met yet has none.
 */
internal class NativeShowerPairing(
    parts: NativePairingParts,
    scope: CoroutineScope,
    accountId: String,
    peerLabel: String,
    password: NativePairApproval,
    /** The most bytes of statements a reader takes, asked before a code is shown: lowered by tests. */
    override val statementsLimit: Int = PAIRING_STATEMENTS_LIMIT,
    /** The most statements a reader takes, asked before a code is shown: lowered by tests. */
    override val countLimit: Int = PAIRING_STATEMENTS_COUNT_LIMIT,
) : NativeSigningPairing(parts, scope, accountId, peerLabel, PairingPurpose.AddDevice, password) {
    override fun refusal(inputs: NativeShowerInputs): EnrollmentStep? {
        AddDeviceShower.refusal(inputs.held, inputs.statements, statementsLimit, countLimit)
            ?.let { return it.toStep() }
        return if (guard.tooOld) PairingFailure.BelowMinimum.toStep() else null
    }

    override fun machine(
        inputs: NativeShowerInputs,
        code: NativePairingCode,
        handshake: PairingHandshake,
        nonce: ByteArray,
    ) = AddDeviceShower(
        primitives = parts.primitives,
        code = code,
        handshake = handshake,
        nonce = nonce,
        statements = inputs.statements,
        basis = inputs.basis,
    )

    @Suppress("ReturnCount", "LongParameterList") // Each way the state no longer fits.
    override fun signLocked(
        database: Database,
        machine: PairingMachine,
        seed: ByteArray,
        inputs: NativeShowerInputs,
        taking: NativeRemovals,
        transaction: TransactionCallbacks,
    ): Signing {
        val gone = Signing.Stop(failedStep(NativePairingException.Reason.GONE))
        val token = linkableToken(database, accountId) ?: return gone
        val store = parts.storeOf(database, token, transaction)
        val current = store.statements()
        // The minimum rose meanwhile above this build: it signs nothing. Asked
        // first: a `settings` that raised it changed the basis too, and its reason is this one.
        AddDeviceShower.refusal(current)?.let { return Signing.Stop(it.toStep()) }
        // The other device signed the `n` and `prev` it was inputs: a new code is needed.
        if (statementBasis(current) != inputs.basis || current.statements.keys != inputs.held.statements.keys) {
            return Signing.Stop(failedStep(NativePairingException.Reason.CHANGED))
        }
        val keys = store.personKeys(store.person) ?: return gone
        if (PublicBytes(parts.crypto.ed25519PublicKey(seed)) != keys.signKey) return Signing.WrongPassword
        val sealingSecret = Base64.decode(token.sealingSecret)
        return try {
            val step = machine.step(
                PairingInput.PersonKeys(
                    signer = PersonSigner(
                        nativePersonSigningKey(parts.primitives, seed),
                        keys.signKey,
                        keys.sealKey,
                        keys.pqSignKey,
                    ),
                    signingSeed = seed,
                    sealingSecret = sealingSecret,
                ),
            )
            val added = step.end as? PairingEnd.Added
                ?: return Signing.Stop(
                    (step.end as? PairingEnd.Failed)?.failure?.toStep() ?: failedStep(KeyguardPairingError.FAILED),
                )
            // From here on, a removal of the new device is heard: it is known before the store.
            guard.watch(device = added.deviceAdd.statement.id)
            // Stored before it is sent.
            val now = parts.clock.now()
            val answer = parts.enrolment.takeAdded(database, accountId, added, now, parts.snapshotsIn(transaction))
            if (answer != StatementAnswer.Take) return Signing.Stop(failedStep(NativePairingException.Reason.REFUSED))
            // Read again: the store above was read before the statement was taken.
            taking.statementsTaken(database, parts.storeOf(database, token, transaction), now)
            Signing.Stored(step.send)
        } finally {
            sealingSecret.fill(0)
        }
    }

    override fun notSent(): EnrollmentStep = if (guard.tooOld) {
        PairingFailure.BelowMinimum.toStep()
    } else {
        failedStep(NativePairingException.Reason.REMOVED)
    }

    override suspend fun sent(
        wire: NativePairingWire,
        stored: Signing.Stored,
        handshakeKey: PublicBytes,
    ): EnrollmentStep {
        val whole = try {
            parts.changed.changed(accountId)
            guard.send(wire, stored.send)
        } finally {
            stored.send.forEach { it.bytes.fill(0) }
        }
        if (!whole) return notSent()
        awaitClose()
        return parts.locked { it.completedPairing(accountId) }
    }
}

/** The authoritative total before showing a code and after the actual enrollment is stored. */
internal fun Database.pairingHistorySize(accountId: String): PairingSize {
    val size = nativeStatementQueries.getHeldSize(accountId).executeAsOne()
    return PairingSize(size.pairingCount, size.pairingBytes.toLong())
}

internal fun Database.completedPairing(accountId: String): EnrollmentStep.Done = EnrollmentStep.Done(
    groupId = P2pGroupId(accountId),
    notice = KeyguardPairingNotice.HISTORY_FULL.takeUnless { pairingHistorySize(accountId).fits() },
)

/** Only sizes are read here. The machine also checks the actual inputs before it sends or signs. */
internal fun Database.checkPairingCapacity(
    accountId: String,
    purpose: PairingPurpose,
    bytes: Int = PAIRING_STATEMENTS_LIMIT,
    count: Int = PAIRING_STATEMENTS_COUNT_LIMIT,
) {
    if (!pairingHistorySize(accountId).fits(bytes, count)) {
        throw NativePairingException(NativePairingException.Reason.HISTORY_FULL)
    }
    if (purpose == PairingPurpose.Recover) {
        val boxes = nativeBoxQueries.getPairingSize(accountId).executeAsOne()
        if (!PairingSize(boxes.boxes, boxes.bytes.toLong()).fits()) {
            throw NativePairingException(NativePairingException.Reason.BOXES_FULL)
        }
    }
}
