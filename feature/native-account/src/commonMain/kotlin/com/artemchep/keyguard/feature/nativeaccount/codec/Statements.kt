@file:Suppress("ReturnCount") // A reader stops at the first field it cannot read: the object is malformed then.

package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyDeclaration
import com.artemchep.keyguard.feature.nativeaccount.model.Keybox
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.model.StatementBase

// Statement encoding
//
//     statement = [ body, sig ]                     every kind but deviceAdd
//     statement = [ body, deviceSig, sig ]          deviceAdd

private const val KIND = 2
private const val ACCT = 3
private const val BY = 4
private const val N = 5
private const val PREV = 6

/** The fields of every statement. */
private val COMMON_FIELDS = setOf(KEY_V, KIND, ACCT, BY, N, PREV)

/** A `genesis` carries no `acct`, no `by` and no `prev`: those keys have no place in it. */
private val GENESIS_COMMON_FIELDS = setOf(KEY_V, KIND, N)

/** `n` of a `genesis`. */
private const val GENESIS_N = 1uL

/**
 * The fields of every statement.
 *
 * @property acct the account; null in a `genesis`.
 * @property by the signing person; null in a `genesis`.
 * @property n one more than the highest `n` among the signer's statements it held; 1 in a `genesis`.
 * @property prev the signer's statements it held that none of them names, in order.
 */
data class StatementCommon(
    val acct: Id?,
    val by: Id?,
    val n: ULong,
    val prev: List<Id>,
)

/** A statement's body, as written: the fields of every statement and those of its [kind]. */
data class StatementFields(
    val common: StatementCommon,
    val kind: KindFields,
) {
    internal fun toCbor(): CborMap = cborMap(
        KEY_V to CborUInt(FORMAT_VERSION),
        KIND to cborUInt(kind.layout.kind),
        ACCT to common.acct?.cbor(),
        BY to common.by?.cbor(),
        N to CborUInt(common.n),
        PREV to cborIds(common.prev),
        *kind.toCbor().toTypedArray(),
    )
}

/**
 * A statement as read: the bytes it was read from, its id, its signatures and its fields. The
 * signatures are not checked here ([Signatures]).
 *
 * @property id `H("id/statement", the statement's bytes)`, signatures included.
 * @property signature `sig`, by the person's key.
 * @property deviceSignature `deviceSig` of a `deviceAdd`, by the new device's two keys; null for
 * every other kind.
 */
class StatementObject internal constructor(
    /** The bytes it was read from, an array of its own: nothing else holds it, and [toByteArray] copies it. */
    private val bytes: ByteArray,
    val format: ULong,
    val id: Id,
    internal val body: ByteArray,
    val signature: PublicBytes,
    val deviceSignature: PublicBytes?,
    val fields: StatementFields,
    declare: () -> List<DeclaredKey>,
) {
    /**
     * The keys it declares, with their ids, worked out the first time they
     * are asked for: each id hashes the statement's `after`, so reading a statement hashes
     * nothing of what it declares, and a statement is read before its signature is checked.
     * Ask it only of a statement the host's key signs, as [toStatement] does: of any other no
     * rule reads it.
     */
    val declaredKeys: List<DeclaredKey> by lazy(declare)

    /**
     * The keyboxes the rules read ([readBoxes]), worked out with [declaredKeys] when first asked
     * for: by [toStatement] and [keyboxOf], only once the host's signature checked.
     */
    private val boxes: List<ReadKeybox> by lazy {
        val inCreate = fields.kind is CreateFields
        fields.kind.keysPart?.let { readBoxes(fields.common.by, inCreate, declaredKeys, it) }.orEmpty()
    }

    /** The keys part as the rules read it: [declaredKeys], and of [boxes] the keys each is read for. */
    private val keys: KeysPart by lazy {
        if (fields.kind.keysPart == null) {
            KeysPart.Empty
        } else {
            KeysPart(
                declarations = declaredKeys.map { KeyDeclaration(it.collection, it.id, it.after) },
                boxes = boxes.map { Keybox(it.fields.person, it.keys) },
            )
        }
    }

    /** The account named by this statement. A `genesis` is its own account. */
    internal val accountId: Id get() = fields.common.acct ?: id

    /** The person whose key signs: `by`, and for a `genesis` the `genesis` itself. */
    val by: Id get() = fields.common.by ?: id

    /** A copy of the bytes it was read from. */
    fun toByteArray(): ByteArray = bytes.copyOf()

    /**
     * The typed value the rules read. [signatures] is what [Signatures] found, or null where
     * the signatures are not checked yet. An unchecked signature counts as false.
     *
     * Only a statement of the host declares keys that a rule reads, and the
     * rules take a kind that carries keys only where `by` is the host and its signature checks.
     * So the keys part is worked out only where `sig` checked, under the key of the statement
     * that made `by`, and `by` is the account, which is its host's person: the key in
     * `genesis`. Of any other statement the value declares nothing and seals nothing, and no
     * rule's answer changes by that: a statement that a device does not take costs no hashing
     * of what it declares.
     */
    fun toStatement(signatures: StatementSignatures?): Statement {
        val base = StatementBase(
            id = id,
            by = by,
            n = fields.common.n,
            prev = fields.common.prev.toSet(),
            personSigned = signatures?.person == true,
        )
        val keys = if (isByHost(signatures)) keys else KeysPart.Empty
        return fields.kind.toModel(base, keys, deviceSigned = signatures?.device == true)
    }

    /**
     * The keybox for [person] that the rules read, as [toStatement]
     * reads it with [signatures]: null where `by` is not the host or its signature did not
     * check, and where no box read is for [person]. What opens it opens this box and no other,
     * a later box for [person] neither beside it nor in its place, and keeps of what it gives
     * only the keys the rules read of it.
     */
    fun keyboxOf(
        person: Id,
        signatures: StatementSignatures?,
    ): ReadKeybox? = if (isByHost(signatures)) boxes.firstOrNull { it.fields.person == person } else null

    /** `true` where `by` is the account, its host's person, and `sig` checked ([toStatement]). */
    private fun isByHost(signatures: StatementSignatures?): Boolean =
        signatures?.person == true && fields.common.by != null && fields.common.by == fields.common.acct
}

