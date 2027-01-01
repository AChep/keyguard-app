package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.KEY_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.Labels
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSecrets
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.Signatures
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.pqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.DeviceAddHalf
import com.artemchep.keyguard.feature.nativeaccount.write.FinishedStatement
import com.artemchep.keyguard.feature.nativeaccount.write.StatementWriter

/**
 * The device a pairing adds an account to, its keys made before it pairs.
 *
 * @property signKey the device's Ed25519 public key.
 * @property sessionKeys its session keys, `SealingKeys.of` of its session secret: the caller's,
 * which wipes them after the end. Its `sessionKey` is their public key.
 * @property pqSignKey the device's ML-DSA-65 public key, of its signing seed
 * ([com.artemchep.keyguard.feature.nativeaccount.codec.devicePqSignKeyOf]).
 * @property key signs the `deviceSig` of its `deviceAdd` with both of the device's keys, `PSign`
 * ([com.artemchep.keyguard.feature.nativeaccount.codec.deviceSigningKey]).
 * @property label what its `deviceAdd` calls it, at most 256 bytes as UTF-8; null for none.
 * @property platform what its `deviceAdd` says it runs on, at most 32 bytes; null for none.
 */
class JoiningDevice(
    val signKey: PublicBytes,
    val sessionKeys: SealingKeys,
    val pqSignKey: PublicBytes,
    val key: PersonSigningKey,
    val label: String? = null,
    val platform: String? = null,
) {
    override fun toString(): String = "JoiningDevice(signKey=$signKey)"
}

/** [StatementWriter.deviceAddFits] for [device]: its keys, its label and its platform. */
internal fun StatementWriter.deviceAddFits(
    acct: Id,
    by: Id,
    n: ULong,
    prev: List<Id>,
    device: JoiningDevice,
): Boolean = deviceAddFits(
    acct, by, n, prev, device.signKey, device.sessionKeys.publicKey, device.pqSignKey, device.label, device.platform,
)

/** [StatementWriter.deviceAddHalf] for [device]: its keys, its label and its platform, signed by its two keys. */
@Suppress("LongParameterList") // The fields of the body, the device, and the minimum.
internal fun StatementWriter.deviceAddHalf(
    acct: Id,
    by: Id,
    n: ULong,
    prev: List<Id>,
    device: JoiningDevice,
    minimum: ULong,
): DeviceAddHalf? = deviceAddHalf(
    acct = acct,
    by = by,
    n = n,
    prev = prev,
    signKey = device.signKey,
    sessionKey = device.sessionKeys.publicKey,
    pqSignKey = device.pqSignKey,
    device = device.key,
    minimum = minimum,
    label = device.label,
    platform = device.platform,
)

