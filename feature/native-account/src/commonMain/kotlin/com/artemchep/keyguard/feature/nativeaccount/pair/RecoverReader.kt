package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.KEY_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSecrets
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.Recovery
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.codec.SigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.personSigningKey
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.PersonSigner
import com.artemchep.keyguard.feature.nativeaccount.write.StatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.statementBasis

/**
 * Flow 3 of a pairing, on the new device that read the code, with a recovery kit's code typed
 * in: N. A state machine with no I/O, as [InviteReader] is. The kit's code never goes into a
 * message.
 *
 * 1. [start] ends it where the code is not for flow 3; it checks that the showing device used
 *    the code's key in the handshake, and this device the X25519 half of its own `sessionKey`.
 * 2. Commit, Nonce, Reveal, the digits and Confirm, as in flows 1 and 2.
 * 3. It takes Statements messages, then Boxes messages, until `[1]`, and reads each object as it
 *    arrives: one that does not read ends it as [PairingFailure.Malformed], one larger than an
 *    object as [PairingFailure.TooLarge]; more than [statementsLimit] bytes or [countLimit]
 *    objects of either kind, counted apart, as [PairingFailure.TooLarge]. One of a later format
 *    is kept as bytes and judged by nothing.
 * 4. On `[1]`, by [AccountCheck.checkRecover], it judges the account as a device that joins
 *    does: the statements are one account's, `genesis` first ([PairingFailure.BadStatements]); the
 *    account is shareable ([PairingFailure.PrivateAccount]); and a `deviceAdd` of anyone in it
 *    that counts and is active holds the key the showing device used in the handshake
 *    ([PairingFailure.NotADevice]).
 * 5. It uses the first box that passes [RecoveryKit.recover].
 *    The signed account and person must match the statement that made the person.
 *    Both signatures must verify under its `signKey` and `pqSignKey`. The box opens
 *    under the code's box key with the signed ids as context. The recovered secrets
 *    must give both signing keys and the `sealKey`. If no box passes, a waiting box
 *    gives [PairingFailure.BelowMinimum], otherwise [PairingFailure.NothingToRecover].
 * 6. The person the box restores must be active by the statements taken
 *    ([PairingFailure.PersonNotActive]): a kit does not bring back a person the host removed.
 * 7. It signs its `deviceAdd`, with its label and platform, and the `n` and `prev` of a
 *    statement of that person by what it holds, naming in `prev` as many ids as let it fit an
 *    object ([PairingFailure.TooLarge] if it still does not, or where the label or the
 *    platform is over its limit): by the device's two keys, then by the person's recovered key, which
 *    [signingKeyOf] makes of the recovered seed. It sends `[2, deviceAdd]`
 *    and ends with [PairingEnd.Recovered], handed out once, all of which the caller stores
 *    before it sends.
 *
 * The kit's code is wiped when the pairing ends, whatever the end; the box key and what a box
 * opened to are wiped as soon as they are used, and the recovered secrets wherever the end
 * does not hand them out. A message of another type or number, out of turn, or twice ends it.
 * After its end, every step gives [PairingEnd.Over], or the same [PairingEnd.Failed]: nothing
 * to store or send.
 *
 * @param code the code it read, of purpose [PairingPurpose.Recover].
 * @param handshake what the handshake gave.
 * @param nonce the reader's nonce, 32 random bytes the caller draws.
 * @param device this device's keys.
 * @param kitCode the kit's code, 32 bytes, as `codec.RecoveryKit.codeOf` read it from paper: the
 * caller's, which the pairing wipes at its end, and the caller where it never ends.
 * @param signingKeyOf makes the [SigningKey] of an Ed25519 seed: the person's key, of the seed
 * the box gave, to sign the `deviceAdd` with. The module makes no signature of its own.
 */
