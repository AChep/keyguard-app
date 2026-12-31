package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.account.IMPLEMENTED_VERSION
import com.artemchep.keyguard.feature.nativeaccount.account.personRemovalIds
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.CollectionDeleteFields
import com.artemchep.keyguard.feature.nativeaccount.codec.CollectionKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.CreateFields
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceRemoveFields
import com.artemchep.keyguard.feature.nativeaccount.codec.FORMAT_VERSION
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.ITEM_ID_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.KeyRecord
import com.artemchep.keyguard.feature.nativeaccount.codec.KeySecret
import com.artemchep.keyguard.feature.nativeaccount.codec.KeysFields
import com.artemchep.keyguard.feature.nativeaccount.codec.KindFields
import com.artemchep.keyguard.feature.nativeaccount.codec.LABEL_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.Labels
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecords
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.PLATFORM_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.PQ_SIGN_KEY_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonPublicKey
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSecrets
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.PurgeFields
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.codec.SEALING_KEY_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.SIGN_KEY_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.Signatures
import com.artemchep.keyguard.feature.nativeaccount.codec.SigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementCommon
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementFields
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.devicePqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.codec.deviceTextFits
import com.artemchep.keyguard.feature.nativeaccount.codec.nameFits
import com.artemchep.keyguard.feature.nativeaccount.codec.pqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

/** The length of every secret the caller draws for a new account. */
private const val SECRET_SIZE = 32

/**
 * The largest removal a device signs. Each must fit a mailbox item.
 * The same size limit applies to `settings`.
 */
const val REMOVAL_LIMIT: Int = 225_500

/**
 * The fields of every statement that the rules fix, for one that the device's person signs now:
 * [by] is the person; [n] is one more than the highest `n` among that person's statements the
 * device holds; [prev] the ids of those that none of them names in `prev`, sorted as unsigned
 * bytes so that the bytes do not depend on the order a map is walked in.
 */
data class StatementBasis(
    val by: Id,
    val n: ULong,
    val prev: List<Id>,
)

/** The basis of a statement the person of [statements] signs now, see [StatementBasis]. */
fun statementBasis(statements: StatementsHeld): StatementBasis {
    val person = statements.person
    val mine = statements.statements.values.filter { it.by == person }
    val named = mine.flatMapTo(mutableSetOf()) { it.base.prev }
    return StatementBasis(
        by = person,
        n = (mine.maxOfOrNull { it.base.n } ?: 0uL) + 1uL,
        prev = mine.map { it.id }.filter { it !in named }.sorted(),
    )
}

/**
 * The `after` of the key a host's `create` declares: every removal of its
 * collection that the signing device holds. Of the removals of a collection, a `revoke`
 * declares a key for it, which no statement can do for a collection not made yet; so they are
 * the host's `personRemove` statements, which go into the statement's own `after`. Sorted as
 * unsigned bytes.
 */
fun createAfter(statements: StatementsHeld): List<Id> = statements.asHoldings.personRemovalIds().sorted()

/**
 * A kind of the host's is signed by an active device of the host:
 * one check, that the signing device is an active device of the host and its person the host.
 * Else it is refused as stopped where the device is not active, and as not the host otherwise.
 * Such a device signs nothing where its build, which implements [implemented], is below the
 * account's minimum: [StatementRefusal.BelowMinimum].
 */
internal fun hostKindRefusal(
    statements: StatementsHeld,
    implemented: ULong = IMPLEMENTED_VERSION,
): StatementRefusal? {
    val device = statements.device ?: return StatementRefusal.NotEnrolled
    val state = statements.stateFor(implemented)
    val host = statements.account.host
    return when {
        statements.person == host && state.isActiveDeviceOf(device, host) ->
            StatementRefusal.BelowMinimum.takeIf { state.belowMinimum }

        !state.isActive(device) -> StatementRefusal.Stopped

        else -> StatementRefusal.NotHost
    }
}

/** Why a statement is not signed. */
enum class StatementRefusal {
    /** The device holds no `deviceAdd` of its own yet. */
    NotEnrolled,

    /** The device has stopped. */
    Stopped,

    /**
     * The kind is the host's, and the signing device is not an active device of the host:
     * its person is not the host, or the device is a guest's.
     */
    NotHost,

    /** The collection named does not exist by the device's state. */
    NoSuchCollection,

    /** A `purge` names no item. */
    Empty,

