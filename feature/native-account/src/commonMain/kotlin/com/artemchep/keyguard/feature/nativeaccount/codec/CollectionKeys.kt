package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id

private const val TAG_CREATE: Byte = 0x00
private const val TAG_COLLECTION: Byte = 0x01
private const val TAG_PRIVATE_PART: Byte = 0x02

/**
 * A key that a statement declares, as every device computes it from what the statement shows.
 *
 * @property id `H("id/key", tag ‖ collection ‖ commit ‖ H("key-after", the sorted ids, joined))`.
 * @property collection its collection: the `create` itself for the key a `create` declares.
 * @property commit the commitment to its secret.
 * @property after every id of the statement's `after` and of the record's own, each once.
 */
data class DeclaredKey(
    val id: Id,
    val collection: Id,
    val commit: PublicBytes,
    val after: Set<Id>,
)

/**
 * The two working keys of a key: the header key seals `what`, the payload
 * key the payload. Both are secrets the caller owns and [wipe]s; nothing prints them.
 */
class WorkingKeys internal constructor(
    internal val header: ByteArray,
    internal val payload: ByteArray,
) {
    /** Wipes both keys: they open nothing after. */
    fun wipe() {
        header.fill(0)
        payload.fill(0)
    }
}

/** A key's id and its secret, as a keybox holds it. The secret is the caller's. */
class KeySecret(
    val id: Id,
    val secret: ByteArray,
)

/**
 * Collection keys and keyboxes, and the private part's key.
 *
 * [newSecret] makes each array a secret opened from a keybox is copied into ([openKeybox]): a
 * test keeps them.
 */
class CollectionKeys internal constructor(
    private val primitives: Primitives,
    private val newSecret: () -> ByteArray,
) {
    constructor(primitives: Primitives) : this(primitives, { ByteArray(KEY_SIZE) })

    /** A key's commitment: `H("key-commit", secret)`. */
    fun commitment(secret: ByteArray): PublicBytes = PublicBytes(primitives.hash(Labels.KEY_COMMIT, secret))

    /**
     * A key's id. [collection] is null for the key a `create` declares: its tag is 0x00 and
     * nothing stands for the collection. [after] is taken each once, sorted as bytes.
     */
    fun keyId(
        collection: Id?,
        commit: PublicBytes,
        after: Collection<Id>,
    ): Id = keyIdOf(primitives, collection, commit, afterHash(after))

    /** `H("key-after", the sorted ids, joined)`, each id once. */
    internal fun afterHash(after: Collection<Id>): ByteArray = primitives.hash(
        Labels.KEY_AFTER,
        joined(after.toSet().sorted()),
    )

    /**
     * The keys that [keys], in the statement [statement], declares. A `create` ([inCreate])
     * declares one key, of the collection it makes: the first record of `new`, read without
     * `collection`. Every other record names its collection.
     *
     * The work grows with what is hashed and no more: the statement's `after` is put in order
     * once, a record's own ids are merged into it, and records with the same `after` share its
     * set and its hash. Only a statement the host's key signs declares keys that a rule reads:
     * [StatementObject.toStatement] asks for them only then.
     */
    fun declared(
        statement: Id,
        inCreate: Boolean,
        keys: KeysFields,
    ): List<DeclaredKey> {
        val records = if (inCreate) keys.new.take(1) else keys.new
        if (records.isEmpty()) return emptyList()
        val shared = keys.after.toSet()
        val sorted = shared.sorted()
        // By a record's own ids that the statement's `after` lacks: the key's `after` and its hash.
        val afters = HashMap<Set<Id>, Pair<Set<Id>, ByteArray>>()
        return records.mapNotNull { record ->
            val collection = if (inCreate) statement else record.collection ?: return@mapNotNull null
            val own = record.after.filterNotTo(LinkedHashSet()) { it in shared }
            val (after, hash) = afters.getOrPut(own) {
                val all = if (own.isEmpty()) shared else shared + own
                all to primitives.hash(Labels.KEY_AFTER, joined(merged(sorted, own.sorted())))
            }
            DeclaredKey(
                id = keyIdOf(primitives, record.collection.takeUnless { inCreate }, record.commit, hash),
                collection = collection,
                commit = record.commit,
                after = after,
            )
        }
    }

    /**
     * The working keys of [secret], the key [keyId] of [collection]: `KDF(secret, "key/header",
     * collection ‖ key id, 32)` and `KDF(secret, "key/payload", …)`.
     */
    fun workingKeys(
        secret: ByteArray,
        collection: Id,
        keyId: Id,
    ): WorkingKeys {
        val context = collection.toByteArray() + keyId.toByteArray()
        val header = primitives.kdf(secret, Labels.KEY_HEADER, context, KEY_SIZE)
        var payload: ByteArray? = null
        var handed = false
        try {
            payload = primitives.kdf(secret, Labels.KEY_PAYLOAD, context, KEY_SIZE)
            return WorkingKeys(header, payload).also { handed = true }
        } finally {
            if (!handed) {
                header.fill(0)
                payload?.fill(0)
            }
        }
    }

    /** The id of [person]'s private part's key: `H("id/key", 0x02 ‖ person)`. */
    fun privatePartKeyId(person: Id): Id =
        Id.of(primitives.hash(Labels.ID_KEY, byteArrayOf(TAG_PRIVATE_PART) + person.toByteArray()))

    /**
     * The working keys of [person]'s private part in [acct]: its secret is `KDF(sealing secret,
     * "private-part", acct ‖ person, 32)`, and [person] stands for the collection.
     */
    fun privatePartKeys(
        sealingSecret: ByteArray,
        acct: Id,
        person: Id,
    ): WorkingKeys {
        val secret = privatePartSecret(sealingSecret, acct, person)
        return try {
            workingKeys(secret, person, privatePartKeyId(person))
        } finally {
            secret.fill(0)
        }
    }

    internal fun privatePartSecret(
        sealingSecret: ByteArray,
        acct: Id,
        person: Id,
    ): ByteArray {
        val context = acct.toByteArray() + person.toByteArray()
        return primitives.kdf(sealingSecret, Labels.PRIVATE_PART, context, KEY_SIZE)
    }

    /**
     * A keybox that seals [keys] to [person], whose public sealing key is [sealKey]:
     * `Seal(sealKey, "keybox", acct ‖ person ‖ H("keybox-holds", the key ids, joined), secret₁ ‖ …)`.
     */
    fun sealKeybox(
        acct: Id,
        person: Id,
        sealKey: PublicBytes,
        keys: List<KeySecret>,
    ): KeyboxFields {
        val holds = keys.map { it.id }
        val plaintext = ByteArray(KEY_SIZE * keys.size)
        keys.forEachIndexed { index, key -> key.secret.copyInto(plaintext, destinationOffset = index * KEY_SIZE) }
        val sealed = try {
            primitives.seal(sealKey, Labels.KEYBOX, keyboxContext(acct, person, holds), plaintext)
        } finally {
            plaintext.fill(0)
        }
        return KeyboxFields(person, holds, PublicBytes(sealed))
    }

    /**
     * Opens [box], of a statement of [acct], with its person's [sealing] keys. Each secret is
     * checked against the commitment that [commitOf] finds for its key id, in a statement the
     * device holds; one that does not match, or whose key it finds no record of, is dropped. A
     * box that does not open, or whose plaintext is not 32 bytes per key, gives nothing. The
     * plaintext is wiped on every way out, and each secret copied out of it on every way out but
     * the one that hands it on: where it is dropped, where the plaintext's size is wrong, and
     * where [commitOf] or making what is handed on throws. Every array a secret goes into, and
     * what tracks them, is made before the box opens, and the wipe on the way out makes nothing:
     * none is left unwiped where memory runs out.
     */
    fun openKeybox(
        acct: Id,
        box: KeyboxFields,
        sealing: SealingKeys,
        commitOf: (Id) -> PublicBytes?,
    ): List<KeySecret> {
        val count = box.holds.size
        val secrets = Array(count) { newSecret() }
        val matches = BooleanArray(count)
        val kept = ArrayList<KeySecret>(count)
        var handed = false
        val context = keyboxContext(acct, box.person, box.holds)
        val plaintext = primitives.open(sealing, Labels.KEYBOX, context, box.sealed.toByteArray())
            ?: return emptyList()
        try {
            if (plaintext.size == KEY_SIZE * count) {
                for (index in 0 until count) {
                    plaintext.copyInto(secrets[index], 0, index * KEY_SIZE, (index + 1) * KEY_SIZE)
                    matches[index] = commitOf(box.holds[index]) == commitment(secrets[index])
                }
                for (index in 0 until count) if (matches[index]) kept += KeySecret(box.holds[index], secrets[index])
                handed = true
            }
        } finally {
            plaintext.fill(0)
            for (index in 0 until count) if (!handed || !matches[index]) secrets[index].fill(0)
        }
        return kept
    }

    /** `acct ‖ person ‖ H("keybox-holds", the key ids, joined)`. */
    internal fun keyboxContext(
        acct: Id,
        person: Id,
        holds: List<Id>,
    ): ByteArray = acct.toByteArray() + person.toByteArray() + primitives.hash(Labels.KEYBOX_HOLDS, joined(holds))
}

