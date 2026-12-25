@file:Suppress("ReturnCount") // A reader stops at the first field it cannot read: the box is malformed then.

package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id

// The recovery kit.
//
//     box    = [ body, sig ]
//     body   = { 1 v, 2 acct, 3 person, 4 sealed }
//     sealed = Box(box key, "kit-box", acct ‖ person, { 3 signing seed, 4 sealing secret })
//     sig    = PSign(person signing key, "sig/kit-box", body)

private const val BOX_ACCT = 2
private const val BOX_PERSON = 3
private const val BOX_SEALED = 4
private val BOX_FIELDS = setOf(KEY_V, BOX_ACCT, BOX_PERSON, BOX_SEALED)

private const val INNER_SIGNING_SEED = 3
private const val INNER_SEALING_SECRET = 4
private val INNER_FIELDS = setOf(INNER_SIGNING_SEED, INNER_SEALING_SECRET)

/** The first byte of a kit's code on paper. */
private const val PAPER_VERSION: Byte = 0x01

/** The check on paper: the first two bytes of `H("kit/check", 0x01 ‖ code)`. */
private const val CHECK_SIZE = 2

/** `0x01 ‖ code ‖ check`. */
private const val PAPER_BYTES = 1 + KEY_SIZE + CHECK_SIZE

/** Characters in a group on paper. */
private const val GROUP = 4

private const val GROUP_SEPARATOR = '-'

/** A recovery box's body, as written. */
data class RecoveryBoxFields(
    val acct: Id,
    val person: Id,
    val sealed: PublicBytes,
)

/** A recovery box as read: the bytes it was read from, its signature and its fields. It has no id. */
class RecoveryBoxObject internal constructor(
    bytes: ByteArray,
    val format: ULong,
    internal val body: ByteArray,
    val signature: PublicBytes,
    val fields: RecoveryBoxFields,
) {
    private val bytes = bytes.copyOf()

    /** A copy of the bytes it was read from. */
    fun toByteArray(): ByteArray = bytes.copyOf()
}

/** What a recovery box holds: a person's two secrets. They are the caller's. */
class PersonSecrets(
    val signingSeed: ByteArray,
    val sealingSecret: ByteArray,
) {
    internal fun wipe() {
        signingSeed.fill(0)
        sealingSecret.fill(0)
    }
}

/** What a device recovering with a code makes of a box. */
sealed interface Recovery {
    /** Checks 1 to 4 hold: the person's secrets. */
    class Recovered(val secrets: PersonSecrets) : Recovery

    /** A check failed; [reason] names which, and holds no secret. */
    data class Refused(val reason: String) : Recovery

    /**
     * Checks 1 and 2 hold and the box opens under the code, but what it holds, otherwise well
     * formed, has a field this build does not know that is needed: the build is too old for it,
     * the code is not wrong.
     */
    data object Waits : Recovery
}

/** The recovery kit: its code on paper, its keys, and the recovery box. */
class RecoveryKit(private val primitives: Primitives) {
    private val readers = SignedReaders(
        name = "recovery box",
        v1 = { bytes ->
            readSignedV1(bytes, "recovery box").then { signed ->
                readLayout { findings -> findings.readRecoveryBox(bytes, signed) }
            }
        },
    )

    /**
     * The 32-byte [code] on paper: `0x01 ‖ code ‖ check` in upper-case base32 without padding,
     * in groups of four with a dash between. The characters are the caller's to wipe; every
     * buffer made on the way is wiped on every way out.
     */
    fun paper(code: ByteArray): CharArray {
        require(code.size == KEY_SIZE) { "A kit's code is $KEY_SIZE bytes." }
        val raw = ByteArray(PAPER_BYTES)
        var paper: CharArray? = null
        var handed = false
        try {
            raw[0] = PAPER_VERSION
            code.copyInto(raw, destinationOffset = 1)
            val check = check(code)
            try {
                check.copyInto(raw, destinationOffset = 1 + KEY_SIZE)
            } finally {
                check.fill(0)
            }
            val size = Base32.length(raw.size)
            val out = CharArray(size + (size - 1) / GROUP).also { paper = it }
            var at = 0
            Base32.write(raw) { char ->
                if (at % (GROUP + 1) == GROUP) out[at++] = GROUP_SEPARATOR
                out[at++] = char
            }
            handed = true
            return out
        } finally {
            raw.fill(0)
            if (!handed) paper?.fill(' ')
        }
    }

