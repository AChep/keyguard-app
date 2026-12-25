package com.artemchep.keyguard.provider.nativeaccount.pairing

import app.cash.sqldelight.TransactionCallbacks
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingAsk
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingEnd
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingFailure
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingHandshake
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingInput
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingMachine
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.nativeaccount.pair.RecoverShower
import com.artemchep.keyguard.feature.p2psync.enroll.EnrollmentRole
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError
import com.artemchep.keyguard.provider.nativeaccount.link.linkableToken
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeShowerInputs
import com.artemchep.keyguard.provider.nativeaccount.sync.activePeople
import kotlinx.coroutines.CoroutineScope

/**
 * A device of anyone in the shareable account [accountId] that helps a person recover with their
 * kit on a new device, as [NativeInviteShowerPairing] invites: only an active device of a
 * shareable account shows the code (`RecoverShower.refusal`, asked before a code is made); the
 * code names the recovery's purpose, this device's handshake key, the account's relay, and an
 * expiry minutes away ([NativePairingTimings.codeLifetimeMs]); the first completed handshake in
 * its room uses it up; then `RecoverShower` step by step. Both devices show the digits, and its
 * person's confirmation authorizes recovery.
 *
 * The pairing is registered with its account, this device and its person from the first hold of
 * the lock, the one that reads before a code is shown ([NativePairingGuard], watching the
 * pairing's whole job): from then on, a removal of this device or of its person, taken anywhere,
 * and the removal of the account from this vault ([NativePairingGuard]) end the pairing, whatever
 * it is doing, and whoever took the removal waits, outside the lock, for it to be over.
 *
 * Once both persons confirmed, the module asks for what the device holds: the account's
 * statements and every recovery box it keeps are read then, under the lock, and handed to it.
 * Message 1, which carries them, starts only from a hold of the lock in which the account is still
 * on this device, this device and its person are still active, and the account holds exactly the
 * statements it sends; its writer is registered in that same hold.
 *
 * The new device's `deviceAdd`, message 2, checked by the module, is stored as the invitation
 * stores its last message: under the lock, in the operation that may take a statement and with
 * what tells the sessions in its transaction, where the device has not stopped; or found held
 * already with its device active. Then the account's link is told. It signs nothing, and asks
 * for no password: nothing secret passes.
 */
