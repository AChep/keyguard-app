package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Fields
import com.artemchep.keyguard.feature.nativeaccount.codec.KEY_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSecrets
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementSignatures
import com.artemchep.keyguard.feature.nativeaccount.codec.X25519_KEY_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.cborMap
import com.artemchep.keyguard.feature.nativeaccount.codec.decoded
import com.artemchep.keyguard.feature.nativeaccount.codec.encodeCbor
import com.artemchep.keyguard.feature.nativeaccount.codec.fields
import com.artemchep.keyguard.feature.nativeaccount.codec.readLayout
import com.artemchep.keyguard.feature.nativeaccount.codec.then
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.FinishedStatement
import com.artemchep.keyguard.feature.nativeaccount.write.Named
import com.artemchep.keyguard.feature.nativeaccount.write.PersonSigner

// What both sides of a pairing share: what the handshake gave, what goes
// in, what comes out.
//
// The existing device has the account and the new device gets it; in flow 2 the new device is the
// invitee's. The showing device shows the code and the reading device reads it. The existing device
// is the showing one, except with `PairingPurpose.Join`.

/**
 * Count encoded objects across all Statements messages, excluding framing
 * and list overhead. Recovery applies the same two limits separately to Boxes messages.
 */
const val PAIRING_STATEMENTS_LIMIT: Int = 16 * 1_048_576

/** The object count also bounds the work for short objects before their signatures are checked. */
const val PAIRING_STATEMENTS_COUNT_LIMIT: Int = 16_384

/** Pairing totals for one set of encoded objects. Statements and recovery boxes have separate budgets. */
data class PairingSize(
    val count: Long,
    val bytes: Long,
) {
    fun fits(
        byteLimit: Int = PAIRING_STATEMENTS_LIMIT,
        countLimit: Int = PAIRING_STATEMENTS_COUNT_LIMIT,
    ): Boolean = count <= countLimit && bytes <= byteLimit
}

private const val SEED = 1
private const val SEALING_SECRET = 2

/**
 * What the app's Noise stream gives once a pairing's handshake is done.
 *
 * @property hh the handshake's hash, 32 bytes, as this side's own handshake gives it.
 * @property ownKey the X25519 static key this device used: the X25519 half of its `sessionKey`.
 * @property peerKey the X25519 static key the other device used.
 */
class PairingHandshake(
    val hh: PublicBytes,
    val ownKey: PublicBytes,
    val peerKey: PublicBytes,
) {
    init {
        require(hh.size == KEY_SIZE && ownKey.size == X25519_KEY_SIZE && peerKey.size == X25519_KEY_SIZE) {
            "The handshake's hash and keys are 32 bytes each."
        }
    }
}

/**
 * The relay settings of an account, as message 1 of a [PairingPurpose.Join] gives them to the new
 * device. The code of the other purposes carries the same three ([NativePairingCode]).
 *
 * @property url the relay's URL, at most [NativePairingCode.MAX_URL_SIZE] bytes; null for the default one.
 * @property ice the ICE servers' URL, of the same limit; null for the default one.
 * @property storage `false` where the account keeps relay storage off.
 */
data class PairingRelay(
    val url: String?,
    val ice: String?,
    val storage: Boolean,
) {
    init {
        require(NativePairingCode.urlFits(url) && NativePairingCode.urlFits(ice)) {
            "A URL of the relay settings is at most ${NativePairingCode.MAX_URL_SIZE} bytes."
        }
    }
}

/** What a side of a pairing is given: what arrived, or what its person did. */
sealed interface PairingInput {
    /** A whole message from the stream, as a `FrameJoiner` gave it. */
    class Arrived(val message: MessageBytes) : PairingInput

    /** The person compared the digits and confirmed them. */
    data object DigitsConfirmed : PairingInput

    /** The person said the digits differ, or gave up. */
    data object DigitsRejected : PairingInput

