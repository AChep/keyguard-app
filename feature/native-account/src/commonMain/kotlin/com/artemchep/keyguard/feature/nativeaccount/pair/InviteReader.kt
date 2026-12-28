package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.account.IMPLEMENTED_VERSION
import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.KEY_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecords
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSecrets
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.Signatures
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.personSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.pqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.Invitee
import com.artemchep.keyguard.feature.nativeaccount.write.PersonSigner
import com.artemchep.keyguard.feature.nativeaccount.write.StatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.statementBasis

/**
 * Flow 2 of a pairing, on the invitee's device that read the code: G. A state machine with no
 * I/O, as [AddDeviceReader] is. The person's secrets and the device's keys are the caller's,
 * drawn before the handshake as flow 1 draws the device's; none of them goes into a message.
 *
 * 1. [start] ends it where the code is not for flow 2; it checks that the showing device used
 *    the code's key in the handshake, and this device the X25519 half of its own `sessionKey`.
 * 2. Commit, Nonce, Reveal, the digits and Confirm, as in flow 1.
 * 3. On `[1, genesis]` it takes the `genesis` only if it reads, carries usable keys, is signed
 *    with the key it carries, and makes a shareable account ([PairingFailure.PrivateAccount]
 *    otherwise); the account is its id. It sends `[2, signKey, sealKey, kit, pqSignKey, sig]`, with
 *    `sig` by the person's new key over the account, `hh` and the four.
 * 4. It takes Statements messages until `[3, personAdd, name record]`, and reads each statement
 *    as it arrives: one that does not read ends it as [PairingFailure.Malformed], and more than
 *    [statementsLimit] bytes or [countLimit] statements as [PairingFailure.TooLarge]; one of a
 *    later format is kept as bytes, as flow 1's reader keeps it. The `personAdd` and the name
 *    record must read too, the same way. Then, by [AccountCheck.checkInvite], from the new
 *    person's point of view: the statements
 *    are the account's and start with the `genesis` of message 1; the `personAdd` carries
 *    exactly this device's `signKey`, `sealKey`, `kit` and `pqSignKey`, is by the host and signed with the
 *    key in `genesis`, and counts; the person it makes is active; the name record hashes to its
 *    `name`; the host's device's `deviceAdd` counts, is an active device of the host, and holds
 *    the key it used in the handshake.
 * 5. It signs its first `deviceAdd`, by its device's two keys and then by the person's key, with the `n`
 *    and `prev` of the person's first statement and the device's label and platform, makes the
 *    person's recovery box, sends `[4, deviceAdd]` and ends with [PairingEnd.JoinedAsGuest],
 *    all of which the caller stores before it sends.
 *
 * Throughout, an object that does not read, the `genesis`, a statement, the `personAdd` or the
 * name record, ends it as [PairingFailure.TooLarge] where it is larger than an object (a
 * Statements message's reader tells that apart too), else as [PairingFailure.Malformed].
 *
 * A message of another type or number, out of turn, or twice ends it. After its end, every step
 * gives [PairingEnd.Over], or the same [PairingEnd.Failed]: nothing to store or send.
 *
 * @param code the code it read, of purpose [PairingPurpose.Invite].
 * @param handshake what the handshake gave.
 * @param nonce the reader's nonce, 32 random bytes the caller draws.
 * @param device this device's keys.
 * @param person the person's secrets and key.
 */
