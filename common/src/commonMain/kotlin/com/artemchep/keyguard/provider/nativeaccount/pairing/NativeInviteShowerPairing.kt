package com.artemchep.keyguard.provider.nativeaccount.pairing

import app.cash.sqldelight.TransactionCallbacks
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.InviteShower
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingEnd
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingFailure
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingHandshake
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingInput
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingMachine
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.nativeaccount.write.PersonSigner
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativePersonSigningKey
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSigned
import com.artemchep.keyguard.provider.nativeaccount.link.linkableToken
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeRemovals
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeShowerInputs
import com.artemchep.keyguard.provider.nativeaccount.sync.activePeople
import kotlinx.coroutines.CoroutineScope

/** The most bytes of a name, as UTF-8; the module keeps its own constant internal. */
internal const val NATIVE_PERSON_NAME_LIMIT = 256

/**
 * The host's device that invites a person into the shareable account [accountId], as
 * [NativeAddDeviceMemberPairing] adds a device: only an active device of the host shows the code
 * (`InviteShower.refusal`, asked before a code is made); the code names the invitation's
 * purpose, this device's handshake key, the account's relay, and an expiry
 * [NativePairingTimings.inviteLifetimeMs] away; the first completed handshake in its room uses
 * it up; then `InviteShower` step by step.
 *
 * When the module asks, the app [password] is asked for outside the lock and opens the person's
 * signing seed. Under the lock the account's statements are read again and handed to the module,
 * which signs the `personAdd` for that state or ends the pairing where it no longer may; the
 * `personAdd` and its name record are taken through the host's signer (`NativeHostSigner`), with
 * a rebuild, in that one transaction, before message 3 is sent. The invitee's first `deviceAdd`,
 * message 4, is then taken as the device that adds a device takes the new one's, or found held
 * already with its device active, and the account's link is told; where it is not taken, nothing
 * of it is kept.
 *
 * Message 3 starts only from a hold of the lock in which the account is still on this device,
 * this device is still an active device of its host, the person just added is still active, and
 * the account's statements are exactly those it sends and the `personAdd`; its writer is
 * registered in that same hold. From then on, a removal of the person it added or of this device,
 * taken anywhere, and the removal of the account from this vault ([NativePairingGuard])
 * cancel the job that writes it; whoever took the removal waits for that
 * job to be over. The seed is wiped on every way out.
 */