/** The keys a `genesis` or a `personAdd` carries for its person. */
internal class PersonKeys(
    val signKey: PublicBytes,
    val sealKey: PublicBytes,
    val pqSignKey: PublicBytes,
) {
    val publicKey: PersonPublicKey get() = PersonPublicKey(signKey, pqSignKey)
}

internal fun StatementObject.personKeys(): PersonKeys? = when (val kind = fields.kind) {
    is GenesisFields -> PersonKeys(kind.signKey, kind.sealKey, kind.pqSignKey)
    is PersonAddFields -> PersonKeys(kind.signKey, kind.sealKey, kind.pqSignKey)
    else -> null
}

/**
 * A keybox the rules read: [fields] as written, its `holds` in their order,
 * which its seal is made over; and [keys], the keys of it the rules read. That is all it holds,
 * but in a `create` only the key the `create` declares.
 */
class ReadKeybox internal constructor(
    val fields: KeyboxFields,
    val keys: Set<Id>,
)

/** Reads and writes statements. */
@Suppress("TooManyFunctions") // Reading, the id of bytes that wait, and each step of writing one.
class Statements(private val primitives: Primitives) {
    private val readers = SignedReaders("statement", ::readV1)

    private val collectionKeys = CollectionKeys(primitives)

    /**
     * Reads [bytes] as a statement. A kind that format 1 does not have makes it malformed; a
     * statement of a later format waits. The statement keeps a copy of [bytes]: the caller may
     * change or wipe them after.
     */
    fun read(bytes: ByteArray): Read<StatementObject> = readers.read(bytes)

    private fun readV1(bytes: ByteArray): Read<StatementObject> = readSignedV1(bytes, "statement").then { signed ->
        val layout = (signed.map.entries[KIND.toULong()] as? CborUInt)?.value
            ?.takeIf { it <= Int.MAX_VALUE.toULong() }
            ?.let { KIND_LAYOUTS[it.toInt()] }
        if (layout == null) {
            Read.Malformed("statement: the kind is missing, or not a kind of format 1")
        } else {
            readLayout { findings -> readFields(findings, signed, layout) }
                .then { fields -> Read.Ok(statementObject(bytes, signed, fields)) }
        }
    }

    private fun readFields(
        findings: Findings,
        signed: SignedObject,
        layout: KindLayout,
    ): StatementFields? {
        val genesis = layout == GenesisFields
        val common = if (genesis) GENESIS_COMMON_FIELDS else COMMON_FIELDS
        val body = Fields(findings, signed.map, "statement", common + layout.fields)
        val signatures = if (layout.kind == KIND_DEVICE_ADD) 2 else 1
        if (signed.signatures.size != signatures) {
            return findings.malformed("statement: not $signatures signatures")
        }
        // A deviceAdd's first is the device's, the last the person's: both PSign.
        if (signatures == 2) findings.bytes(signed.signatures.first(), PERSON_SIGNATURE_SIZE, "statement: deviceSig")
        findings.bytes(signed.signatures.last(), PERSON_SIGNATURE_SIZE, "statement: sig")
        val fields = StatementFields(
            common = StatementCommon(
                acct = if (genesis) null else body.id(ACCT),
                by = if (genesis) null else body.id(BY),
                n = body.uint(N) ?: return null,
                prev = if (genesis) emptyList() else body.ids(PREV),
            ),
            kind = layout.read(findings, body) ?: return null,
        )
        return when {
            genesis && fields.common.n != GENESIS_N -> findings.malformed("statement: n of a genesis is not 1")
            else -> fields
        }
    }

