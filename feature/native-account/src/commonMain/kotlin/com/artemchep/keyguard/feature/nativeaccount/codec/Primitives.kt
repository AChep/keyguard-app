package com.artemchep.keyguard.feature.nativeaccount.codec

/** The 24-byte nonce of XChaCha20-Poly1305. */
internal const val NONCE_SIZE = 24

/** The tag of XChaCha20-Poly1305. */
internal const val TAG_SIZE = 16

/** The length of a symmetric key and of each secret the format derives or draws. */
internal const val KEY_SIZE = 32

/** What [Primitives.box] adds to a plaintext: the nonce and the tag. */
internal const val BOX_OVERHEAD = NONCE_SIZE + TAG_SIZE

/**
 * The labels of format 1, without their prefix. Each one names a purpose,
 * so that no value made for one purpose is accepted for another.
 */
internal object Labels {
    const val ID_STATEMENT = "id/statement"
    const val ID_ENTRY = "id/entry"
    const val ID_KEY = "id/key"
    const val ID_BLOB = "id/blob"
    const val NAME = "name"
    const val VAULT_ICON = "vault-icon"
    const val SIG_STATEMENT = "sig/statement"
    const val SIG_DEVICE_ADD = "sig/device-add"
    const val SIG_DEVICE_ADD_PERSON = "sig/device-add-person"
    const val SIG_ENTRY = "sig/entry"
    const val SIG_KIT_BOX = "sig/kit-box"
    const val SIG_JOIN = "sig/join"
    const val KEY_COMMIT = "key-commit"
    const val KEY_AFTER = "key-after"
    const val KEY_HEADER = "key/header"
    const val KEY_PAYLOAD = "key/payload"
    const val KEYBOX = "keybox"
    const val KEYBOX_HOLDS = "keybox-holds"
    const val PRIVATE_PART = "private-part"
    const val PERSON_SEAL_X25519 = "person/seal-x25519"
    const val PERSON_SEAL_MLKEM = "person/seal-mlkem"
    const val PERSON_SIGN_MLDSA = "person/sign-mldsa"
    const val DEVICE_SIGN_MLDSA = "device/sign-mldsa"
    const val WHAT = "what"
    const val PAYLOAD = "payload"
    const val HASH_PAYLOAD = "hash/payload"
    const val BLOB = "blob"
    const val KIT_CHECK = "kit/check"
    const val KIT_SIGN = "kit/sign"
    const val KIT_SIGN_MLDSA = "kit/sign-mldsa"
    const val KIT_BOX_KEY = "kit/box"
    const val KIT_KEY = "kit-key"
    const val KIT_BOX = "kit-box"
    const val MARK = "mark"
    const val TAG = "tag"
    const val PERSON_KEYS = "person-keys"
    const val PAIR = "pair"
    const val SESSION = "session-hybrid"
    const val SIG_SESSION_INITIATOR = "sig/session-initiator"
    const val SIG_SESSION_RESPONDER = "sig/session-responder"
    const val SAS = "sas"
    const val SAS_COMMIT = "sas-commit"
    const val ENDS = "ends"
    const val PERSON_STATEMENTS = "person-statements"
    const val ROOM = "room"
    const val MAILBOX_ID = "mailbox-id"
    const val SIGNAL = "signal"
    const val MAILBOX = "mailbox"
    const val SIG_MAILBOX = "sig/mailbox"

    /** Not of the format: a value a screen shows, which nothing sends, signs or stores. */
    const val DISPLAY_VAULT_FINGERPRINT = "display/vault-fingerprint"
}

/** Domain separator for all format 1 objects, including secrets wrapped by the app. */
const val NATIVE_ACCOUNT_LABEL_PREFIX = "kg-native/v1/"

