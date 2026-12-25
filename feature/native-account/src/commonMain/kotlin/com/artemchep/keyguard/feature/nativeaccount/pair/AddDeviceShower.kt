package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.account.IMPLEMENTED_VERSION
import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.CborUInt
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.KEY_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.Labels
import com.artemchep.keyguard.feature.nativeaccount.codec.PERSON_SIGNATURE_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.Signatures
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementCommon
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.cborIds
import com.artemchep.keyguard.feature.nativeaccount.codec.personKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.signedObject
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.DeviceAddHalf
import com.artemchep.keyguard.feature.nativeaccount.write.StatementBasis
import com.artemchep.keyguard.feature.nativeaccount.write.StatementWriter

/**
 * Flow 1 of a pairing, on the device that has the account and shows the code: A. A state
 * machine with no I/O: [start] it, then hand each [PairingInput] to [step], send what each
 * step gives in order, and do what it asks.
 *
 * 1. It sends Commit; on the reader's Nonce, Reveal, and asks to show the digits.
 * 2. Nothing moves before both confirmed: it waits for the reader's Confirm and its own
 *    person's [PairingInput.DigitsConfirmed], in either order.
 * 3. It sends the account's statements in as many Statements messages as they need, then
 *    `[1, n, prev]`, naming in `prev` only as many ids as let the finished `deviceAdd` fit an
 *    object of 262,144 bytes, as the other writers of statements do.
 * 4. On `[2, body, deviceSig]` it checks that the body is a `deviceAdd` of this account and
 *    person with that `n` and `prev`, that its keys are usable, that the X25519 half of its
 *    `sessionKey` is the key the reader used in the handshake, and `deviceSig`, `PSign` under
 *    the body's `signKey` and `pqSignKey`. Then it asks for the app password.
 * 5. Given [PairingInput.PersonKeys], it checks them against the person's keys, signs the
 *    `deviceAdd`, seals the person's keys to the new device's `sessionKey`, sends
 *    `[3, deviceAdd, sealed]`, and ends with [PairingEnd.Added].
 *
 * A message of another type or number, or out of turn, ends it with
 * [PairingFailure.OutOfTurn]. After success, later steps give [PairingEnd.Over].
 *
 * @param code the code this device shows: its secret keys the digits, and is the caller's.
 * @param handshake what the handshake gave; its own key is the code's.
 * @param nonce the shower's nonce, 32 random bytes the caller draws, owns and wipes after
 * the end; it is secret until it is revealed.
 * @param statements the account's statements this device holds, as bytes, `genesis` first.
 * @param basis the `by`, `n` and `prev` of a new statement of the device's person, as
 * `write.statementBasis` gives them.
 * @param statementsLimit the most bytes of statements the reader takes; [PAIRING_STATEMENTS_LIMIT].
 * @param countLimit the most statements the reader takes; [PAIRING_STATEMENTS_COUNT_LIMIT].
 */
