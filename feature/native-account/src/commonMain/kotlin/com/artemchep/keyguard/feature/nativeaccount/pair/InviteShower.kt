package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.KEY_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.NAME_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.PERSON_SIGNATURE_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.Signatures
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.nameFits
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.FinishedStatement
import com.artemchep.keyguard.feature.nativeaccount.write.HostStatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.Invitee
import com.artemchep.keyguard.feature.nativeaccount.write.Signed
import com.artemchep.keyguard.feature.nativeaccount.write.StatementRefusal
import com.artemchep.keyguard.feature.nativeaccount.write.hostKindRefusal

/**
 * Flow 2 of a pairing, on the host's device that shows the code: H. A state machine with no
 * I/O, as [AddDeviceMember] is: [start] it, then hand each [PairingInput] to [step], send what
 * each step gives in order, and do what it asks. It never holds, asks for or is sent a secret
 * of the invitee's.
 *
 * 1. [start] ends it where the code is not for flow 2 ([PairingFailure.OtherPurpose]), or by
 *    [refusal]: the account is private ([PairingFailure.PrivateAccount]), this device is not an
 *    active device of the host by [held] ([PairingFailure.NotHost]), or the handshake's own key
 *    is not the X25519 half of the `sessionKey` in this device's own `deviceAdd`
 *    ([PairingFailure.WrongKey]). The caller asks [refusal] before it shows a code too. Else it
 *    sends Commit; on the reader's Nonce, Reveal, and asks to show the digits.
 * 2. Nothing moves before both confirmed; then it sends `[1, genesis]`.
 * 3. On `[2, signKey, sealKey, kit, pqSignKey, sig]` it checks that both public keys are usable and
 *    `kit` and `pqSignKey` are 32 bytes each, then `sig`, strictly, under `signKey`, over this
 *    account and this handshake's `hh`. Then it asks for the app password.
 * 4. [PairingInput.Signer] brings the host's key and the statements as the device holds them
 *    after password entry. Read the holdings and statement bytes again under the lock. The bytes
 *    are the state: they must start with the same `genesis`, fit the Statements messages and
 *    the reader's limits ([PairingFailure.TooLarge] otherwise), and each read as a statement
 *    of this account, each once, their ids exactly the statements the holdings hold. The
 *    device must be the device at the start, by its id, and still pass [refusal], its own
 *    `deviceAdd` found in those bytes. A state that no longer lets it sign ends it with
 *    [PairingFailure.StateChanged]. Only then it signs `personAdd`, for that state, with the
 *    keys, kit and `pqSignKey` exactly as message 2 gave them and the [name] its person typed, through
 *    [HostStatementWriter.personAdd], which checks the key against `genesis`
 *    ([PairingFailure.WrongPersonKeys]). The step hands the statement and its name record out
 *    in [PairingStep.store], to be stored before what the step sends: those same bytes in
 *    Statements messages, then `[3, personAdd, name record]`. Nothing fails after it signed.
 * 5. On `[4, deviceAdd]` it checks that the statement reads ([PairingFailure.Malformed], or
 *    [PairingFailure.TooLarge] above an object) as a `deviceAdd` of this account, its `by` the
 *    person it just added, that its keys are usable, that the X25519 half of its `sessionKey`
 *    is the key the reader used in the handshake, and both signatures, the person's under the
 *    `signKey` of message 2. It ends with [PairingEnd.Added].
 *
 * A message of another type or number, out of turn, or twice ends it with
 * [PairingFailure.OutOfTurn]. After its end, every step gives [PairingEnd.Over], or the same
 * [PairingEnd.Failed]: nothing to store or send. Nothing a peer sends makes it throw.
 *
 * @param code the code this device shows, of purpose [PairingPurpose.Invite].
 * @param handshake what the handshake gave; its own key is the code's.
 * @param nonce the shower's nonce, 32 random bytes the caller draws, owns and wipes.
 * @param held the statements this device holds when the pairing starts.
 * @param statements initial bytes, `genesis` first and including this device’s `deviceAdd`.
 * @param name the name the host's person typed for the invitee, at most 256 bytes as UTF-8.
 */