/**
 * Flow 1 of a pairing, on the new device, which is added to the account: B. A state machine with
 * no I/O, as [AddDeviceMember] is.
 *
 * It reads the existing device's code with [PairingPurpose.AddDevice], and shows its own with
 * [PairingPurpose.Join].
 *
 * 1. [start] checks that the device that shows the code used the code's key in the handshake, and
 *    this device the X25519 half of its own `sessionKey`. Where this device shows the code, both
 *    are its own key.
 * 2. With the other side it agrees on the digits, and asks to show them. Once its person
 *    confirmed, it sends Confirm. Nothing may arrive in between: the existing device sends
 *    nothing of the account until both confirmed.
 * 3. It takes Statements messages, up to [PAIRING_STATEMENTS_LIMIT] bytes and
 *    [PAIRING_STATEMENTS_COUNT_LIMIT] statements, each of 1 to 262,144 bytes, until message 1
 *    ([AddDeviceFirst]), and reads each statement as it arrives: one that does not read ends
 *    it with [PairingFailure.BadStatements] there, and one that waits is kept until message 1.
 *    Then it checks the statements: each carries usable keys, `genesis`
 *    comes first and the others are of its account, every signature checks, and by the
 *    account's rules the `deviceAdd` that holds the key the existing device used in the
 *    handshake counts and is active. A statement that waits, or a minimum version above this
 *    build, ends it with [PairingFailure.BelowMinimum] before it signs anything.
 *    The `by` of that `deviceAdd` identifies the person. This device builds its
 *    `deviceAdd` body with its `signKey`, `sessionKey` and `pqSignKey`, its label and platform,
 *    and the given `n` and `prev`; where the statement, both signatures on it, would not fit
 *    262,144 bytes, or the label or the platform is over its limit, it ends with
 *    [PairingFailure.TooLarge], else it signs it with both of its signing keys.
 * 4. With [PairingPurpose.Join] it asks its caller to accept the account and its relay settings
 *    ([PairingAsk.AcceptAccount]), which no code told it, and waits for
 *    [PairingInput.AccountAccepted]. Nothing may arrive meanwhile. A caller that refuses ends
 *    the pairing, and the existing device signs nothing.
 * 5. It sends `[2, body, deviceSig]`.
 * 6. On `[3, deviceAdd, sealed]` it checks that the statement is the body and signature it
 *    sent, signed by the person; opens the seal for this account, person, `deviceAdd` and
 *    `hh`; and checks both secrets against the person's `signKey`, `pqSignKey` and `sealKey`. It ends with
 *    [PairingEnd.Joined], handed out once: every later step gives [PairingEnd.Over].
 *
 * @param code the code it read or shows.
 * @param handshake what the handshake gave.
 * @param nonce this side's nonce, 32 random bytes the caller draws, owns and wipes after the end;
 * where this device shows the code, it is secret until it is revealed.
 * @param device this device's keys.
 */