    /**
     * Flow 1, on a new device that showed the code: it takes the account and the relay settings of
     * [PairingAsk.AcceptAccount]. To refuse them, the caller ends the pairing instead.
     */
    data object AccountAccepted : PairingInput

    /**
     * Flow 1, on the existing device: its person gave the app password. [signer] signs with the person's
     * key, and [signingSeed] and [sealingSecret] are the person's two secrets, which go to the
     * new device sealed. The two arrays are the caller's, which wipes them once the step that
     * took them returned.
     */
    class PersonKeys(
        val signer: PersonSigner,
        val signingSeed: ByteArray,
        val sealingSecret: ByteArray,
    ) : PairingInput {
        override fun toString(): String = "PersonKeys"
    }

    /**
     * The host's person gave the app password, in flow 2: [signer] signs the `personAdd` with
     * the host's key. [held] and [statements] are what the device holds of the account now, read
     * again under the lock once the password was given, as [InviteShower] takes them when it is
     * made: the `personAdd` is signed for that state, and those statements are sent. The
     * invitee's secrets are never asked for.
     */
    class Signer(
        val signer: PersonSigner,
        val held: StatementsHeld,
        val statements: List<ByteArray>,
    ) : PairingInput {
        override fun toString(): String = "Signer"
    }

    /**
     * Flow 3, on the helping device, once both persons confirmed: what the device holds of the
     * account now, read under the lock, as [RecoverShower] takes it when it is made. [held] and
     * [statements] are the holdings and the bytes of the same statements, `genesis` first;
     * [boxes] the bytes of every recovery box the device holds. Those are what it sends.
     */
    class Held(
        val held: StatementsHeld,
        val statements: List<ByteArray>,
        val boxes: List<ByteArray>,
    ) : PairingInput {
        override fun toString(): String = "Held(${statements.size} statements, ${boxes.size} boxes)"
    }
}

/** What a side asks of its caller. */
sealed interface PairingAsk {
    /** Show the six [digits] and let the person confirm or reject them. */
    data class ShowDigits(val digits: String) : PairingAsk {
        /** The digits are left out: a log of a step must not hold them. */
        override fun toString(): String = "ShowDigits"
    }

    /**
     * Flow 1, on a new device that showed the code: it now knows which [account] it is added to
     * and that account's [relay] settings, and has signed but not sent its `deviceAdd`. Decide
     * whether this device takes them, and hand in [PairingInput.AccountAccepted]. Until then the
     * existing device was asked for nothing, and a message that arrives ends the pairing.
     */
    data class AcceptAccount(
        val account: Id,
        val relay: PairingRelay,
    ) : PairingAsk

    /**
     * Ask for the app password and hand in [PairingInput.PersonKeys] (flow 1) or
     * [PairingInput.Signer] (flow 2).
     */
    data object AppPassword : PairingAsk

    /**
     * Flow 3, on the helping device: both persons confirmed. Read what the device holds of the
     * account now, under the lock, and hand in [PairingInput.Held].
     */
    data object HeldNow : PairingAsk
}

/** Why a pairing ended early. None holds a secret. */
enum class PairingFailure {
    /** A person did not confirm the digits. */
    DigitsRejected,

    /** A message of another number, one out of turn, one after the last, or a type that is not a pairing's. */
    OutOfTurn,

    /**
     * A message whose bytes are not its layout; in flows 2 and 3 also an object in it that does
     * not read and is not larger than an object ([TooLarge] then), found as the message arrives.
     */
    Malformed,

    /** The revealed nonce does not fit the commitment. */
    CommitmentMismatch,

    /**
     * A key is not the one it must be: the handshake key of the device that shows the code is not
     * the code's, or the X25519 half of the new device's `sessionKey` is not the key it used in
     * the handshake; in flows 2 and 3, the existing device's handshake key is not the X25519 half
     * of the `sessionKey` in its own `deviceAdd`.
     */
    WrongKey,

    /** A key in the new device's `deviceAdd` is not usable. */
    UnusableKey,

    /** A signature does not check: the new device's, or the person's of the `deviceAdd`. */
    BadSignature,

