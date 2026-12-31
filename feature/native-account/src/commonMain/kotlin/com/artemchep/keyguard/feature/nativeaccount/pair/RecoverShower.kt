package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.takeStatement
import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.KEY_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.Signatures
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.personKeys
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.FinishedStatement

/**
 * Flow 3 of a pairing, on the device that helps and shows the code: P, a device of anyone in the
 * account whose person agreed on its screen. A state machine with no I/O, as [InviteShower] is:
 * [start] it, then hand each [PairingInput] to [step], send what each step gives in order, and
 * do what it asks. Nothing secret passes through it: a box is sealed to its kit's code, which
 * never leaves the new device.
 *
 * 1. [start] ends it where the code is not for flow 3 ([PairingFailure.OtherPurpose]), or by
 *    [refusal]: the account is private ([PairingFailure.PrivateAccount]), this device is not an
 *    active device by [held] ([PairingFailure.NotADevice]), or the handshake's own key is not
 *    the X25519 half of the `sessionKey` in this device's own `deviceAdd`
 *    ([PairingFailure.WrongKey]). The caller asks [refusal] before it shows a code too. Else it
 *    sends Commit; on the reader's Nonce, Reveal, and asks to show the digits.
 * 2. Nothing moves before both confirmed; then it asks for what the device holds now
 *    ([PairingAsk.HeldNow]).
 * 3. [PairingInput.Held] brings the holdings, the bytes of the same statements and every
 *    recovery box the device holds, read again under the lock. They must be of the account and
 *    device at the start, start with the same `genesis`, and each read as a statement of this
 *    account, once, their ids exactly the statements the holdings hold; and the device must
 *    still pass [refusal] ([PairingFailure.StateChanged] otherwise). The statements, and apart
 *    the boxes, must fit the messages and the reader's limits ([PairingFailure.TooLarge]). It
 *    sends them in Statements and Boxes messages, then `[1]`.
 * 4. On `[2, deviceAdd]` it checks, by what it sent: the statement reads
 *    ([PairingFailure.Malformed], [PairingFailure.TooLarge] above an object; one of a later
 *    format is not taken, [PairingFailure.NotTaken]) as a `deviceAdd` of this account
 *    ([PairingFailure.NotAsGiven]); its keys are usable; the X25519 half of its `sessionKey` is
 *    the key the reader used in the handshake ([PairingFailure.WrongKey]); its `by` is a person
 *    active by those statements ([PairingFailure.PersonNotActive]); both signatures check, the
 *    person's under the `signKey` of the statement that made them ([PairingFailure.BadSignature]);
 *    and `account.takeStatement` takes it over those statements ([PairingFailure.NotTaken]). It
 *    ends with [PairingEnd.Added], which the caller stores: nothing fails after it.
 *
 * A message of another type or number, out of turn, or twice ends it with
 * [PairingFailure.OutOfTurn]. After its end, every step gives [PairingEnd.Over], or the same
 * [PairingEnd.Failed]: nothing to store or send. Nothing a peer sends makes it throw.
 *
 * @param code the code this device shows, of purpose [PairingPurpose.Recover].
 * @param handshake what the handshake gave; its own key is the code's.
 * @param nonce the shower's nonce, 32 random bytes the caller draws, owns and wipes.
 * @param held the statements this device holds when the pairing starts.
 * @param statements initial bytes, `genesis` first and including this device’s `deviceAdd`.
 */