/** A secret can match a key declared by a `create` or a later statement naming the collection. */
internal fun CollectionKeys.matches(
    secret: ByteArray,
    collection: Id,
    after: Collection<Id>,
    id: Id,
): Boolean {
    val commit = commitment(secret)
    return keyId(collection, commit, after) == id || keyId(null, commit, after) == id
}

/** A key's id, with `H("key-after", …)` of its `after` worked out already: [afterHash]. */
private fun keyIdOf(
    primitives: Primitives,
    collection: Id?,
    commit: PublicBytes,
    afterHash: ByteArray,
): Id {
    val tag = when (collection) {
        null -> byteArrayOf(TAG_CREATE)
        else -> byteArrayOf(TAG_COLLECTION) + collection.toByteArray()
    }
    return Id.of(primitives.hash(Labels.ID_KEY, tag + commit.toByteArray() + afterHash))
}

/** [a] and [b], each sorted and with no id of the other, as one sorted list. */
private fun merged(
    a: List<Id>,
    b: List<Id>,
): List<Id> {
    if (b.isEmpty()) return a
    val out = ArrayList<Id>(a.size + b.size)
    var i = 0
    var j = 0
    while (i < a.size && j < b.size) {
        if (a[i] < b[j]) out += a[i++] else out += b[j++]
    }
    while (i < a.size) out += a[i++]
    while (j < b.size) out += b[j++]
    return out
}

/** The bytes of [ids], joined in their order, in one allocation. */
internal fun joined(ids: List<Id>): ByteArray {
    val parts = ids.map { it.toByteArray() }
    val out = ByteArray(parts.sumOf { it.size })
    var at = 0
    for (part in parts) {
        part.copyInto(out, destinationOffset = at)
        at += part.size
    }
    return out
}