@Suppress("LongParameterList") // What the flow needs of its caller, and the limits of what it takes.
class InviteReader(
    private val primitives: Primitives,
    code: NativePairingCode,
    private val handshake: PairingHandshake,
    nonce: ByteArray,
    private val device: JoiningDevice,
    private val person: JoiningPerson,
    statementsLimit: Int = PAIRING_STATEMENTS_LIMIT,
    countLimit: Int = PAIRING_STATEMENTS_COUNT_LIMIT,
    statementStorage: PairingStorage? = null,
) : PairingMachine {
    private enum class State { AwaitGenesis, AwaitPersonAdd }

    private val confirmation = ReaderConfirmation(primitives, code, handshake, nonce)
    private val codec = Statements(primitives)
    private val signatures = Signatures(primitives)
    private val writer = StatementWriter(primitives)
    private val joins = JoinSignatures(primitives)

    /** The person's key: [JoiningPerson.key] and the ML-DSA-65 key of the same seed. */
    private val personKey = personSigningKey(primitives, person.signingSeed, person.key)
    private val kit = RecoveryKit(primitives)
    private val accounts = AccountCheck(primitives)
    private val names = NameRecords(primitives)

    private var state = State.AwaitGenesis
    private var genesis: StatementObject? = null
    private var invitee: Invitee? = null
    private val statements = PairingBatch(statementsLimit, countLimit, statementStorage, codec::read)
    private var end: PairingEnd? = null

    init {
        require(nonce.size == KEY_SIZE) { "A nonce of the digits is 32 bytes." }
    }

    /** The first step: it checks the code's purpose and the handshake's keys, and sends nothing. */
    override fun start(): PairingStep {
        check(end == null) { "The pairing has ended." }
        return confirmation.start(PairingPurpose.Invite, device)?.let(::fail) ?: PairingStep()
    }

    /** The step for [input]. A successful end is handed out once. */
    override fun step(input: PairingInput): PairingStep {
        end?.let { return PairingStep(end = it) }
        return confirmation.step(input, ::fail, ::arrived)
    }

    private fun arrived(message: PairingMessage): PairingStep {
        val flow = message as? PairingMessage.Flow
        return when {
            state == State.AwaitGenesis && flow?.number == InviteMessages.GENESIS -> genesis(flow)

            state == State.AwaitPersonAdd && message is PairingMessage.Statements ->
                statements.take(message.statements, ::fail)

            state == State.AwaitPersonAdd && flow?.number == InviteMessages.PERSON_ADD -> personAdd(flow)

            else -> fail(PairingFailure.OutOfTurn)
        }
    }

    /** Message 1: the account's `genesis`; the answer is the person's public keys, signed over this handshake. */
    @Suppress("ReturnCount") // Each check of message 1 ends the pairing.
    private fun genesis(message: PairingMessage.Flow): PairingStep {
        val bytes = (message.items.singleOrNull() as? CborBytes)?.value ?: return fail(PairingFailure.Malformed)
        val read = when (val genesis = codec.read(bytes)) {
            is Read.Ok -> genesis.value

            // A `genesis` of a later format, or of an account type a later format has.
            Read.Waits -> return fail(PairingFailure.BelowMinimum)

            is Read.Malformed -> return fail(unread(bytes))
        }
        val fields = read.fields.kind as? GenesisFields
        val valid = fields != null && signatures.hasUsableKeys(read) && signatures.checkGenesis(read).person
        if (!valid) return fail(PairingFailure.BadStatements)
        // Its first minimum is above this build: nothing is signed, not even message 2.
        if (fields.version > IMPLEMENTED_VERSION) return fail(PairingFailure.BelowMinimum)
        if (fields.type != AccountType.Shareable) return fail(PairingFailure.PrivateAccount)
        val sealKey = SealingKeys.publicKeyOf(primitives, person.sealingSecret)
        val given = Invitee(
            signKey = PublicBytes(primitives.crypto.ed25519PublicKey(person.signingSeed)),
            sealKey = sealKey,
            kit = kit.commitment(person.kitCode),
            pqSignKey = pqSignKeyOf(primitives, person.signingSeed),
        )
        val signature = joins.sign(personKey, read.id, handshake.hh, given)
        genesis = read
        invitee = given
        state = State.AwaitPersonAdd
        val second = PairingMessage.Flow(
            InviteMessages.JOIN,
            listOf(given.signKey, given.sealKey, given.kit, given.pqSignKey, signature)
                .map { CborBytes(it.toByteArray()) },
        )
        return PairingStep(send = listOf(PairingMessages.write(second)))
    }

    /** Message 3: the `personAdd` and its name record, after the account's statements. */
    @Suppress("ReturnCount") // Each check of message 3 ends the pairing.
    private fun personAdd(message: PairingMessage.Flow): PairingStep {
        val personAdd = (message.items.getOrNull(0) as? CborBytes)?.value
        val nameRecord = (message.items.getOrNull(1) as? CborBytes)?.value
        if (message.items.size != 2 || personAdd == null || nameRecord == null) return fail(PairingFailure.Malformed)
        val (added, name) = when (val third = readThird(personAdd, nameRecord)) {
            is Third.Read -> third.personAdd to third.name
            is Third.Refused -> return fail(third.failure)
        }
        // The first statement is the genesis of message 1: checkInvite finds it by its id, its hash.
        val first = requireNotNull(genesis)
        val given = requireNotNull(invitee)
        val check = accounts.checkInvite(statements.reads, first.id, added, name, given, handshake.peerKey)
        val checked = when (check) {
            is AccountCheck.InviteResult.Checked -> check
            is AccountCheck.InviteResult.Failed -> return fail(check.failure)
        }
        val (acct, minimum) = first.id to checked.holdings.state.minimumVersion
        val basis = statementBasis(checked.holdings)
        if (!writer.deviceAddFits(acct, checked.person, basis.n, basis.prev, device)) {
            return fail(PairingFailure.TooLarge)
        }
        val half = writer.deviceAddHalf(acct, checked.person, basis.n, basis.prev, device, minimum)
            ?: return fail(PairingFailure.BelowMinimum)
        val signer = PersonSigner(personKey, given.signKey, given.sealKey, given.pqSignKey)
        val deviceAdd = writer.finishDeviceAdd(half, signer, minimum)
            ?: return fail(PairingFailure.BadSignature)
        val box = kit.writeBox(
            acct = acct,
            person = checked.person,
            code = person.kitCode,
            secrets = PersonSecrets(person.signingSeed, person.sealingSecret),
            key = personKey,
        )
        val ended = PairingEnd.JoinedAsGuest(
            account = acct,
            type = AccountType.Shareable,
            person = checked.person,
            statements = PairingHistory(acct, statements.bytes, checked.checks, PublicBytes(personAdd)),
            nameRecord = nameRecord,
            deviceAdd = deviceAdd,
            recoveryBox = box,
        )
        end = PairingEnd.Over
        statements.clear()
        val fourth = PairingMessage.Flow(InviteMessages.DEVICE_ADD, listOf(CborBytes(deviceAdd.bytes)))
        return PairingStep(send = listOf(PairingMessages.write(fourth)), end = ended)
    }

    /** What message 3 carries, each read: the `personAdd`, and the id of its name record. */
    private sealed interface Third {
        class Read(
            val personAdd: StatementObject,
            val name: Id,
        ) : Third

        class Refused(val failure: PairingFailure) : Third
    }

    /**
     * Message 3's [personAdd] and [nameRecord], read: one that does not read ends it as
     * [unread] tells. A `personAdd` of a later format is not one this device can check; a name
     * record of a later format is still known by its id.
     */
    @Suppress("ReturnCount") // Each of the two ends the pairing where it does not read.
    private fun readThird(
        personAdd: ByteArray,
        nameRecord: ByteArray,
    ): Third {
        val added = when (val read = codec.read(personAdd)) {
            is Read.Ok -> read.value
            Read.Waits -> return Third.Refused(PairingFailure.BelowMinimum)
            is Read.Malformed -> return Third.Refused(unread(personAdd))
        }
        return when (val read = names.read(nameRecord)) {
            is Read.Ok -> Third.Read(added, read.value.id)
            Read.Waits -> Third.Read(added, names.idOf(nameRecord))
            is Read.Malformed -> Third.Refused(unread(nameRecord))
        }
    }

    /**
     * How flow 2 tells an object, [bytes], that does not read: larger than an object, too
     * large; otherwise malformed. The one way for a `genesis`, a statement, a `personAdd` and
     * a name record alike.
     */
    private fun unread(bytes: ByteArray): PairingFailure =
        if (bytes.size > OBJECT_LIMIT) PairingFailure.TooLarge else PairingFailure.Malformed

    private fun fail(failure: PairingFailure): PairingStep {
        val ended = PairingEnd.Failed(failure)
        end = ended
        statements.clear()
        return PairingStep(end = ended)
    }
}