    /** An item's id is not 16 bytes. */
    ItemId,

    /** A `purge` names the collection's own item of all zeros, which holds its name. */
    CollectionItem,

    /** It does not fit 262,144 bytes even with no id in `prev`. */
    TooLarge,

    /** Wait for a complete device list before making another cut for this person. */
    PendingCut,

    /**
     * The account's minimum version is above what this build implements:
     * it writes nothing, and shows what it holds read-only. The app shows "update the app".
     */
    BelowMinimum,

    /**
     * A `settings` names a version this build does not implement, or the present minimum is of
     * a format this build cannot write it in ("A build signs one only for a version it
     * implements"; it is written in the format of the minimum it raises from).
     */
    VersionNotImplemented,

    /** A `settings` names a version at or below the account's minimum: it would change nothing. */
    VersionNotAbove,

    /** The name is longer than 256 bytes as UTF-8. */
    NameTooLong,

    /** The device's label is longer than 256 bytes as UTF-8, or its platform than 32. */
    LabelTooLong,

    /**
     * A `deviceRemove` names no active device of the signing person by the device's state; a
     * `deviceCut` names no device whose `deviceAdd` counts there.
     */
    NoSuchDevice,

    /** A `deviceRemove` signed on the device it removes says it is lost: the app sets `lost` only elsewhere. */
    LostOnItself,

    /**
     * The account is private, and its type does not have the kind: `personAdd`, `personRemove`,
     * `rename`, `grant`, `revoke` or `rekey`.
     */
    PrivateAccount,

    /** No statement the device holds made the person named, or that person is removed by its state. */
    NoSuchPerson,

    /** The grant named is not live by the device's state: no `grant` it holds made it, or a `revoke` names it. */
    NoSuchGrant,

    /** The person named is the host: the host is granted nothing, and nobody removes the host. */
    IsHost,

    /**
     * A `grant` that would give nothing once it counts: its person is removed, or its collection
     * deleted, by the device's state.
     */
    GivesNothing,

    /** A public key that arrived does not check. */
    UnusableKey,

    /**
     * A keybox is sealed to a person whose `genesis` or `personAdd` the caller did not hand as
     * bytes that read, carry that id, check, and carry usable keys: a person's sealing key comes
     * only from the signed statement that made them. Also the account's own
     * `genesis`, which the signer's public key is checked against.
     */
    PersonKeyUnknown,

    /**
     * The signer's public key is not the one the account's `genesis` carries: every other
     * device would refuse what it signs.
     */
    SignerNotHost,
}

/** What signing gives: the objects made, or why none is. */
sealed interface Signed<out T> {
    class Done<out T>(val value: T) : Signed<T>

    data class Refused(val reason: StatementRefusal) : Signed<Nothing>
}

/** A statement, finished: its bytes and its typed value, whose signatures the writer checked. */
class FinishedStatement(
    val bytes: ByteArray,
    val statement: Statement,
)

/**
 * The person's key for one call.
 *
 * @property key signs, after the app password: `PSign`, Ed25519 and ML-DSA-65.
 * @property signKey the Ed25519 public key the statement that made the person carries.
 * @property pqSignKey the ML-DSA-65 public key of that statement. Every signature is checked
 * against both before the writer gives the statement back.
 * @property sealKey the person's public sealing key, from the same statement. The writers seal
 * to none but the key of a statement they read themselves: a `create` to the
 * one in the account's `genesis`.
 */
class PersonSigner(
    val key: PersonSigningKey,
    val signKey: PublicBytes,
    val sealKey: PublicBytes,
    val pqSignKey: PublicBytes,
) {
    /** The keys this person's signatures are checked under. */
    val publicKey: PersonPublicKey get() = PersonPublicKey(signKey, pqSignKey)
}

/**
 * What the caller draws for a new account, each 32 bytes from the system's generator, and
 * owns: it keeps them securely, and wipes them. Nothing prints them.
 *
 * @property personSigningSeed the person's signing seed: their Ed25519 seed, and their ML-DSA-65
 * key's. It goes into the recovery box; the signatures are made by the
 * [PersonSigningKey] the caller makes of it.
 * @property sealingSecret the person's sealing secret.
 * @property kitCode the recovery kit's code.
 * @property deviceSigningSeed the device's signing seed: its Ed25519 seed, and its ML-DSA-65
 * key's. The `deviceSig` of its `deviceAdd` is made by the [PersonSigningKey] the caller makes of
 * it ([com.artemchep.keyguard.feature.nativeaccount.codec.deviceSigningKey]), its entries and
 * mailbox items by its Ed25519 [SigningKey].
 * @property deviceSessionSecret the secret the device's session keys come from, by the
 * derivation of a person's sealing keys.
 */