    /**
     * A `deviceAdd` other than the one given: a body whose account, person, `n` or `prev` are
     * not those the existing device gave, or a statement whose bytes are not those the new
     * device signed; in flow 3, a statement that is not a `deviceAdd` of the account.
     */
    NotAsGiven,

    /**
     * The statements do not establish a complete account. A removal may still be missing
     * cut pages. Other causes include an unreadable statement, an unusable key, a misplaced
     * `genesis`, a statement from another account or a signature that does not check.
     * The new device also rejects more than [PAIRING_STATEMENTS_LIMIT] bytes or
     * [PAIRING_STATEMENTS_COUNT_LIMIT] statements as they arrive.
     */
    BadStatements,

    /**
     * The existing device's `deviceAdd` does not count, is not active, or does not hold the key
     * it used in the handshake. In flow 3 also: the helping device is not an active device by
     * what it holds, and shows no code.
     */
    NotADevice,

    /** The person's keys do not open for this device, this `deviceAdd` and this handshake. */
    SealDoesNotOpen,

    /** The opened secrets do not give the person's `signKey` and `sealKey`. */
    SecretsDoNotFit,

    /** The existing device's caller handed in keys that are not the person's. */
    WrongPersonKeys,

    /**
     * The new device's `deviceAdd`, with the `n` and `prev` it was given, would not fit an
     * object of 262,144 bytes once both signed it: the new device ends the pairing before it
     * signs. In flow 2 also: an object that arrives is larger than an
     * object, the `genesis`, a statement, the `personAdd`, the name record or the `deviceAdd`;
     * or the statements are more than [PAIRING_STATEMENTS_LIMIT] bytes or
     * [PAIRING_STATEMENTS_COUNT_LIMIT] statements; the host's device finds so before it signs.
     * In flow 3 the same of the statements and, counted apart, of the recovery boxes, on
     * either side; and of the new device's `deviceAdd`. In flow 1 also: the existing device's
     * statements are more than those limits, found before it sends anything.
     */
    TooLarge,

    /**
     * Flow 2 or 3 with a private account: a person is invited only into a shareable one, and a
     * kit restores nothing in a private one.
     */
    PrivateAccount,

    /** Flow 2 shown by a device that is not an active device of the host. */
    NotHost,

    /**
     * Flow 2: when the host's person gave the app password, what the device then held no longer
     * let it sign: the account is not shareable, the device is not the one that started or not
     * an active device of the host, its `deviceAdd` does not hold the handshake's key, or the
     * bytes handed are not exactly the statements held, of this account. Nothing was signed; a
     * new code starts again. In flow 3, the same of the helping device once both confirmed:
     * what it then holds no longer lets it show a code, or the bytes handed are not those
     * holdings.
     */
    StateChanged,

    /** A code of another purpose than the flow's. */
    OtherPurpose,

    /** The name record does not hash to the `name` the `personAdd` carries. */
    NameMismatch,

    /**
     * Flow 3, on the new device: no recovery box it was handed passes the recovery kit
     * checks, under its kit's code. The code restores nobody here; nothing more is said.
     */
    NothingToRecover,

    /**
     * Flow 3: the person is not active by the statements, on the new device the person the box
     * restores (a kit does not bring back a person the host removed), on the helping device the
     * person of the new device's `deviceAdd`.
     */
    PersonNotActive,

    /**
     * Flow 3, on the helping device: the new device's `deviceAdd`, checked, is not taken by the
     * rule for a statement that arrives (`account.takeStatement`) over what the device sent.
     */
    NotTaken,

    /**
     * This build is below the account's minimum version. On an existing
     * device: what it holds gives a minimum above the build, and it helps no pairing, before the
     * code and again before it signs or sends the account. On a new device: a
     * statement it was sent waits (a `genesis` of a later format, a field this build does not know
     * that is needed), or the statements give a minimum above the build; it installs nothing and
     * signs nothing from then on. The app shows "update the app". It blames nobody.
     */
    BelowMinimum,
}