    /**
     * The code that [paper] spells, or null if it is not a code or its check fails. Dashes and
     * white space are skipped, and lower case is read as upper case. Every buffer made on the
     * way is wiped on every way out, and the code too unless it is handed out.
     */
    @Suppress("ReturnCount") // Not a code, of another version or size, or a check that fails.
    fun codeOf(paper: CharArray): ByteArray? {
        val skipped = { char: Char -> char == GROUP_SEPARATOR || char.isWhitespace() }
        val length = paper.count { !skipped(it) }
        if (length != Base32.length(PAPER_BYTES)) return null
        val text = CharArray(length)
        var raw: ByteArray? = null
        var code: ByteArray? = null
        var checks = false
        try {
            var at = 0
            paper.forEach { char -> if (!skipped(char)) text[at++] = char }
            val decoded = Base32.read(length, text::get).also { raw = it } ?: return null
            if (decoded[0] != PAPER_VERSION) return null
            val spelt = decoded.copyOfRange(1, 1 + KEY_SIZE).also { code = it }
            val expected = check(spelt)
            checks = try {
                (0 until CHECK_SIZE).all { expected[it] == decoded[1 + KEY_SIZE + it] }
            } finally {
                expected.fill(0)
            }
            return spelt.takeIf { checks }
        } finally {
            text.fill(' ')
            raw?.fill(0)
            if (!checks) code?.fill(0)
        }
    }

    /** The check of [code] on paper. Every buffer made on the way is wiped; the check is the caller's. */
    internal fun check(code: ByteArray): ByteArray {
        val versioned = byteArrayOf(PAPER_VERSION) + code
        return try {
            val hash = primitives.hash(Labels.KIT_CHECK, versioned)
            try {
                hash.copyOf(CHECK_SIZE)
            } finally {
                hash.fill(0)
            }
        } finally {
            versioned.fill(0)
        }
    }

    /** The kit's signing seed: `KDF(code, "kit/sign", "", 32)`, an Ed25519 seed. */
    internal fun signingSeed(code: ByteArray): ByteArray =
        primitives.kdf(code, Labels.KIT_SIGN, byteArrayOf(), KEY_SIZE)

    /** The box key: `KDF(code, "kit/box", "", 32)`. */
    internal fun boxKey(code: ByteArray): ByteArray = primitives.kdf(code, Labels.KIT_BOX_KEY, byteArrayOf(), KEY_SIZE)

    /** The kit's ML-DSA seed: `xi = KDF(code, "kit/sign-mldsa", "", 32)`. */
    internal fun pqSeed(code: ByteArray): ByteArray =
        primitives.kdf(code, Labels.KIT_SIGN_MLDSA, byteArrayOf(), KEY_SIZE)

    /**
     * `kit` of a `genesis` or a `personAdd`: `H("kit-key", the kit's Ed25519 public key ‖ its
     * ML-DSA-65 public key)`, the first of [signingSeed], the second of [pqSeed] as a person's
     * is of their seed. Both seeds are wiped on every way out.
     */
    fun commitment(code: ByteArray): PublicBytes {
        val seed = signingSeed(code)
        val signKey = try {
            primitives.crypto.ed25519PublicKey(seed)
        } finally {
            seed.fill(0)
        }
        val xi = pqSeed(code)
        val pqSignKey = try {
            primitives.crypto.mlDsaPublicKey(xi)
        } finally {
            xi.fill(0)
        }
        return PublicBytes(primitives.hash(Labels.KIT_KEY, signKey + pqSignKey))
    }