class NewAccountSecrets(
    val personSigningSeed: ByteArray,
    val sealingSecret: ByteArray,
    val kitCode: ByteArray,
    val deviceSigningSeed: ByteArray,
    val deviceSessionSecret: ByteArray,
) {
    init {
        val sizes = listOf(personSigningSeed, sealingSecret, kitCode, deviceSigningSeed, deviceSessionSecret)
        require(sizes.all { it.size == SECRET_SIZE }) { "Each secret of a new account is $SECRET_SIZE bytes." }
    }

    override fun toString(): String = "NewAccountSecrets"
}

/**
 * A new private or shareable account. Store [genesis], [nameRecord], [recoveryBox] and
 * [deviceAdd] in that order. The caller keeps the secrets it drew.
 *
 * @property account the account's id, the id of its `genesis`, which is also its host's person.
 * @property device the id of the device's `deviceAdd`.
 * @property nameRecordId the id `genesis` names in `name`.
 */
class NewAccount(
    val account: Id,
    val device: Id,
    val genesis: FinishedStatement,
    val nameRecord: ByteArray,
    val nameRecordId: Id,
    val recoveryBox: ByteArray,
    val deviceAdd: FinishedStatement,
)

/** A `create`, and the secret of the key it declares, the caller's to store and wipe. */
class CreatedCollection(
    val statement: FinishedStatement,
    val key: KeySecret,
)

/**
 * A `deviceAdd` signed by its device and not yet by its person:
 * the [body] both signatures are over, and the device's [deviceSignature]. The bytes the person
 * signs are these, as they are.
 */
class DeviceAddHalf(
    val body: ByteArray,
    val deviceSignature: PublicBytes,
) {
    override fun toString(): String = "DeviceAddHalf(${body.size} bytes)"
}

/**
 * The statements every account's devices sign: a new account of either type, `create`, `purge`,
 * `collectionDelete`, `deviceRemove`, and `deviceAdd` in its two halves. Every statement
 * carries `n` and `prev` as [statementBasis] gives them, names as many ids in `prev` as let it
 * fit 262,144 bytes, and is checked against [PersonSigner.signKey] once signed. The kinds only
 * a shareable account's host signs, and `deviceCut`, are [HostStatementWriter]'s.
 *
 * A device whose build is below the account's minimum version signs nothing of an account that
 * exists: every writer refuses with [StatementRefusal.BelowMinimum] before it signs.
 * [implemented] is the format version this build implements, [IMPLEMENTED_VERSION]; only a test
 * makes a writer of another, to play a later build.
 */