/** Format 1 primitives. Only protocol tests use a different prefix to check domain separation. */
@Suppress("TooManyFunctions") // One function for each primitive and its opening.
class Primitives internal constructor(
    internal val crypto: NativeAccountCrypto,
    internal val labelPrefix: String,
) {
    constructor(crypto: NativeAccountCrypto) : this(crypto, NATIVE_ACCOUNT_LABEL_PREFIX)

    init {
        require(labelPrefix.all { it.code in 1..ASCII_MAX }) { "A label is ASCII with no zero byte." }
    }

    /** [crypto] where it hashes a label and data without joining them; else null. */
    private val prefixedSha256 = crypto as? NativeAccountPrefixedSha256

    /** `label ‖ 0x00 ‖ data`: the label of [name] ends at its zero byte. */
    private fun labelled(
        name: String,
        data: ByteArray,
    ): ByteArray = (labelPrefix + name).encodeToByteArray() + byteArrayOf(0) + data

    /**
     * `H(label, data)` = SHA-256(label ‖ 0x00 ‖ data), 32 bytes. Where [crypto] hashes a prefix
     * and data apart ([NativeAccountPrefixedSha256]), they are not joined. Else the joined
     * input is wiped after: [data] may be a secret, such as a collection's when its key's
     * commitment is worked out.
     */
    fun hash(
        label: String,
        data: ByteArray,
    ): ByteArray {
        prefixedSha256?.let { return it.sha256((labelPrefix + label + LABEL_END).encodeToByteArray(), data) }
        val input = labelled(label, data)
        return try {
            crypto.sha256(input)
        } finally {
            input.fill(0)
        }
    }

    /** `KDF(key, label, context, n)`: HKDF-SHA256 with an empty salt and label ‖ 0x00 ‖ context as info. */
    fun kdf(
        key: ByteArray,
        label: String,
        context: ByteArray,
        size: Int,
    ): ByteArray = kdfWithSalt(key, byteArrayOf(), label, context, size)

    /**
     * HKDF-SHA256 with [salt] and label ‖ 0x00 ‖ context as info. Only pairing digits use a
     * nonempty salt, the handshake hash.
     */
    fun kdfWithSalt(
        key: ByteArray,
        salt: ByteArray,
        label: String,
        context: ByteArray,
        size: Int,
    ): ByteArray = crypto.hkdfSha256(key, salt, labelled(label, context), size)

    /** `label ‖ 0x00 ‖ data` with this prefix: a prologue of a handshake. */
    fun labelledBytes(
        label: String,
        data: ByteArray,
    ): ByteArray = labelled(label, data)

    /** `Aead(key, nonce, label ‖ 0x00 ‖ context, plaintext)`: ciphertext ‖ 16-byte tag. */
    fun aead(
        key: ByteArray,
        nonce: ByteArray,
        label: String,
        context: ByteArray,
        plaintext: ByteArray,
    ): ByteArray = crypto.xChaCha20Poly1305Seal(key, nonce, labelled(label, context), plaintext)

    /** Opens what [aead] sealed, or null. */
    fun openAead(
        key: ByteArray,
        nonce: ByteArray,
        label: String,
        context: ByteArray,
        ciphertext: ByteArray,
    ): ByteArray? = if (ciphertext.size < TAG_SIZE) {
        null
    } else {
        crypto.xChaCha20Poly1305Open(key, nonce, labelled(label, context), ciphertext)
    }

    /** `Box(key, label, context, plaintext)` = nonce ‖ Aead(…), with 24 random bytes as nonce. */
    fun box(
        key: ByteArray,
        label: String,
        context: ByteArray,
        plaintext: ByteArray,
    ): ByteArray {
        val nonce = crypto.randomBytes(NONCE_SIZE)
        return nonce + aead(key, nonce, label, context, plaintext)
    }

    /** Opens what [box] made, or null. */
    fun unbox(
        key: ByteArray,
        label: String,
        context: ByteArray,
        box: ByteArray,
    ): ByteArray? = if (box.size < BOX_OVERHEAD) {
        null
    } else {
        openAead(key, box.copyOf(NONCE_SIZE), label, context, box.copyOfRange(NONCE_SIZE, box.size))
    }

    /** `Sign(key, label, data)`: the Ed25519 signature of label ‖ 0x00 ‖ data, 64 bytes. */
    fun sign(
        key: SigningKey,
        label: String,
        data: ByteArray,
    ): ByteArray = key.sign(labelled(label, data))

    /**
     * `PSign(key, label, data)`: the Ed25519 signature of label ‖ 0x00 ‖ data, then the
     * ML-DSA-65 one of the same bytes and that Ed25519 signature, 3,373 bytes in all: a
     * person's, or a device's enrollment, mailbox or session signature.
     */
    fun signPerson(
        key: PersonSigningKey,
        label: String,
        data: ByteArray,
    ): ByteArray = key.sign(labelled(label, data))

    /**
     * `true` if [signature] is `PSign(key, label, data)` for [publicKey], a person's keys or a
     * device's: both of its parts valid, the Ed25519 one by the strict rules, under the signer's
     * two keys. The ML-DSA-65 part covers the Ed25519 one, so a copy with another Ed25519 part is
     * not valid, even if that part alone is.
     */
    fun verifyPerson(
        publicKey: PersonPublicKey,
        label: String,
        data: ByteArray,
        signature: PublicBytes,
    ): Boolean {
        if (signature.size != PERSON_SIGNATURE_SIZE || publicKey.pqSignKey.size != PQ_SIGN_KEY_SIZE) return false
        val bytes = signature.toByteArray()
        val message = labelled(label, data)
        val classical = bytes.copyOf(SIGNATURE_SIZE)
        return publicKey.signKey.size == KEY_SIZE &&
            crypto.ed25519Verify(publicKey.signKey.toByteArray(), message, classical) &&
            crypto.mlDsaVerify(
                publicKey.pqSignKey.toByteArray(),
                message + classical,
                bytes.copyOfRange(SIGNATURE_SIZE, bytes.size),
            )
    }

    /** `true` if [signature] is `Sign(key, label, data)` for the key of [publicKey], by the strict rules. */
    fun verify(
        publicKey: PublicBytes,
        label: String,
        data: ByteArray,
        signature: PublicBytes,
    ): Boolean = publicKey.size == KEY_SIZE && signature.size == SIGNATURE_SIZE &&
        crypto.ed25519Verify(publicKey.toByteArray(), labelled(label, data), signature.toByteArray())

    /** `Seal(key, label, context, plaintext)` to a public sealing key. */
    fun seal(
        publicKey: PublicBytes,
        label: String,
        context: ByteArray,
        plaintext: ByteArray,
    ): ByteArray = crypto.x25519MlKemSeal(labelPrefix, labelPrefix + label, context, publicKey.toByteArray(), plaintext)

    /** Opens what [seal] sealed to the public key of [keys], or null. */
    fun open(
        keys: SealingKeys,
        label: String,
        context: ByteArray,
        sealed: ByteArray,
    ): ByteArray? = crypto.x25519MlKemOpen(
        labelPrefix = labelPrefix,
        label = labelPrefix + label,
        context = context,
        x25519Secret = keys.x25519Secret,
        mlKemDecapsulationKey = keys.mlKemDecapsulationKey,
        sealed = sealed,
    )

    private companion object {
        const val ASCII_MAX = 0x7f

        /** The zero byte a label ends with, as UTF-8 writes it. */
        const val LABEL_END = '\u0000'
    }
}