@Suppress("LongParameterList") // What the handshake gave, what it sends, and the reader's limits.
class AddDeviceShower(
    private val primitives: Primitives,
    private val code: NativePairingCode,
    private val handshake: PairingHandshake,
    nonce: ByteArray,
    statements: List<ByteArray>,
    private val basis: StatementBasis,
    private val statementsLimit: Int = PAIRING_STATEMENTS_LIMIT,
    private val countLimit: Int = PAIRING_STATEMENTS_COUNT_LIMIT,
) : PairingMachine {
    private enum class State { New, Confirming, AwaitSecond, AwaitPersonKeys }

    private val confirmation = ShowerConfirmation(primitives, code, handshake, nonce)
    private val codec = Statements(primitives)
    private val writer = StatementWriter(primitives)

    private val statements = statements.freeze()
    private val acct: Id
    private val signKey: PublicBytes
    private val sealKey: PublicBytes

    /** Of the basis's `prev`, the ids that let the new device's `deviceAdd` fit an object. */
    private val prev: List<Id>

    /** The account's minimum version, as the statements it was handed give it. */
    private val minimum: ULong

    private var state = State.New
    private var half: DeviceAddHalf? = null
    private var newSessionKey: PublicBytes? = null
    private var end: PairingEnd? = null

    init {
        require(code.purpose == PairingPurpose.AddDevice) { "Flow 1 adds an account to a device." }
        require(handshake.ownKey == code.showerKey) { "The showing device's handshake key is the code's." }
        require(nonce.size == KEY_SIZE) { "A nonce of the digits is 32 bytes." }
        val originals = this.statements.originals()
        val read = indexed(originals.size) { (codec.read(originals[it]) as? Read.Ok)?.value }
        val genesis = read.firstOrNull()
        require(genesis != null && genesis.fields.kind is GenesisFields) { "The statements start with genesis." }
        acct = genesis.id
        val keys = read.firstOrNull { it?.id == basis.by }?.personKeys()
        requireNotNull(keys) { "The statements hold the one that made the device's person." }
        signKey = keys.signKey
        sealKey = keys.sealKey
        prev = writer.deviceAddPrev(acct, basis.by, basis.n, basis.prev)
        minimum = minimumOf(primitives, read)
    }

    /**
     * The first step: Commit; or the end, where this build is below the account's minimum
     * version by the statements it was handed ([PairingFailure.BelowMinimum]): it helps no
     * pairing; or where those statements do not fit what a reader takes
     * ([PairingFailure.TooLarge]), so that none is sent to be refused. The caller
     * asks [refusal] before it shows a code too.
     */
    @Suppress("ReturnCount") // Each refusal ends the pairing before Commit.
    override fun start(): PairingStep {
        check(state == State.New && end == null) { "The pairing has started." }
        if (minimum > IMPLEMENTED_VERSION) return fail(PairingFailure.BelowMinimum)
        if (!fitsPairingSizes(statements.indices.map(statements::lengthAt), statementsLimit, countLimit)) {
            return fail(PairingFailure.TooLarge)
        }
        state = State.Confirming
        return confirmation.start()
    }

    /** The step for [input]. A successful end is handed out once. */
    override fun step(input: PairingInput): PairingStep {
        end?.let { return PairingStep(end = it) }
        return if (input is PairingInput.PersonKeys && state == State.AwaitPersonKeys) {
            third(input)
        } else {
            confirmation.step(input, ::fail, ::proceed, ::arrived)
        }
    }

    private fun arrived(message: PairingMessage): PairingStep = when {
        state == State.AwaitSecond && message is PairingMessage.Flow && message.number == AddDeviceMessages.SECOND ->
            second(message)

        else -> fail(PairingFailure.OutOfTurn)
    }

    private fun proceed(): PairingStep {
        state = State.AwaitSecond
        val first = PairingMessage.Flow(AddDeviceMessages.FIRST, listOf(CborUInt(basis.n), cborIds(prev)))
        return PairingStep(send = PairingMessages.sending(PairingMessages.statements(statements), first))
    }

    @Suppress("ReturnCount") // Each check of message 2 ends the pairing.
    private fun second(message: PairingMessage.Flow): PairingStep {
        val body = (message.items.getOrNull(0) as? CborBytes)?.value
        val signature = (message.items.getOrNull(1) as? CborBytes)?.value
        if (message.items.size != 2 || body == null || signature?.size != PERSON_SIGNATURE_SIZE) {
            return fail(PairingFailure.Malformed)
        }
        // Read as a statement with a stand-in for the person's signature, which reads no signature.
        val statement = signedObject(body, signature, STAND_IN)
        val read = (codec.read(statement) as? Read.Ok)?.value
        val fields = read?.fields?.kind as? DeviceAddFields ?: return fail(PairingFailure.NotAsGiven)
        // Written again of what was read: a label or a platform of another type or over its
        // limit reads as absent, so a body that holds one is not as given either.
        val given = codec.deviceAddBody(StatementCommon(acct, basis.by, basis.n, prev), fields)
        if (!given.contentEquals(body)) return fail(PairingFailure.NotAsGiven)
        Signatures(primitives).deviceKeyRefusal(read, handshake.peerKey)?.let { return fail(it) }
        if (!primitives.verifyPerson(fields.publicKey, Labels.SIG_DEVICE_ADD, body, PublicBytes(signature))) {
            return fail(PairingFailure.BadSignature)
        }
        half = DeviceAddHalf(body, PublicBytes(signature))
        newSessionKey = fields.sessionKey
        state = State.AwaitPersonKeys
        return PairingStep(ask = PairingAsk.AppPassword)
    }

    @Suppress("ReturnCount") // Each check of the person's keys ends the pairing.
    private fun third(input: PairingInput.PersonKeys): PairingStep {
        val crypto = primitives.crypto
        val fits = input.signer.signKey == signKey &&
            input.signingSeed.size == KEY_SIZE && input.sealingSecret.size == KEY_SIZE &&
            PublicBytes(crypto.ed25519PublicKey(input.signingSeed)) == signKey &&
            SealingKeys.publicKeyOf(primitives, input.sealingSecret) == sealKey
        if (!fits) return fail(PairingFailure.WrongPersonKeys)
        val finished = writer.finishDeviceAdd(requireNotNull(half), input.signer, minimum)
            ?: return fail(PairingFailure.BadSignature)
        val deviceAdd = finished.statement.id
        val plaintext = personKeysPlaintext(input.signingSeed, input.sealingSecret)
        val sealed = try {
            primitives.seal(
                publicKey = requireNotNull(newSessionKey),
                label = Labels.PERSON_KEYS,
                context = personKeysContext(acct, basis.by, deviceAdd, handshake.hh),
                plaintext = plaintext,
            )
        } finally {
            plaintext.fill(0)
        }
        val third = PairingMessage.Flow(AddDeviceMessages.THIRD, listOf(CborBytes(finished.bytes), CborBytes(sealed)))
        val ended = PairingEnd.Added(finished)
        end = PairingEnd.Over
        return PairingStep(send = listOf(write(third)), end = ended)
    }

    private fun fail(failure: PairingFailure): PairingStep {
        val ended = PairingEnd.Failed(failure)
        end = ended
        half = null
        return PairingStep(end = ended)
    }

    private fun write(message: PairingMessage) = PairingMessages.write(message)

    companion object {
        private val STAND_IN = ByteArray(PERSON_SIGNATURE_SIZE)

        /**
         * Why the device of [held] cannot show a code, or null if it can. The build may be
         * below the minimum version ([PairingFailure.BelowMinimum]) or a removal may still
         * need cut pages ([PairingFailure.BadStatements]). Check before showing a code.
         */
        fun refusal(held: StatementsHeld): PairingFailure? = when {
            held.state.belowMinimum -> PairingFailure.BelowMinimum
            held.state.pendingCuts.isNotEmpty() -> PairingFailure.BadStatements
            else -> null
        }

        /**
         * [refusal] of [held], or, where it has none, [PairingFailure.TooLarge] where
         * [statements], the bytes of the statements of [held] it would send, do not fit what a
         * reader takes: at most [statementsLimit] bytes and [countLimit]
         * statements, as [AddDeviceShower] takes them. The caller asks it before it shows a code.
         */
        fun refusal(
            held: StatementsHeld,
            statements: List<ByteArray>,
            statementsLimit: Int = PAIRING_STATEMENTS_LIMIT,
            countLimit: Int = PAIRING_STATEMENTS_COUNT_LIMIT,
        ): PairingFailure? = refusal(held) ?: PairingFailure.TooLarge.takeUnless {
            val sizes = if (statements is PairingSnapshot) {
                statements.indices.map(statements::length)
            } else {
                statements.map { it.size }
            }
            fitsPairingSizes(sizes, statementsLimit, countLimit)
        }
    }
}

/** The numbers of flow 1's messages. */
internal object AddDeviceMessages {
    const val FIRST = 1uL
    const val SECOND = 2uL
    const val THIRD = 3uL
}