@Suppress("LongParameterList") // What the flow needs of its caller.
class RecoverShower(
    private val primitives: Primitives,
    private val code: NativePairingCode,
    private val handshake: PairingHandshake,
    nonce: ByteArray,
    private val held: StatementsHeld,
    statements: List<ByteArray>,
) : PairingMachine {
    private enum class State { New, Confirming, AwaitHeld, AwaitDeviceAdd }

    /** What the device held when it sent message 1, by which message 2 is judged. */
    private class Sent(
        val held: StatementsHeld,
        val objects: List<StatementObject>,
    )

    private val confirmation = Confirmation(primitives, code, handshake, nonce, PairingRole.Member)
    private val codec = Statements(primitives)
    private val signatures = Signatures(primitives)

    private val atStart = statements.freeze()
    private val acct: Id = held.account.host
    private val genesis: PublicBytes

    private var state = State.New
    private var sent: Sent? = null
    private var end: PairingEnd? = null

    init {
        require(handshake.ownKey == code.showerKey) { "The showing device's handshake key is the code's." }
        require(nonce.size == KEY_SIZE) { "A nonce of the digits is 32 bytes." }
        genesis = codec.genesisOf(atStart, acct)
    }

    /** The first step: Commit, or the end where this device may not help (see the class). */
    @Suppress("ReturnCount") // Each check ends the pairing.
    override fun start(): PairingStep {
        check(state == State.New && end == null) { "The pairing has started." }
        if (code.purpose != PairingPurpose.Recover) return fail(PairingFailure.OtherPurpose)
        refusal(primitives, held, atStart.originals(), handshake.ownKey)?.let { return fail(it) }
        state = State.Confirming
        return confirmation.start(::fail)
    }

    /** The step for [input]. A successful end is handed out once. */
    override fun step(input: PairingInput): PairingStep {
        end?.let { return PairingStep(end = it) }
        return if (input is PairingInput.Held && state == State.AwaitHeld) {
            first(input)
        } else {
            confirmation.step(input, ::fail, ::arrived, ::proceed)
        }
    }

    private fun arrived(message: PairingMessage): PairingStep {
        val flow = message as? PairingMessage.Flow
        return when {
            state == State.AwaitDeviceAdd && flow?.number == RecoverMessages.DEVICE_ADD -> deviceAdd(flow)
            else -> fail(PairingFailure.OutOfTurn)
        }
    }

    private fun proceed(): PairingStep {
        state = State.AwaitHeld
        return PairingStep(ask = PairingAsk.HeldNow)
    }

    /** Message 1: the statements and boxes the device holds now, then `[1]`. */
    @Suppress("ReturnCount") // Each check ends the pairing.
    private fun first(input: PairingInput.Held): PairingStep {
        val now = input.held
        val statements = input.statements.freeze()
        val boxes = input.boxes.freeze()
        val same = now.account == held.account && now.device == held.device && statements.firstOrNull() == genesis
        if (!same) return fail(PairingFailure.StateChanged)
        if (!fitsPairing(statements) || !fitsPairing(boxes)) return fail(PairingFailure.TooLarge)
        val objects = readHeld(codec, acct, now, statements) ?: return fail(PairingFailure.StateChanged)
        freshRefusal(objects, now, handshake.ownKey, refusal(now))?.let { return fail(it) }
        sent = Sent(now, objects)
        state = State.AwaitDeviceAdd
        val messages = PairingMessages.statements(statements) + PairingMessages.boxes(boxes)
        val last = PairingMessage.Flow(RecoverMessages.FIRST, emptyList())
        return PairingStep(send = PairingMessages.sending(messages, last))
    }

    /** Message 2: the new device's `deviceAdd`, signed by it and by the person the kit restored. */
    @Suppress("ReturnCount", "CyclomaticComplexMethod") // Each check of message 2 ends the pairing.
    private fun deviceAdd(message: PairingMessage.Flow): PairingStep {
        val bytes = (message.items.singleOrNull() as? CborBytes)?.value ?: return fail(PairingFailure.Malformed)
        if (bytes.size > OBJECT_LIMIT) return fail(PairingFailure.TooLarge)
        val read = when (val statement = codec.read(bytes)) {
            is Read.Ok -> statement.value

            // The rule for a statement that arrives makes it wait: it is not taken.
            Read.Waits -> return fail(PairingFailure.NotTaken)

            is Read.Malformed -> return fail(PairingFailure.Malformed)
        }
        val fields = read.fields.kind as? DeviceAddFields
        if (fields == null || read.fields.common.acct != acct) return fail(PairingFailure.NotAsGiven)
        signatures.deviceKeyRefusal(read, handshake.peerKey)?.let { return fail(it) }
        val now = requireNotNull(sent)
        val holdings = now.held.asHoldings
        val keys = now.objects.firstOrNull { it.id == read.by }?.personKeys()?.publicKey
        if (keys == null || now.held.state.people[read.by] != true) {
            return fail(PairingFailure.PersonNotActive)
        }
        val checked = signatures.checkStatement(read, keys)
        if (!checked.person || !checked.device) return fail(PairingFailure.BadSignature)
        val statement = read.toStatement(checked)
        if (takeStatement(holdings, statement).answer != StatementAnswer.Take) return fail(PairingFailure.NotTaken)
        val ended = PairingEnd.Added(FinishedStatement(bytes, statement))
        end = PairingEnd.Over
        sent = null
        return PairingStep(end = ended)
    }

    private fun fail(failure: PairingFailure): PairingStep {
        val ended = PairingEnd.Failed(failure)
        end = ended
        sent = null
        return PairingStep(end = ended)
    }

    companion object {
        /**
         * Why [held]'s device may not help a kit with [ownKey], the X25519 key of the code it shows
         * and of its handshake, or null where it may: the account is private
         * ([PairingFailure.PrivateAccount]); the device is not an active device by [held]
         * ([PairingFailure.NotADevice]); or [ownKey] is not the X25519 half of the `sessionKey` in
         * the device's own `deviceAdd`, as [statements], the bytes of the statements of [held], hold
         * it ([PairingFailure.WrongKey]); or this build is below the account's minimum version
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

        private fun refusal(held: StatementsHeld): PairingFailure? = when {
            held.account.type != AccountType.Shareable -> PairingFailure.PrivateAccount
            !held.state.isActive(held.device) -> PairingFailure.NotADevice
            held.state.belowMinimum -> PairingFailure.BelowMinimum
            held.state.pendingCuts.isNotEmpty() -> PairingFailure.BadStatements
            else -> null
        }
    }
}

/** The numbers of flow 3's messages. */
internal object RecoverMessages {
    const val FIRST = 1uL
    const val DEVICE_ADD = 2uL
}