@Suppress("LongParameterList", "TooManyFunctions") // What the flow needs of its caller; one function for each message.
class RecoverReader(
    private val primitives: Primitives,
    code: NativePairingCode,
    private val handshake: PairingHandshake,
    nonce: ByteArray,
    private val device: JoiningDevice,
    private val kitCode: ByteArray,
    private val signingKeyOf: (ByteArray) -> SigningKey,
    statementsLimit: Int = PAIRING_STATEMENTS_LIMIT,
    countLimit: Int = PAIRING_STATEMENTS_COUNT_LIMIT,
    statementStorage: PairingStorage? = null,
    boxStorage: PairingStorage? = null,
) : PairingMachine {
    private enum class State { AwaitStatements, AwaitBoxes }

    /** A box that passed the recovery kit checks: whose it is, and what it holds. */
    private class Found(
        val maker: Maker,
        val secrets: PersonSecrets,
    )

    private val confirmation = ReaderConfirmation(primitives, code, handshake, nonce)
    private val codec = Statements(primitives)
    private val writer = StatementWriter(primitives)
    private val kit = RecoveryKit(primitives)
    private val accounts = AccountCheck(primitives)

    private var state = State.AwaitStatements
    private val statements = PairingBatch(statementsLimit, countLimit, statementStorage, codec::read)
    private val boxes = PairingBatch(statementsLimit, countLimit, boxStorage, kit::readBox)

    /** A box it was handed waits: where none passes, this build is too old for the account. */
    private var boxWaits = false
    private var end: PairingEnd? = null

    init {
        require(nonce.size == KEY_SIZE) { "A nonce of the digits is 32 bytes." }
        require(kitCode.size == KEY_SIZE) { "A kit's code is $KEY_SIZE bytes." }
    }

    /** The first step: it checks the code's purpose and the handshake's keys, and sends nothing. */
    override fun start(): PairingStep {
        check(end == null) { "The pairing has ended." }
        return confirmation.start(PairingPurpose.Recover, device)?.let(::fail) ?: PairingStep()
    }

    /** The step for [input]. A successful end is handed out once. */
    override fun step(input: PairingInput): PairingStep {
        end?.let { return PairingStep(end = it) }
        return confirmation.step(input, ::fail, ::arrived)
    }

    private fun arrived(message: PairingMessage): PairingStep {
        val first = (message as? PairingMessage.Flow)?.takeIf { it.number == RecoverMessages.FIRST }
        return when {
            state == State.AwaitStatements && message is PairingMessage.Statements ->
                statements.take(message.statements, ::fail)

            message is PairingMessage.Boxes -> {
                state = State.AwaitBoxes
                boxes.take(message.boxes, ::fail)
            }

            first != null -> first(first)

            else -> fail(PairingFailure.OutOfTurn)
        }
    }

    /** Message 1: the account and its boxes are all there. The answer is this device's `deviceAdd`. */
    @Suppress("ReturnCount") // Each check of message 1 ends the pairing.
    private fun first(message: PairingMessage.Flow): PairingStep {
        if (message.items.isNotEmpty()) return fail(PairingFailure.Malformed)
        val checked = when (val check = accounts.checkRecover(statements.reads, handshake.peerKey)) {
            is AccountCheck.RecoverResult.Checked -> check
            is AccountCheck.RecoverResult.Failed -> return fail(check.failure)
        }
        val found = find(checked.makers)
            ?: return fail(if (boxWaits) PairingFailure.BelowMinimum else PairingFailure.NothingToRecover)
        var handed = false
        try {
            return signed(checked, found).also { handed = it.end is PairingEnd.Recovered }
        } finally {
            if (!handed) found.secrets.wipe()
        }
    }

    /** The first box, in the order they came, that passes the recovery kit checks, under the code. */
    private fun find(makers: Map<Id, Maker>): Found? = boxes.reads.firstNotNullOfOrNull { read ->
        if (read == Read.Waits) boxWaits = true
        val box = (read as? Read.Ok)?.value ?: return@firstNotNullOfOrNull null
        val maker = makers[box.fields.person] ?: return@firstNotNullOfOrNull null
        when (val recovery = kit.recover(kitCode, box, maker.statement)) {
            is Recovery.Recovered -> Found(maker, recovery.secrets)
            is Recovery.Refused -> null
            Recovery.Waits -> null.also { boxWaits = true }
        }
    }

    /** The person [found] restores is active: this device's `deviceAdd`, signed by the device and by the person. */
    @Suppress("ReturnCount") // Each check before signing ends the pairing.
    private fun signed(
        checked: AccountCheck.RecoverResult.Checked,
        found: Found,
    ): PairingStep {
        val person = found.maker.statement.id
        val account = checked.holdings.state
        if (account.people[person] != true) return fail(PairingFailure.PersonNotActive)
        val acct = checked.holdings.account.host
        val basis = statementBasis(checked.holdings.copy(person = person))
        val prev = writer.deviceAddPrev(acct, person, basis.n, basis.prev)
        if (!writer.deviceAddFits(acct, person, basis.n, prev, device)) return fail(PairingFailure.TooLarge)
        val minimum = account.minimumVersion
        val half = writer.deviceAddHalf(acct, person, basis.n, prev, device, minimum)
            ?: return fail(PairingFailure.BelowMinimum)
        val keys = found.maker.keys
        val seed = found.secrets.signingSeed
        val key = personSigningKey(primitives, seed, signingKeyOf(seed))
        val signer = PersonSigner(key, keys.signKey, keys.sealKey, keys.pqSignKey)
        val deviceAdd = writer.finishDeviceAdd(half, signer, minimum) ?: return fail(PairingFailure.BadSignature)
        val ended = PairingEnd.Recovered(
            account = acct,
            person = person,
            statements = PairingHistory(acct, statements.bytes, checked.checks),
            boxes = boxes.bytes,
            deviceAdd = deviceAdd,
            secrets = found.secrets,
        )
        // Handed out once: the machine keeps that it ended, and nothing secret.
        clear()
        end = PairingEnd.Over
        val second = PairingMessage.Flow(RecoverMessages.DEVICE_ADD, listOf(CborBytes(deviceAdd.bytes)))
        return PairingStep(send = listOf(PairingMessages.write(second)), end = ended)
    }

    private fun fail(failure: PairingFailure): PairingStep {
        val ended = PairingEnd.Failed(failure)
        clear()
        end = ended
        return PairingStep(end = ended)
    }

    /** The end: the kit's code is wiped, and nothing of the account is kept. */
    private fun clear() {
        kitCode.fill(0)
        statements.clear()
        boxes.clear()
    }
}