internal class NativeInviteShowerPairing(
    parts: NativePairingParts,
    scope: CoroutineScope,
    accountId: String,
    private val name: String,
    peerLabel: String,
    private val onJoined: (Id) -> Unit = {},
    password: NativePairApproval,
) : NativeSigningPairing(parts, scope, accountId, peerLabel, PairingPurpose.Invite, password) {
    private var invitedPerson: Id? = null

    override suspend fun run(): EnrollmentStep {
        if (name.encodeToByteArray().size > NATIVE_PERSON_NAME_LIMIT) return failedStep(KeyguardPairingError.FAILED)
        val result = super.run()
        // Only message 4 confirms the guest has joined. A local personAdd alone does not.
        if (result is EnrollmentStep.Done) invitedPerson?.let(onJoined)
        return result
    }

    override fun refusal(inputs: NativeShowerInputs): EnrollmentStep? {
        InviteShower.refusal(parts.primitives, inputs.held, inputs.statements, inputs.handshakeKey)
            ?.let { return it.toStep() }
        return if (guard.tooOld) PairingFailure.BelowMinimum.toStep() else null
    }

    override fun machine(
        inputs: NativeShowerInputs,
        code: NativePairingCode,
        handshake: PairingHandshake,
        nonce: ByteArray,
    ) = InviteShower(
        primitives = parts.primitives,
        code = code,
        handshake = handshake,
        nonce = nonce,
        held = inputs.held,
        statements = inputs.statements,
        name = name,
    )

    /**
     * Message 3 did not go: a removal was taken, this build is below the account's minimum, or
     * the account's state is no longer the one signed for.
     */
    override fun notSent(): EnrollmentStep = when {
        guard.removed -> failedStep(NativePairingException.Reason.PERSON_REMOVED)
        guard.tooOld -> PairingFailure.BelowMinimum.toStep()
        else -> failedStep(NativePairingException.Reason.CHANGED)
    }

    /**
     * Reads the account's statements again, under the lock, and hands them to the module with
     * the host's key: it signs the `personAdd` for that state, or ends the pairing where the state
     * no longer lets it. What it signed is taken here, with its name record, before it is sent.
     */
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
        val keys = store.personKeys(store.person)
            ?: return Signing.Stop(failedStep(NativePairingException.Reason.NOT_HOST))
        if (PublicBytes(parts.crypto.ed25519PublicKey(seed)) != keys.signKey) return Signing.WrongPassword
        database.checkPairingCapacity(accountId, purpose)
        val statements = stages.statements(store)
        val before = store.statements().statements.keys
        val step = machine.step(
            PairingInput.Signer(
                signer = PersonSigner(
                    nativePersonSigningKey(parts.primitives, seed),
                    keys.signKey,
                    keys.sealKey,
                    keys.pqSignKey,
                ),
                held = store.statements(),
                statements = statements,
            ),
        )
        val named = step.store
            ?: return Signing.Stop(
                (step.end as? PairingEnd.Failed)?.failure?.toStep() ?: failedStep(KeyguardPairingError.FAILED),
            )
        val person = named.statement.statement.id
        invitedPerson = person
        // From here on, a removal of the person or of this device is heard: it is known before the store.
        guard.watch(device = store.device, person = person)
        val signed = NativeSigned(named.statement, nameRecord = named.nameRecord)
        // Stored before it is sent.
        val now = parts.clock.now()
        if (!parts.hostSigner.takeAndRebuild(database, store, signed, now)) {
            return Signing.Stop(failedStep(NativePairingException.Reason.REFUSED))
        }
        // Read again: the store above was read before the statement was taken.
        taking.statementsTaken(database, parts.storeOf(database, token, transaction), now)
        val expected = before + person
        return Signing.Stored(step.send, expected)
    }

    /**
     * The `personAdd` is stored: the link is told, and message 3 goes where [stillSends] finds,
     * under the lock, that it still may; its writer is registered in that same hold, so that a
     * removal taken after it finds the writer, cancels it and waits for it.
     */
    override suspend fun sent(
        wire: NativePairingWire,
        stored: Signing.Stored,
        handshakeKey: PublicBytes,
    ): EnrollmentStep? {
        parts.changed.changed(accountId)
        val sent = guard.send(wire, stored.send) { register ->
            parts.locked { database ->
                database.transactionWithResult {
                    stillSends(database, stored.statements, handshakeKey, this) && register()
                }
            }
        }
        // After message 3 the host waits for the first device of the invitee.
        return if (sent) null else notSent()
    }

    /**
     * Inside the caller's transaction, under the lock, just before message 3's writer is
     * registered: `true` where the account is still on this device, this device is still an
     * active device of its host with the key of the handshake ([InviteShower.refusal]), the person
     * the invitation added is still active, and the account holds exactly [statements]: what
     * message 3 carries, and the `personAdd`. Where it holds any other, nothing is sent.
     */
    @Suppress("ReturnCount") // Each way the state no longer lets message 3 go.
    private fun stillSends(
        database: Database,
        statements: Set<Id>,
        handshakeKey: PublicBytes,
        transaction: TransactionCallbacks,
    ): Boolean {
        val token = linkableToken(database, accountId) ?: return false
        val store = parts.storeOf(database, token, transaction)
        val person = guard.person ?: return false
        if (store.device == null || store.device != guard.device) return false
        val bytes = listOfNotNull(store.statementBytes(store.device))
        InviteShower.refusal(parts.primitives, store.statements(), bytes, handshakeKey)?.let { refusal ->
            if (refusal == PairingFailure.BelowMinimum) guard.markTooOld()
            return false
        }
        if (person !in activePeople(store)) return false
        return store.statements().statements.keys == statements
    }
}