internal class NativeRecoverShowerPairing(
    parts: NativePairingParts,
    scope: CoroutineScope,
    accountId: String,
    peerLabel: String,
) : NativeShowingPairing(parts, scope, accountId, peerLabel, PairingPurpose.Recover) {
    /** What reading the holdings gave. */
    private sealed interface Held {
        /** Message 1 to send, once the account still holds exactly [statements], the ones it carries. */
        class Ready(
            val send: List<MessageBytes>,
            val statements: Set<Id>,
            val boxCount: Int,
        ) : Held

        /** The pairing ends with [step]. */
        class Stop(val step: EnrollmentStep) : Held
    }

    override suspend fun run(): EnrollmentStep = guard.runWatched(
        stopped = { failedStep(NativePairingException.Reason.STOPPED) },
        show = ::show,
    ) { super.run() }

    override fun watch(
        database: Database,
        token: NativeAccountToken,
    ) {
        val store = NativeAccountStore(database, token, parts.primitives)
        guard.watch(device = store.device, person = store.person, pairing = pairingJob)
    }

    override fun refusal(inputs: NativeShowerInputs): EnrollmentStep? {
        RecoverShower.refusal(parts.primitives, inputs.held, inputs.statements, inputs.handshakeKey)
            ?.let { return refused(it) }
        return if (guard.tooOld) PairingFailure.BelowMinimum.toStep() else null
    }

    /** How a refusal before the code shows: a private account, a device that stopped, or another key. */
    private fun refused(failure: PairingFailure): EnrollmentStep = when (failure) {
        PairingFailure.PrivateAccount -> failedStep(NativePairingException.Reason.NOT_SHAREABLE)
        PairingFailure.NotADevice -> failedStep(NativePairingException.Reason.STOPPED)
        else -> failure.toStep()
    }

    override fun machine(
        inputs: NativeShowerInputs,
        code: NativePairingCode,
        handshake: PairingHandshake,
        nonce: ByteArray,
    ) = RecoverShower(
        primitives = parts.primitives,
        code = code,
        handshake = handshake,
        nonce = nonce,
        held = inputs.held,
        statements = inputs.statements,
    )

    override suspend fun drive(
        scope: CoroutineScope,
        machine: PairingMachine,
        wire: NativePairingWire,
        inputs: NativeShowerInputs,
    ): EnrollmentStep = converse(machine, EnrollmentRole.MEMBER) { step ->
        wire.send(step.send)
        if (step.ask == PairingAsk.HeldNow) {
            when (val held = held(machine)) {
                is Held.Stop -> return@converse held.step
                is Held.Ready -> if (!sent(wire, held, inputs.handshakeKey)) return@converse notSent()
            }
        }
        when (val end = step.end) {
            null -> null
            is PairingEnd.Failed -> end.failure.toStep()
            is PairingEnd.Added -> takeLastDevice(end, recovery = true)
            else -> failedStep(KeyguardPairingError.FAILED)
        }
    }

    /**
     * Both persons confirmed: what the device holds of the account now, read under the lock, is
     * handed to the module, which checks it and gives message 1.
     */
    private suspend fun held(machine: PairingMachine): Held = parts.locked { database ->
        database.transactionWithResult<Held> {
            val token = linkableToken(database, accountId)
                ?: return@transactionWithResult Held.Stop(failedStep(NativePairingException.Reason.GONE))
            val store = parts.storeOf(database, token, this)
            database.checkPairingCapacity(accountId, purpose)
            val statements = stages.statements(store)
            val boxes = stages.boxes(database, accountId)
            val step = machine.step(PairingInput.Held(store.statements(), statements, boxes))
            when (val end = step.end) {
                null -> Held.Ready(step.send, store.statements().statements.keys, boxes.size)

                else -> Held.Stop(
                    (end as? PairingEnd.Failed)?.failure?.toStep() ?: failedStep(KeyguardPairingError.FAILED),
                )
            }
        }
    }

    /**
     * Message 1 goes where [stillSends] finds, under the lock, that it still may; its writer is
     * registered in that same hold, so that a removal taken after it finds the writer, cancels it
     * and waits for it.
     */
    private suspend fun sent(
        wire: NativePairingWire,
        ready: Held.Ready,
        handshakeKey: PublicBytes,
    ): Boolean = guard.send(wire, ready.send) { register ->
        parts.locked { database ->
            database.transactionWithResult {
                val count = database.nativeBoxQueries.getPairingSize(accountId).executeAsOne().boxes
                count == ready.boxCount.toLong() && stillSends(database, ready.statements, handshakeKey, this) &&
                    register()
            }
        }
    }

    /**
     * Message 1 did not go: a removal was taken, this build is below the account's minimum, or the
     * account's state is no longer the one read.
     */
    private fun notSent(): EnrollmentStep = when {
        guard.removed -> failedStep(NativePairingException.Reason.STOPPED)
        guard.tooOld -> PairingFailure.BelowMinimum.toStep()
        else -> failedStep(NativePairingException.Reason.CHANGED)
    }

    /**
     * Inside the caller's transaction, under the lock, just before message 1's writer is
     * registered: `true` where the account is still on this device, this device is still the one
     * watched, an active device of a shareable account with the key of the handshake
     * ([RecoverShower.refusal]), its person is still active, and the account holds exactly
     * [statements]: what message 1 carries.
     */
    @Suppress("ReturnCount") // Each way the state no longer lets message 1 go.
    private fun stillSends(
        database: Database,
        statements: Set<Id>,
        handshakeKey: PublicBytes,
        transaction: TransactionCallbacks,
    ): Boolean {
        val token = linkableToken(database, accountId) ?: return false
        val store = parts.storeOf(database, token, transaction)
        if (store.device == null || store.device != guard.device) return false
        if (store.person != guard.person || store.person !in activePeople(store)) return false
        val bytes = listOfNotNull(store.statementBytes(store.device))
        RecoverShower.refusal(parts.primitives, store.statements(), bytes, handshakeKey)?.let { refusal ->
            if (refusal == PairingFailure.BelowMinimum) guard.markTooOld()
            return false
        }
        return store.statements().statements.keys == statements
    }
}