    /** Writes the recovery box of [person] in [acct], for [code], signed by the person's [key]. */
    fun writeBox(
        acct: Id,
        person: Id,
        code: ByteArray,
        secrets: PersonSecrets,
        key: PersonSigningKey,
    ): ByteArray {
        val inner = encodeCbor(
            cborMap(
                INNER_SIGNING_SEED to CborBytes(secrets.signingSeed),
                INNER_SEALING_SECRET to CborBytes(secrets.sealingSecret),
            ),
        )
        val boxKey = boxKey(code)
        val sealed = try {
            primitives.box(boxKey, Labels.KIT_BOX, acct.toByteArray() + person.toByteArray(), inner)
        } finally {
            boxKey.fill(0)
            inner.fill(0)
        }
        val body = encodeCbor(
            cborMap(
                KEY_V to CborUInt(FORMAT_VERSION),
                BOX_ACCT to acct.cbor(),
                BOX_PERSON to person.cbor(),
                BOX_SEALED to CborBytes(sealed),
            ),
        )
        val signature = primitives.signPerson(key, Labels.SIG_KIT_BOX, body)
        return signedObject(body, signature)
    }

    /** Reads [bytes] as a recovery box. */
    fun readBox(bytes: ByteArray): Read<RecoveryBoxObject> = readers.read(bytes)

    /**
     * The checks of "Recovering" that need no network, for a device that holds [code], the
     * [box], and [maker], the statement that makes the box's person:
     * 1. [maker] makes `person` and its id is `person`; for a host it is `acct`, and a guest's
     *    `personAdd` is of `acct`;
     * 2. `sig` is valid under [maker]'s `signKey` and `pqSignKey`;
     * 3. `sealed` opens under the box key with the signed account and person as context;
     * 4. the signing seed gives [maker]'s `signKey` and `pqSignKey`, and the sealing secret its
     *    `sealKey`.
     */
    fun recover(
        code: ByteArray,
        box: RecoveryBoxObject,
        maker: StatementObject,
    ): Recovery {
        val keys = maker.personKeys()
        val refusal = when {
            keys == null -> "1: the statement does not make a person"

            maker.id != box.fields.person -> "1: the statement is not the box's person"

            maker.accountId != box.fields.acct -> "1: the statement is not of the box's account"

            !primitives.verifyPerson(keys.publicKey, Labels.SIG_KIT_BOX, box.body, box.signature) ->
                "2: the signature does not check"

            else -> null
        }
        return if (keys == null || refusal != null) Recovery.Refused(refusal.orEmpty()) else opened(code, box, keys)
    }

    /**
     * Checks 3 and 4: every array made here is wiped on every way out, a thrown exception
     * included, and the person's secrets are handed out only once every check passed.
     */
    private fun opened(
        code: ByteArray,
        box: RecoveryBoxObject,
        keys: PersonKeys,
    ): Recovery {
        val context = box.fields.acct.toByteArray() + box.fields.person.toByteArray()
        var plaintext: ByteArray? = null
        var secrets: PersonSecrets? = null
        var handed = false
        var waits = false
        var waitingRefusal: String? = null
        try {
            val boxKey = boxKey(code)
            plaintext = try {
                primitives.unbox(boxKey, Labels.KIT_BOX, context, box.fields.sealed.toByteArray())
            } finally {
                boxKey.fill(0)
            }
            secrets = plaintext?.let {
                secretsInside(it, onWaits = { signingSeed, sealingSecret ->
                    waits = true
                    waitingRefusal = refusalOf(primitives, signingSeed, sealingSecret, keys)
                })
            }
            plaintext?.fill(0)
            // Every check format 1 makes comes first: only a box that passes them all waits.
            if (waits) return waitingRefusal?.let(Recovery::Refused) ?: Recovery.Waits
            val refusal = if (secrets == null) {
                "3: the box does not open or its contents are malformed"
            } else {
                refusalOf(primitives, secrets.signingSeed, secrets.sealingSecret, keys)
            }
            if (secrets == null || refusal != null) return Recovery.Refused(refusal.orEmpty())
            handed = true
            return Recovery.Recovered(secrets)
        } finally {
            plaintext?.fill(0)
            if (!handed) secrets?.wipe()
        }
    }
}