@Suppress("LongParameterList") // Flow inputs and optional storage.
class AddDeviceJoiner(
    private val primitives: Primitives,
    private val code: NativePairingCode,
    private val handshake: PairingHandshake,
    nonce: ByteArray,
    private val device: JoiningDevice,
    statementsLimit: Int = PAIRING_STATEMENTS_LIMIT,
    countLimit: Int = PAIRING_STATEMENTS_COUNT_LIMIT,
    statementStorage: PairingStorage? = null,
) : PairingMachine {
    private enum class State { AwaitFirst, AwaitAccepted, AwaitThird }

    private val confirmation = Confirmation(primitives, code, handshake, nonce, PairingRole.Joiner)
    private val codec = Statements(primitives)
    private val writer = StatementWriter(primitives)
    private val accounts = AccountCheck(primitives)

    private var state = State.AwaitFirst
    private val statements = PairingBatch(statementsLimit, countLimit, statementStorage, codec::read)
    private var account: CheckedAccount? = null
    private var relay: PairingRelay? = null
    private var half: DeviceAddHalf? = null
    private var end: PairingEnd? = null

    /** How many statements it holds read: none from message 1 on. */
    internal val readsHeld: Int get() = statements.held

    init {
        require(code.purpose.isAddDevice) { "Flow 1 adds an account to a device." }
        require(nonce.size == KEY_SIZE) { "A nonce of the digits is 32 bytes." }
    }

    /** The first step: it checks the handshake's keys, and sends Commit where it shows the code. */
    override fun start(): PairingStep {
        check(end == null) { "The pairing has ended." }
        return confirmation.start(code.purpose, device, ::fail)
    }

    /** The step for [input]. A successful end is handed out once. */
    override fun step(input: PairingInput): PairingStep {
        end?.let { return PairingStep(end = it) }
        return if (input == PairingInput.AccountAccepted && state == State.AwaitAccepted) {
            second()
        } else {
            confirmation.step(input, ::fail, ::arrived)
        }
    }

    private fun arrived(message: PairingMessage): PairingStep = when {
        state == State.AwaitFirst && message is PairingMessage.Statements ->
            statements.take(message.statements) { fail(PairingFailure.BadStatements) }

        state == State.AwaitFirst && message is PairingMessage.Flow && message.number == AddDeviceMessages.FIRST ->
            first(message)

        state == State.AwaitThird && message is PairingMessage.Flow && message.number == AddDeviceMessages.THIRD ->
            third(message)

        else -> fail(PairingFailure.OutOfTurn)
    }

    @Suppress("ReturnCount") // Each check of message 1 ends the pairing.
    private fun first(message: PairingMessage.Flow): PairingStep {
        val given = AddDeviceFirst.read(message.items, code.purpose) ?: return fail(PairingFailure.Malformed)
        val checked = when (val check = accounts.check(statements.reads, handshake.peerKey)) {
            is AccountCheck.Result.Checked -> check.account
            is AccountCheck.Result.Failed -> return fail(check.failure)
        }
        // The app password may take a while. Keep only the original bytes and checks by id.
        statements.releaseReads()
        account = checked
        if (!writer.deviceAddFits(checked.acct, checked.person, given.n, given.prev, device)) {
            return fail(PairingFailure.TooLarge)
        }
        half = writer.deviceAddHalf(checked.acct, checked.person, given.n, given.prev, device, checked.minimum)
            ?: return fail(PairingFailure.BelowMinimum)
        relay = given.relay
        // Relay settings come only where no code gave them: the caller has yet to agree to them.
        val settings = given.relay ?: return second()
        state = State.AwaitAccepted
        return PairingStep(ask = PairingAsk.AcceptAccount(checked.acct, settings))
    }

    private fun second(): PairingStep {
        val made = requireNotNull(half)
        state = State.AwaitThird
        val second = PairingMessage.Flow(
            AddDeviceMessages.SECOND,
            listOf(CborBytes(made.body), CborBytes(made.deviceSignature.toByteArray())),
        )
        return PairingStep(send = listOf(PairingMessages.write(second)))
    }

    @Suppress("ReturnCount") // Each check of message 3 ends the pairing.
    private fun third(message: PairingMessage.Flow): PairingStep {
        val bytes = (message.items.getOrNull(0) as? CborBytes)?.value
        val sealed = (message.items.getOrNull(1) as? CborBytes)?.value
        if (message.items.size != 2 || bytes == null || sealed == null) return fail(PairingFailure.Malformed)
        val checked = requireNotNull(account)
        val made = requireNotNull(half)
        val read = (codec.read(bytes) as? Read.Ok)?.value
        val same = read != null && read.fields.kind is DeviceAddFields &&
            read.body.contentEquals(made.body) && read.deviceSignature == made.deviceSignature
        if (read == null || !same) return fail(PairingFailure.NotAsGiven)
        val signatures = Signatures(primitives).checkStatement(read, checked.keys.publicKey)
        if (!signatures.person || !signatures.device) return fail(PairingFailure.BadSignature)
        val context = personKeysContext(checked.acct, checked.person, read.id, handshake.hh)
        val plaintext = primitives.open(device.sessionKeys, Labels.PERSON_KEYS, context, sealed)
            ?: return fail(PairingFailure.SealDoesNotOpen)
        val secrets = personKeysOf(plaintext)
        plaintext.fill(0)
        if (secrets == null || !primitives.fits(secrets, checked.keys)) {
            secrets?.wipe()
            return fail(PairingFailure.SecretsDoNotFit)
        }
        val ended = PairingEnd.Joined(
            type = checked.type,
            account = checked.acct,
            person = checked.person,
            statements = PairingHistory(checked.acct, statements.bytes, checked.checks),
            deviceAdd = FinishedStatement(bytes, read.toStatement(signatures)),
            secrets = secrets,
            relay = relay,
        )
        // Handed out once: the machine keeps that it ended, and nothing secret.
        end = PairingEnd.Over
        clear()
        return PairingStep(end = ended)
    }

    private fun fail(failure: PairingFailure): PairingStep {
        val ended = PairingEnd.Failed(failure)
        end = ended
        clear()
        return PairingStep(end = ended)
    }

    private fun clear() {
        statements.clear()
        account = null
        relay = null
        half = null
    }
}

internal fun Primitives.fits(
    secrets: PersonSecrets,
    keys: PersonKeys,
): Boolean {
    val signKey = PublicBytes(crypto.ed25519PublicKey(secrets.signingSeed))
    val sealKey = SealingKeys.publicKeyOf(this, secrets.sealingSecret)
    return signKey == keys.signKey && sealKey == keys.sealKey &&
        pqSignKeyOf(this, secrets.signingSeed) == keys.pqSignKey
}