/**
 * The original, immutable statement list of a new device's successful pairing. Only the pairing can
 * attach its checks. Copying or editing the list gives ordinary bytes that installation checks afresh.
 * An id hashes the whole signed statement. No parsed objects survive the password prompt.
 */
class PairingHistory internal constructor(
    private val account: Id,
    private val bytes: List<PublicBytes>,
    private val checks: Map<Id, StatementSignatures>,
    private val extra: PublicBytes? = null,
) : AbstractList<PublicBytes>() {
    override val size: Int get() = bytes.size + if (extra == null) 0 else 1

    override fun get(index: Int): PublicBytes = if (index == bytes.size && extra != null) extra else bytes[index]

    /** Null for another account, a new statement, or a signer whose key was missing. */
    fun checked(
        account: Id,
        id: Id,
    ): StatementSignatures? = if (account == this.account) checks[id] else null
}

/** One side of any pairing, driven by the app after the handshake. */
interface PairingMachine {
    fun start(): PairingStep

    fun step(input: PairingInput): PairingStep
}

/** How a pairing ended. */
sealed interface PairingEnd {
    /** The three successful ends of a new device share the account and history to install. */
    sealed interface Install : PairingEnd {
        val account: Id
        val type: AccountType
        val person: Id
        val statements: List<PublicBytes>
        val deviceAdd: FinishedStatement
    }

    /**
     * The existing device's end in all three flows. The caller takes the signed [deviceAdd]
     * once. In flow 2 the caller has already stored the person and name from [PairingStep.store].
     */
    class Added(val deviceAdd: FinishedStatement) : PairingEnd {
        val person: Id get() = deviceAdd.statement.by
    }

    /**
     * The new device's end of flow 1: it holds the account.
     *
     * @property account the id of the account's `genesis`.
     * @property person the person the device was added for.
     * @property statements the account's statements, as received, `genesis` first: the
     * caller takes each as any statement that arrives.
     * @property deviceAdd the device's own `deviceAdd`, signed by both.
     * @property secrets the person's signing seed and sealing secret, opened and checked: the
     * caller's to keep securely, and to wipe.
     * @property relay the account's relay settings, as [PairingAsk.AcceptAccount] gave them; null
     * where the code this device read, or the link it came by, has them.
     */
    class Joined(
        override val type: AccountType,
        override val account: Id,
        override val person: Id,
        override val statements: List<PublicBytes>,
        override val deviceAdd: FinishedStatement,
        val secrets: PersonSecrets,
        val relay: PairingRelay? = null,
    ) : Install {
        override fun toString(): String = "Joined(account=$account, person=$person, ${statements.size} statements)"
    }

    /**
     * The invitee's device's end of flow 2: it holds the account, as a new person. Everything
     * here is to be stored, in one transaction, before message 4 of the same step is sent. It
     * holds no secret: those the caller drew before the pairing and keeps.
     *
     * @property account the id of the account's `genesis`.
     * @property type the account's type: shareable.
     * @property person the new person, the id of the `personAdd`.
     * @property statements the account's statements as received, `genesis` first, and the
     * `personAdd` last: the caller takes each as any statement that arrives.
     * @property nameRecord the person's name record, which the `personAdd` names.
     * @property deviceAdd the device's own first `deviceAdd`, signed by the device and then by
     * the person.
     * @property recoveryBox the person's recovery box, signed by the person.
     */
    class JoinedAsGuest(
        override val account: Id,
        override val type: AccountType,
        override val person: Id,
        override val statements: List<PublicBytes>,
        val nameRecord: ByteArray,
        override val deviceAdd: FinishedStatement,
        val recoveryBox: ByteArray,
    ) : Install {
        override fun toString(): String =
            "JoinedAsGuest(account=$account, person=$person, ${statements.size} statements)"
    }