@Suppress("TooManyFunctions") // One function for each statement a device signs, and the signing they share.
class StatementWriter internal constructor(
    private val primitives: Primitives,
    internal val implemented: ULong,
) {
    constructor(primitives: Primitives) : this(primitives, IMPLEMENTED_VERSION)

    private val codec = Statements(primitives)
    private val signatures = Signatures(primitives)
    private val keys = CollectionKeys(primitives)
    private val names = NameRecords(primitives)
    private val kit = RecoveryKit(primitives)

    /**
     * A new account of [type] (the type is fixed when the account is made),
     * with the type recorded in its `genesis`. A shareable account is made with no
     * collection, as a private one is: the caller makes those. The device's `deviceAdd` carries
     * its [label] and [platform], where given: at most 256 and 32 bytes as UTF-8, else
     * [StatementRefusal.LabelTooLong].
     */
    fun newAccount(
        type: AccountType,
        name: String,
        secrets: NewAccountSecrets,
        person: PersonSigningKey,
        device: PersonSigningKey,
        label: String? = null,
        platform: String? = null,
    ): Signed<NewAccount> {
        val refusal = when {
            !nameFits(name) -> StatementRefusal.NameTooLong
            !deviceTextFits(label, platform) -> StatementRefusal.LabelTooLong
            else -> null
        }
        if (refusal != null) return Signed.Refused(refusal)
        val crypto = primitives.crypto
        val signKey = PublicBytes(crypto.ed25519PublicKey(secrets.personSigningSeed))
        val pqSignKey = pqSignKeyOf(primitives, secrets.personSigningSeed)
        val (nameRecord, nameRecordId) = names.create(name)
        val genesis = genesis(type, secrets, PersonPublicKey(signKey, pqSignKey), nameRecordId, person)
        val account = genesis.statement.id
        val held = StatementsHeld(
            account = Account(account, type),
            person = account,
            device = null,
            statements = mapOf(account to genesis.statement),
            keptBeside = emptyMap(),
            foundVoid = emptySet(),
        )
        val basis = statementBasis(held)
        val deviceAddBytes = codec.writeDeviceAdd(
            common = StatementCommon(acct = account, by = basis.by, n = basis.n, prev = basis.prev),
            fields = DeviceAddFields(
                signKey = PublicBytes(crypto.ed25519PublicKey(secrets.deviceSigningSeed)),
                sessionKey = SealingKeys.publicKeyOf(primitives, secrets.deviceSessionSecret),
                pqSignKey = devicePqSignKeyOf(primitives, secrets.deviceSigningSeed),
                label = label,
                platform = platform,
            ),
            device = device,
            person = person,
        )
        val deviceAdd = readBack(deviceAddBytes)
        val checked = signatures.checkStatement(deviceAdd, PersonPublicKey(signKey, pqSignKey))
        require(checked.device) { "The device's signing keys are not those of its seed." }
        require(checked.person) { "The person's signing key is not that of its seed." }
        val box = kit.writeBox(
            acct = account,
            person = account,
            code = secrets.kitCode,
            secrets = PersonSecrets(secrets.personSigningSeed, secrets.sealingSecret),
            key = person,
        )
        val made = NewAccount(
            account = account,
            device = deviceAdd.id,
            genesis = genesis,
            nameRecord = nameRecord,
            nameRecordId = nameRecordId,
            recoveryBox = box,
            deviceAdd = FinishedStatement(deviceAddBytes, deviceAdd.toStatement(checked)),
        )
        return Signed.Done(made)
    }

    /**
     * The `genesis` of an account of [type]: its person's public [keys] and sealing key, the name
     * record [name], the minimum version this format's, and the kit's commitment; signed with the
     * keys it carries, which [person] must be.
     */
    private fun genesis(
        type: AccountType,
        secrets: NewAccountSecrets,
        keys: PersonPublicKey,
        name: Id,
        person: PersonSigningKey,
    ): FinishedStatement {
        val fields = GenesisFields(
            type = type,
            signKey = keys.signKey,
            sealKey = SealingKeys.publicKeyOf(primitives, secrets.sealingSecret),
            name = name,
            version = FORMAT_VERSION,
            kit = kit.commitment(secrets.kitCode),
            pqSignKey = keys.pqSignKey,
        )
        val common = StatementCommon(acct = null, by = null, n = 1uL, prev = emptyList())
        val bytes = codec.write(StatementFields(common, fields), person)
        val read = readBack(bytes)
        val checked = signatures.checkGenesis(read)
        require(checked.person) { "The person's signing key is not that of its seed." }
        return FinishedStatement(bytes, read.toStatement(checked))
    }

    /**
     * A `create`: a collection, with its first key, a
     * new secret of 32 random bytes, declared with its `after` ([createAfter]) and sealed to
     * the host in the host's keybox, to the sealing key the account's [genesis] carries. The
     * secret is handed back, the caller's to store; on any other way out it is wiped.
     * [genesis] is the account's `genesis`, as the device keeps it, which the signer's public
     * key is checked against ([signerRefusal]).
     */
    fun create(
        statements: StatementsHeld,
        person: PersonSigner,
        genesis: ByteArray,
    ): Signed<CreatedCollection> {
        val signer = accountGenesis(statements, genesis)
        val refusal = hostRefusal(statements) ?: signerRefusal(signer, person)
        if (refusal != null) return Signed.Refused(refusal)
        val sealKey = checkNotNull(signer).sealKey
        val secret = primitives.crypto.randomBytes(SECRET_SIZE)
        var made = false
        try {
            val commit = keys.commitment(secret)
            val after = createAfter(statements)
            val key = KeySecret(keys.keyId(collection = null, commit = commit, after = after), secret)
            val acct = statements.account.host
            val box = keys.sealKeybox(acct, acct, sealKey, listOf(key))
            val fields = CreateFields(
                KeysFields(after = after, new = listOf(KeyRecord(null, commit, emptyList())), boxes = listOf(box)),
            )
            val signed = sign(statements, fields, person)
            made = signed is Signed.Done
            return when (signed) {
                is Signed.Done -> Signed.Done(CreatedCollection(signed.value, key))
                is Signed.Refused -> signed
            }
        } finally {
            if (!made) secret.fill(0)
        }
    }

    /**
     * A `purge`: [items] of [collection] deleted for
     * good, each once and sorted as unsigned bytes. [genesis] as for [create].
     */
    fun purge(
        statements: StatementsHeld,
        collection: Id,
        items: Collection<Id>,
        person: PersonSigner,
        genesis: ByteArray,
    ): Signed<FinishedStatement> {
        val refusal = hostRefusal(statements) ?: when {
            collection !in statements.state.collections -> StatementRefusal.NoSuchCollection
            items.isEmpty() -> StatementRefusal.Empty
            items.any { it.toByteArray().size != ITEM_ID_SIZE } -> StatementRefusal.ItemId
            ItemIds.CollectionItem in items -> StatementRefusal.CollectionItem
            else -> signerRefusal(statements, person, genesis)
        }
        if (refusal != null) return Signed.Refused(refusal)
        return sign(statements, PurgeFields(collection, items.distinct().sorted()), person)
    }

    /** A `collectionDelete`: [collection] deleted for good. [genesis] as for [create]. */
    fun collectionDelete(
        statements: StatementsHeld,
        collection: Id,
        person: PersonSigner,
        genesis: ByteArray,
    ): Signed<FinishedStatement> {
        val refusal = hostRefusal(statements) ?: when {
            collection !in statements.state.collections -> StatementRefusal.NoSuchCollection
            else -> signerRefusal(statements, person, genesis)
        }
        if (refusal != null) return Signed.Refused(refusal)
        return sign(statements, CollectionDeleteFields(collection), person)
    }

    /**
     * A `deviceRemove`: the person removes [device], one of their own active devices, the
     * signing device included, for good; [lost] reports it lost, which the app sets unless the
     * removal is signed on the device it removes, so here a device that removes itself does not
     * say it.
     *
     * It carries no cut-off and no `last` (A person's own `deviceRemove` carries no cut-off),
     * and is signed only if it is at most [REMOVAL_LIMIT] bytes, naming fewer ids in `prev`
     * where it must: the removed device is reached by the mailbox alone. In a private account
     * the person is the host; "lost" there also signs the host's `deviceCut`, which is not
     * built here.
     */
    fun deviceRemove(
        statements: StatementsHeld,
        device: Id,
        lost: Boolean,
        person: PersonSigner,
    ): Signed<FinishedStatement> {
        val own = statements.device
        val state = statements.stateFor(implemented)
        val refusal = when {
            own == null -> StatementRefusal.NotEnrolled
            !state.isActive(own) -> StatementRefusal.Stopped
            state.belowMinimum -> StatementRefusal.BelowMinimum
            !state.isActiveDeviceOf(device, statements.person) -> StatementRefusal.NoSuchDevice
            lost && device == own -> StatementRefusal.LostOnItself
            else -> null
        }
        return if (refusal != null) {
            Signed.Refused(refusal)
        } else {
            sign(statements, DeviceRemoveFields(device, lost), person, limit = REMOVAL_LIMIT)
        }
    }

    /**
     * The half of a `deviceAdd` that a new device makes: the body, with the device's [signKey],
     * [sessionKey] and [pqSignKey], and its [label] and [platform] where given, in [acct], for the
     * person [by] with the [n] and [prev] the existing device gave, and the device's signature of
     * it by [device], `PSign` by its two keys, checked against [signKey] and [pqSignKey]. The body
     * is the bytes the person signs in [finishDeviceAdd], as they are. Null, and nothing signed,
     * where [minimum], the account's minimum version as the statements the device was sent give
     * it, is above what this build implements: its caller ends the pairing before it asks. The
     * caller checks [deviceAddFits] first: a label or a platform over its limit is not signed.
     */
    @Suppress("LongParameterList") // The fields of the body, the key that signs it, and the minimum.
    fun deviceAddHalf(
        acct: Id,
        by: Id,
        n: ULong,
        prev: List<Id>,
        signKey: PublicBytes,
        sessionKey: PublicBytes,
        pqSignKey: PublicBytes,
        device: PersonSigningKey,
        minimum: ULong,
        label: String? = null,
        platform: String? = null,
    ): DeviceAddHalf? {
        require(deviceTextFits(label, platform)) { "The device's label or platform is over its limit." }
        if (minimum > implemented) return null
        val fields = DeviceAddFields(signKey, sessionKey, pqSignKey, label, platform)
        val body = codec.deviceAddBody(StatementCommon(acct, by, n, prev), fields)
        val signature = PublicBytes(codec.signDeviceAdd(body, device))
        require(primitives.verifyPerson(fields.publicKey, Labels.SIG_DEVICE_ADD, body, signature)) {
            "The device's signing keys are not those of its seed."
        }
        return DeviceAddHalf(body, signature)
    }

    /**
     * Of [prev], the ids a `deviceAdd` that a pairing adds names: as many as let the finished
     * statement, with any device's keys, the largest label and platform, and both signatures,
     * fit 262,144 bytes, and so the message that carries it (Where its ids would not let the
     * statement fit, it names as many as fit).
     */
    fun deviceAddPrev(
        acct: Id,
        by: Id,
        n: ULong,
        prev: List<Id>,
    ): List<Id> {
        val fields = DeviceAddFields(
            signKey = PublicBytes(ByteArray(SIGN_KEY_SIZE)),
            sessionKey = PublicBytes(ByteArray(SEALING_KEY_SIZE)),
            pqSignKey = PublicBytes(ByteArray(PQ_SIGN_KEY_SIZE)),
            label = "x".repeat(LABEL_LIMIT),
            platform = "x".repeat(PLATFORM_LIMIT),
        )
        val fits = { count: Int ->
            codec.deviceAddSize(StatementCommon(acct, by, n, prev.take(count)), fields) <= OBJECT_LIMIT
        }
        return prev.take(largestFitting(prev.size, fits))
    }

    /**
     * `true` if the `deviceAdd` [deviceAddHalf] would make of these fields, once both sign it,
     * fits 262,144 bytes, and its [label] and [platform] are within 256
     * and 32 bytes as UTF-8: what a new device checks before it signs.
     */
    @Suppress("LongParameterList") // The fields of the body.
    fun deviceAddFits(
        acct: Id,
        by: Id,
        n: ULong,
        prev: List<Id>,
        signKey: PublicBytes,
        sessionKey: PublicBytes,
        pqSignKey: PublicBytes,
        label: String? = null,
        platform: String? = null,
    ): Boolean {
        val fields = DeviceAddFields(signKey, sessionKey, pqSignKey, label, platform)
        return deviceTextFits(label, platform) &&
            codec.deviceAddSize(StatementCommon(acct, by, n, prev), fields) <= OBJECT_LIMIT
    }

    /**
     * The other half: the [person] signs [half] as it came, and the statement is read back like
     * any other. Null where [half] is not the body of a `deviceAdd` signed by the key it
     * carries: the half came from the other device, and the caller checked it first. Null too,
     * and nothing signed, where [minimum], the account's minimum version as the signing device
     * knows it, is above what this build implements: its caller ends the pairing before it asks.
     */
    fun finishDeviceAdd(
        half: DeviceAddHalf,
        person: PersonSigner,
        minimum: ULong,
    ): FinishedStatement? {
        if (minimum > implemented) return null
        val bytes = codec.finishDeviceAdd(half.body, half.deviceSignature.toByteArray(), person.key)
        val read = (codec.read(bytes) as? Read.Ok)?.value?.takeIf { it.fields.kind is DeviceAddFields }
        val checked = read?.let { signatures.checkStatement(it, person.publicKey) }
        return if (read == null || checked?.device != true) {
            null
        } else {
            require(checked.person) { "The person's signing key is not that of the statement that made them." }
            FinishedStatement(bytes, read.toStatement(checked))
        }
    }

    /** A kind of the host's is signed by an active device of the host. */
    private fun hostRefusal(statements: StatementsHeld): StatementRefusal? = hostKindRefusal(statements, implemented)

    /**
     * The one check of the signer of every statement the host signs: why [person] does not sign
     * for the account of [statements], or null where it does. [genesis] must be the account's
     * `genesis` ([accountGenesis]), else [StatementRefusal.PersonKeyUnknown]; and the signer's
     * public key the one it carries, else [StatementRefusal.SignerNotHost]: every other device
     * would refuse what is signed.
     */
    internal fun signerRefusal(
        statements: StatementsHeld,
        person: PersonSigner,
        genesis: ByteArray?,
    ): StatementRefusal? = signerRefusal(accountGenesis(statements, genesis), person)

    private fun signerRefusal(
        genesis: GenesisFields?,
        person: PersonSigner,
    ): StatementRefusal? = when {
        genesis == null -> StatementRefusal.PersonKeyUnknown
        genesis.publicKey != person.publicKey -> StatementRefusal.SignerNotHost
        else -> null
    }

    /**
     * The fields of the account's `genesis` of [bytes]: the statement whose id is the account
     * of [statements] ([statementOf]), a `genesis`, signed with its own key, with usable keys.
     * Null otherwise.
     */
    internal fun accountGenesis(
        statements: StatementsHeld,
        bytes: ByteArray?,
    ): GenesisFields? = statementOf(statements.account.host, bytes)?.let { read ->
        (read.fields.kind as? GenesisFields)
            ?.takeIf { signatures.checkGenesis(read).person && signatures.hasUsableKeys(read) }
    }

    /**
     * The statement of [bytes], copied as it arrives, if it is the one whose id is [of]: its
     * size and its id are checked before it is decoded. Its kind and signature are the caller's
     * to check.
     */
    @Suppress("ReturnCount") // Too large, or another statement: nothing is decoded.
    internal fun statementOf(
        of: Id,
        bytes: ByteArray?,
    ): StatementObject? {
        val copy = bytes?.takeIf { it.size <= OBJECT_LIMIT }?.copyOf() ?: return null
        if (codec.idOf(copy) != of) return null
        return (codec.read(copy) as? Read.Ok)?.value?.takeIf { it.id == of }
    }

    /**
     * Signs [kind] with the basis of [statements], naming in `prev` as many of its ids as let
     * the statement fit (Where its ids would not let the statement fit, it names as many as
     * fit), and checks the signature.
     */
    internal fun sign(
        statements: StatementsHeld,
        kind: KindFields,
        person: PersonSigner,
        limit: Int = OBJECT_LIMIT,
    ): Signed<FinishedStatement> {
        val prev = prevThatFits(statements, kind, limit) ?: return Signed.Refused(StatementRefusal.TooLarge)
        return signWith(statements, kind, prev, person, limit)
    }

    /**
     * Of the ids [statementBasis] gives `prev`, as many as let a statement of [kind] fit
     * [limit] beside it, in their order; null where it does not fit even with none.
     */
    internal fun prevThatFits(
        statements: StatementsHeld,
        kind: KindFields,
        limit: Int,
    ): List<Id>? {
        val basis = statementBasis(statements)
        val prev = basis.prev
        val fits = { count: Int -> codec.size(fields(statements, basis, kind, prev.take(count))) <= limit }
        val count = largestFitting(prev.size, fits)
        return prev.take(count).takeIf { fits(count) }
    }

    /** The bytes of a statement of [kind] with the basis of [statements] and [prev], its signature included. */
    internal fun size(
        statements: StatementsHeld,
        kind: KindFields,
        prev: List<Id>,
        basis: StatementBasis = statementBasis(statements),
    ): Int = codec.size(fields(statements, basis, kind, prev))

    /**
     * Signs [kind] with the basis of [statements] and exactly [prev], refused where that is more
     * than [limit] bytes, and checks the signature.
     */
    internal fun signWith(
        statements: StatementsHeld,
        kind: KindFields,
        prev: List<Id>,
        person: PersonSigner,
        limit: Int,
        basis: StatementBasis = statementBasis(statements),
    ): Signed<FinishedStatement> {
        val fields = fields(statements, basis, kind, prev)
        if (codec.size(fields) > limit) return Signed.Refused(StatementRefusal.TooLarge)
        val bytes = codec.write(fields, person.key)
        val read = readBack(bytes)
        val checked = signatures.checkStatement(read, person.publicKey)
        require(checked.person) { "The person's signing key is not that of the statement that made them." }
        return Signed.Done(FinishedStatement(bytes, read.toStatement(checked)))
    }

    private fun fields(
        statements: StatementsHeld,
        basis: StatementBasis,
        kind: KindFields,
        prev: List<Id>,
    ): StatementFields = StatementFields(StatementCommon(statements.account.host, basis.by, basis.n, prev), kind)

    internal fun readBack(bytes: ByteArray): StatementObject {
        val read = codec.read(bytes)
        check(read is Read.Ok) { "A statement the writer made does not read." }
        return read.value
    }
}