@Suppress("LongParameterList") // What the flow needs of its caller.
class InviteShower(
    private val primitives: Primitives,
    private val code: NativePairingCode,
    private val handshake: PairingHandshake,
    nonce: ByteArray,
    private val held: StatementsHeld,
    statements: List<ByteArray>,
    private val name: String,
) : PairingMachine {
    private enum class State { New, Confirming, AwaitJoin, AwaitSigner, AwaitDeviceAdd }

    private val confirmation = Confirmation(primitives, code, handshake, nonce, PairingRole.Member)
    private val codec = Statements(primitives)
    private val joins = JoinSignatures(primitives)
    private val hosts = HostStatementWriter(primitives)

    private val atStart = statements.freeze()
    private val acct: Id = held.account.host
    private val genesis: PublicBytes

    private var state = State.New
    private var invitee: Invitee? = null
    private var person: Id? = null
    private var end: PairingEnd? = null

    init {
        require(handshake.ownKey == code.showerKey) { "The showing device's handshake key is the code's." }
        require(nonce.size == KEY_SIZE) { "A nonce of the digits is 32 bytes." }
        require(nameFits(name)) { "A name is at most $NAME_LIMIT bytes." }
        genesis = codec.genesisOf(atStart, acct)
    }

    /** The first step: Commit, or the end where this device may not invite (see the class). */
    @Suppress("ReturnCount") // Each check ends the pairing.
    override fun start(): PairingStep {
        check(state == State.New && end == null) { "The pairing has started." }
        if (code.purpose != PairingPurpose.Invite) return fail(PairingFailure.OtherPurpose)
        refusal(primitives, held, atStart.originals(), handshake.ownKey)?.let { return fail(it) }
        state = State.Confirming
        return confirmation.start(::fail)
    }

    /** The step for [input]. A successful end is handed out once. */
    override fun step(input: PairingInput): PairingStep {
        end?.let { return PairingStep(end = it) }
        return if (input is PairingInput.Signer && state == State.AwaitSigner) {
            sign(input)
        } else {
            confirmation.step(input, ::fail, ::arrived, ::proceed)
        }
    }

    private fun arrived(message: PairingMessage): PairingStep {
        val flow = message as? PairingMessage.Flow
        return when {
            state == State.AwaitJoin && flow?.number == InviteMessages.JOIN -> join(flow)
            state == State.AwaitDeviceAdd && flow?.number == InviteMessages.DEVICE_ADD -> deviceAdd(flow)
            else -> fail(PairingFailure.OutOfTurn)
        }
    }

    private fun proceed(): PairingStep {
        state = State.AwaitJoin
        val first = PairingMessage.Flow(InviteMessages.GENESIS, listOf(CborBytes(genesis.toByteArray())))
        return PairingStep(send = listOf(write(first)))
    }

    /** Message 2: the invitee's public keys, its kit's commitment, and its signature over this handshake. */
    @Suppress("ReturnCount") // Each check of message 2 ends the pairing.
    private fun join(message: PairingMessage.Flow): PairingStep {
        val items = message.items.mapNotNull { (it as? CborBytes)?.value }
        val signature = items.getOrNull(JOIN_SIGNATURE)
        if (message.items.size != JOIN_ITEMS || items.size != JOIN_ITEMS || signature?.size != PERSON_SIGNATURE_SIZE) {
            return fail(PairingFailure.Malformed)
        }
        val given = Invitee(PublicBytes(items[0]), PublicBytes(items[1]), PublicBytes(items[2]), PublicBytes(items[3]))
        if (!hosts.isUsable(given)) return fail(PairingFailure.UnusableKey)
        if (!joins.check(acct, handshake.hh, given, PublicBytes(signature))) return fail(PairingFailure.BadSignature)
        invitee = given
        state = State.AwaitSigner
        return PairingStep(ask = PairingAsk.AppPassword)
    }

    /**
     * The host's key signs the `personAdd` for the state [input] brings; it is handed out to be
     * stored before message 3 goes. Everything that can fail is done before it signs.
     */
    @Suppress("ReturnCount") // Each check ends the pairing.
    private fun sign(input: PairingInput.Signer): PairingStep {
        val now = input.held
        val sent = input.statements.freeze()
        val same = now.account == held.account && now.device == held.device && sent.firstOrNull() == genesis
        if (!same) return fail(PairingFailure.StateChanged)
        if (!fitsPairing(sent)) return fail(PairingFailure.TooLarge)
        val objects = readHeld(codec, acct, now, sent) ?: return fail(PairingFailure.StateChanged)
        freshRefusal(objects, now, handshake.ownKey, refusal(now))?.let { return fail(it) }
        val messages = PairingMessages.statements(sent)
        val signed = hosts.personAdd(now, requireNotNull(invitee), name, input.signer, genesis.toByteArray())
        val named = when (signed) {
            is Signed.Done -> signed.value
            is Signed.Refused -> return fail(failureOf(signed.reason))
        }
        person = named.statement.statement.id
        state = State.AwaitDeviceAdd
        val third = PairingMessage.Flow(
            InviteMessages.PERSON_ADD,
            listOf(CborBytes(named.statement.bytes), CborBytes(named.nameRecord)),
        )
        return PairingStep(send = PairingMessages.sending(messages, third), store = named)
    }

    /** Message 4: the invitee's first `deviceAdd`. */
    @Suppress("ReturnCount") // Each check of message 4 ends the pairing.
    private fun deviceAdd(message: PairingMessage.Flow): PairingStep {
        val bytes = (message.items.singleOrNull() as? CborBytes)?.value ?: return fail(PairingFailure.Malformed)
        if (bytes.size > OBJECT_LIMIT) return fail(PairingFailure.TooLarge)
        val read = when (val statement = codec.read(bytes)) {
            is Read.Ok -> statement.value
            Read.Waits -> return fail(PairingFailure.NotAsGiven)
            is Read.Malformed -> return fail(PairingFailure.Malformed)
        }
        val fields = read.fields.kind as? DeviceAddFields
        val added = requireNotNull(person)
        if (fields == null || read.fields.common.acct != acct || read.by != added) {
            return fail(PairingFailure.NotAsGiven)
        }
        val signatures = Signatures(primitives)
        signatures.deviceKeyRefusal(read, handshake.peerKey)?.let { return fail(it) }
        val checked = signatures.checkStatement(read, requireNotNull(invitee).publicKey)
        if (!checked.person || !checked.device) return fail(PairingFailure.BadSignature)
        val ended = PairingEnd.Added(FinishedStatement(bytes, read.toStatement(checked)))
        end = PairingEnd.Over
        return PairingStep(end = ended)
    }

    private fun fail(failure: PairingFailure): PairingStep {
        val ended = PairingEnd.Failed(failure)
        end = ended
        invitee = null
        return PairingStep(end = ended)
    }

    private fun write(message: PairingMessage) = PairingMessages.write(message)

    companion object {
        /** Message 2's places: `signKey`, `sealKey`, `kit`, `pqSignKey`, `sig`. */
        private const val JOIN_ITEMS = 5
        private const val JOIN_SIGNATURE = 4

        /**
         * Why [held]'s device may not invite with [ownKey], the X25519 key of the code it shows and
         * of its handshake, or null where it may: the account is private
         * ([PairingFailure.PrivateAccount]); the device is not an active device of the host
         * ([PairingFailure.NotHost]); or [ownKey] is not the X25519 half of the `sessionKey` in the
         * device's own `deviceAdd`, as [statements], the bytes of the statements of [held], hold it
         * ([PairingFailure.WrongKey]); or this build is below the account's minimum version
         * ([PairingFailure.BelowMinimum]). A removal still missing cut pages also prevents pairing
         * ([PairingFailure.BadStatements]).
         */
        fun refusal(
            primitives: Primitives,
            held: StatementsHeld,
            statements: List<ByteArray>,
            ownKey: PublicBytes,
        ): PairingFailure? = refusal(held)
            ?: PairingFailure.WrongKey.takeIf { ownSessionKey(primitives, held, statements) != ownKey }

        private fun refusal(held: StatementsHeld): PairingFailure? = when (hostKindRefusal(held, inPrivate = false)) {
            null -> PairingFailure.BadStatements.takeIf { held.state.pendingCuts.isNotEmpty() }
            StatementRefusal.BelowMinimum -> PairingFailure.BelowMinimum
            StatementRefusal.PrivateAccount -> PairingFailure.PrivateAccount
            else -> PairingFailure.NotHost
        }

        /** What a refusal of the writer, which signed nothing, ends the pairing with. */
        private fun failureOf(refusal: StatementRefusal): PairingFailure = when (refusal) {
            StatementRefusal.UnusableKey -> PairingFailure.UnusableKey

            StatementRefusal.TooLarge -> PairingFailure.TooLarge

            StatementRefusal.BelowMinimum -> PairingFailure.BelowMinimum

            StatementRefusal.SignerNotHost,
            StatementRefusal.PersonKeyUnknown,
            -> PairingFailure.WrongPersonKeys

            else -> PairingFailure.StateChanged
        }
    }
}