    /**
     * The new device's end of flow 3: it holds the shareable account again, as the person the
     * kit restored. Everything here is to be stored, in one transaction, before message 2 of the
     * same step is sent.
     *
     * @property account the id of the account's `genesis`.
     * @property person the person the kit restored.
     * @property statements the account's statements as received, `genesis` first: the caller
     * takes each as any statement that arrives.
     * @property boxes the recovery boxes as received: the caller keeps each as a box that arrives.
     * @property deviceAdd the device's own `deviceAdd`, signed by the device and then by the
     * person's recovered key.
     * @property secrets the person's signing seed and sealing secret, opened from the box and
     * checked: the caller's to keep securely, and to wipe.
     */
    class Recovered(
        override val account: Id,
        override val person: Id,
        override val statements: List<PublicBytes>,
        val boxes: List<PublicBytes>,
        override val deviceAdd: FinishedStatement,
        val secrets: PersonSecrets,
    ) : Install {
        override val type: AccountType get() = AccountType.Shareable

        override fun toString(): String =
            "Recovered(account=$account, person=$person, ${statements.size} statements, ${boxes.size} boxes)"
    }

    /** The pairing ended early, for [failure]. Nothing of it is kept. */
    data class Failed(val failure: PairingFailure) : PairingEnd

    /** A successful end was handed out already. Nothing more to store or send. */
    data object Over : PairingEnd
}

/**
 * What one step of a side gives: the messages to [send], in order, each to be cut into frames
 * by the stream's `FrameWriter`; what it [ask]s of its caller; and how it [end]ed, once it did.
 * After success each step gives [PairingEnd.Over]. After failure it repeats the same
 * [PairingEnd.Failed]. Neither carries anything to store or send.
 *
 * [store] is a statement this side signed, with its name record (flow 2's `personAdd`): the
 * caller stores it before it sends anything of [send] (a pairing stores a signed statement
 * before it sends it). An [end] that holds a signed statement is stored the same way, before
 * [send].
 */
class PairingStep(
    val send: List<MessageBytes> = emptyList(),
    val ask: PairingAsk? = null,
    val end: PairingEnd? = null,
    val store: Named? = null,
) {
    override fun toString(): String =
        "PairingStep(send=${send.size}, ask=$ask, end=$end, store=${store?.statement?.statement?.id})"
}

/**
 * The plaintext of the person's keys, sealed to a new device:
 * `{ 1 signing seed, 2 sealing secret }`.
 */
internal fun personKeysPlaintext(
    signingSeed: ByteArray,
    sealingSecret: ByteArray,
): ByteArray = encodeCbor(cborMap(SEED to CborBytes(signingSeed), SEALING_SECRET to CborBytes(sealingSecret)))

/**
 * The person's keys in [plaintext], or null where it is not that map with two secrets of 32
 * bytes. An odd key it does not know is ignored and an even one refuses it, as in any map.
 */
internal fun personKeysOf(plaintext: ByteArray): PersonSecrets? {
    var made: PersonSecrets? = null
    val read = decoded(plaintext, "person's keys").then { item ->
        readLayout { findings ->
            val fields: Fields? = findings.fields(item, "person's keys", setOf(SEED, SEALING_SECRET))
            val seed = fields?.bytes(SEED, KEY_SIZE)
            val secret = fields?.bytes(SEALING_SECRET, KEY_SIZE)
            if (seed != null && secret != null) {
                PersonSecrets(seed, secret).also { made = it }
            } else {
                seed?.fill(0)
                secret?.fill(0)
                null
            }
        }
    }
    val secrets = (read as? Read.Ok)?.value
    if (secrets == null) made?.wipe()
    return secrets
}

/**
 * The context of the person's keys sealed to a new device:
 * `acct ‖ person ‖ id of that deviceAdd ‖ hh`.
 */
internal fun personKeysContext(
    acct: Id,
    person: Id,
    deviceAdd: Id,
    hh: PublicBytes,
): ByteArray = acct.toByteArray() + person.toByteArray() + deviceAdd.toByteArray() + hh.toByteArray()