/**
 * Check 4: why [signingSeed] and [sealingSecret] are not the secrets of [keys]; null where they
 * are.
 */
private fun refusalOf(
    primitives: Primitives,
    signingSeed: ByteArray,
    sealingSecret: ByteArray,
    keys: PersonKeys,
): String? = when {
    PublicBytes(primitives.crypto.ed25519PublicKey(signingSeed)) != keys.signKey ->
        "4: the signing seed does not give the person's signKey"

    pqSignKeyOf(primitives, signingSeed) != keys.pqSignKey -> "4: the signing seed does not give the person's pqSignKey"

    SealingKeys.publicKeyOf(primitives, sealingSecret) != keys.sealKey ->
        "4: the sealing secret does not give the person's sealKey"

    else -> null
}

/**
 * Return owned copies only after the layout passes. Wipe every byte array the decoder
 * extracts from [plaintext], including those seen by [taken] before a decoding failure.
 * For a well-formed box with an unknown required field, let [onWaits] check the keys
 * before wiping the decoded secrets and returning null.
 */
internal fun secretsInside(
    plaintext: ByteArray,
    onWaits: (signingSeed: ByteArray, sealingSecret: ByteArray) -> Unit = { _, _ -> },
    taken: (ByteArray) -> Unit = {},
): PersonSecrets? {
    val copies = mutableListOf<ByteArray>()
    try {
        val decoded = decodeCbor(plaintext, OBJECT_LIMIT) { copy ->
            copies += copy
            taken(copy)
        }
        val item = (decoded as? Decoded.Item)?.item ?: return null
        var found: Pair<ByteArray, ByteArray>? = null
        val read = readLayout { findings ->
            val fields = findings.fields(item, "recovery box inside", INNER_FIELDS) ?: return@readLayout null
            val signingSeed = fields.bytes(INNER_SIGNING_SEED, KEY_SIZE) ?: return@readLayout null
            val sealingSecret = fields.bytes(INNER_SEALING_SECRET, KEY_SIZE) ?: return@readLayout null
            (signingSeed to sealingSecret).also { found = it }
        }
        if (read == Read.Waits) found?.let { (signingSeed, sealingSecret) -> onWaits(signingSeed, sealingSecret) }
        val (signingSeed, sealingSecret) = (read as? Read.Ok)?.value ?: return null
        return PersonSecrets(signingSeed.copyOf(), sealingSecret.copyOf())
    } finally {
        copies.forEach { it.fill(0) }
    }
}

private fun Findings.readRecoveryBox(
    bytes: ByteArray,
    signed: SignedObject,
): RecoveryBoxObject? {
    val body = Fields(this, signed.map, "recovery box", BOX_FIELDS)
    val signature = signed.signatures.singleOrNull()
        ?: return malformed("recovery box: not one signature")
    return RecoveryBoxObject(
        bytes = bytes,
        format = FORMAT_VERSION,
        body = signed.body,
        signature = bytes(signature, PERSON_SIGNATURE_SIZE, "recovery box: the signature")?.let(::PublicBytes)
            ?: return null,
        fields = RecoveryBoxFields(
            acct = body.id(BOX_ACCT) ?: return null,
            person = body.id(BOX_PERSON) ?: return null,
            sealed = body.bytes(BOX_SEALED)?.let(::PublicBytes) ?: return null,
        ),
    )
}