    private fun statementObject(
        bytes: ByteArray,
        signed: SignedObject,
        fields: StatementFields,
    ): StatementObject {
        val id = idOf(bytes)
        val signatures = signed.signatures.map { (it as CborBytes).toPublicBytes() }
        val inCreate = fields.kind is CreateFields
        val keys = fields.kind.keysPart
        return StatementObject(
            bytes = bytes.copyOf(),
            format = FORMAT_VERSION,
            id = id,
            body = signed.body,
            signature = signatures.last(),
            deviceSignature = signatures.first().takeIf { signatures.size == 2 },
            fields = fields,
            declare = { keys?.let { collectionKeys.declared(id, inCreate, it) }.orEmpty() },
        )
    }

    /**
     * The id of the statement of [bytes], `H("id/statement", bytes)`, whether
     * or not it reads: what an app names one that waits by ([Read.Waits]), for a session's
     * `waiting` (an object's id is the hash it was made with).
     */
    fun idOf(bytes: ByteArray): Id = Id.of(primitives.hash(Labels.ID_STATEMENT, bytes))

    /**
     * Writes a statement of every kind but `deviceAdd`, signed by the person's [key]:
     * `sig = PSign(key, "sig/statement", body)`.
     */
    fun write(
        fields: StatementFields,
        key: PersonSigningKey,
    ): ByteArray {
        require(fields.kind !is DeviceAddFields) { "A deviceAdd carries two signatures." }
        val body = encodeCbor(fields.toCbor())
        val signature = primitives.signPerson(key, Labels.SIG_STATEMENT, body)
        return signedObject(body, signature)
    }

    /**
     * The size of the statement [write] makes of [fields], its signature included, without
     * signing: what counts towards the object size limit.
     */
    internal fun size(fields: StatementFields): Int =
        signedObjectSize(encodeCbor(fields.toCbor()).size, PERSON_SIGNATURE_SIZE)

    /**
     * Writes a `deviceAdd`: the new [device] signs the body first with both of its keys,
     * `PSign(device, "sig/device-add", body)`, then the [person] signs the body and the device's
     * signature, `PSign(person, "sig/device-add-person", body ‖ deviceSig)`. It is
     * [deviceAddBody], [signDeviceAdd] and [finishDeviceAdd] in a row: a device that joins in a
     * pairing makes the first two, and the device of the person that shows the code the last.
     */
    fun writeDeviceAdd(
        common: StatementCommon,
        fields: DeviceAddFields,
        device: PersonSigningKey,
        person: PersonSigningKey,
    ): ByteArray {
        val body = deviceAddBody(common, fields)
        return finishDeviceAdd(body, signDeviceAdd(body, device), person)
    }

    /**
     * The size of the `deviceAdd` [writeDeviceAdd] makes of [common] and [fields], both its
     * signatures included, without signing: what counts towards the object size limit.
     */
    internal fun deviceAddSize(
        common: StatementCommon,
        fields: DeviceAddFields,
    ): Int = signedObjectSize(deviceAddBody(common, fields).size, PERSON_SIGNATURE_SIZE, signatures = 2)

    /** The body of a `deviceAdd`: the bytes both of its signatures are over. */
    fun deviceAddBody(
        common: StatementCommon,
        fields: DeviceAddFields,
    ): ByteArray = encodeCbor(StatementFields(common, fields).toCbor())

    /**
     * The new device's signature of a `deviceAdd`'s [body], by its Ed25519 and its ML-DSA-65 key:
     * `deviceSig = PSign(device, "sig/device-add", body)`.
     */
    fun signDeviceAdd(
        body: ByteArray,
        device: PersonSigningKey,
    ): ByteArray = primitives.signPerson(device, Labels.SIG_DEVICE_ADD, body)

    /**
     * The `deviceAdd` of [body] and the device's [deviceSignature], signed by the [person]:
     * `sig = PSign(person, "sig/device-add-person", body ‖ deviceSig)`, and the statement
     * `[body, deviceSig, sig]`. Nothing is checked here.
     */
    fun finishDeviceAdd(
        body: ByteArray,
        deviceSignature: ByteArray,
        person: PersonSigningKey,
    ): ByteArray {
        val signature = primitives.signPerson(person, Labels.SIG_DEVICE_ADD_PERSON, body + deviceSignature)
        return signedObject(body, deviceSignature, signature)
    }
}

/**
 * The keyboxes the rules read, the one choice of them that the rules
 * and whatever opens a box both take. A `create` declares the one key of its first record, and
 * of its boxes only the first whose person is its signer and that names that key is read, for
 * that key alone. In every other statement, of two boxes for one person the first is read, for
 * all it holds.
 */
private fun readBoxes(
    by: Id?,
    inCreate: Boolean,
    declared: List<DeclaredKey>,
    keys: KeysFields,
): List<ReadKeybox> {
    if (!inCreate) return keys.boxes.distinctBy { it.person }.map { ReadKeybox(it, it.holds.toSet()) }
    val key = declared.firstOrNull()?.id ?: return emptyList()
    return keys.boxes
        .firstOrNull { it.person == by && key in it.holds }
        ?.let { listOf(ReadKeybox(it, setOf(key))) }
        .orEmpty()
}
