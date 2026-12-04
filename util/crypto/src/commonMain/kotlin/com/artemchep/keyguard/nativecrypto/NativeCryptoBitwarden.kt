package com.artemchep.keyguard.nativecrypto

/** What the plaintext of a type 7 EncString is. The message authenticates it. */
public enum class NativeBitwardenContentFormat {
    /** UTF-8 text. It is padded inside the message to hide its length. */
    UTF8,
    PKCS8_PRIVATE_KEY,
    SPKI_PUBLIC_KEY,

    /** An encoded symmetric key, see [NativeCryptoBitwarden]. */
    SYMMETRIC_KEY,
    OCTET_STREAM,
    CBOR,
}

public enum class NativeBitwardenKeyAlgorithm {
    /** A 64-byte key: AES-256-CBC with HMAC-SHA256. */
    AES_256_CBC_HMAC_SHA256,

    /** The user key of a v2 account. */
    XAES_256_GCM,
    XCHACHA20_POLY1305,

    /** The content-encryption key of a DataEnvelope. */
    AES_256_GCM,
}

/** What a DataEnvelope holds. An envelope sealed for one use does not open as another. */
public enum class NativeBitwardenDataEnvelopeNamespace {
    VAULT_ITEM,
}

public class NativeBitwardenKeyInfo(
    public val algorithm: NativeBitwardenKeyAlgorithm,
    /** Whether the key seals type 7 EncStrings. Only an XAES-256-GCM key that may encrypt does. */
    public val canSealEncString: Boolean,
)

public class NativeBitwardenOpenedEncString(
    public val plaintext: ByteArray,
    public val contentFormat: NativeBitwardenContentFormat,
) {
    override fun toString(): String =
        "NativeBitwardenOpenedEncString(plaintext=<redacted>, contentFormat=$contentFormat)"
}

public class NativeBitwardenSealedDataEnvelope(
    /** The COSE_Encrypt0 of the envelope. */
    public val envelope: ByteArray,
    /** The encoded key that opens the envelope, to be wrapped with the key of its item. */
    public val contentEncryptionKey: ByteArray,
) {
    override fun toString(): String =
        "NativeBitwardenSealedDataEnvelope(envelope=<${envelope.size} bytes>, contentEncryptionKey=<redacted>)"
}

public class NativeBitwardenAccountState(
    /** The SubjectPublicKeyInfo DER of the public key the account signed. */
    public val publicKeySpki: ByteArray,
    /** The version of the signed security state. */
    public val securityVersion: Long,
)

/**
 * Bitwarden account encryption v2.
 *
 * Every symmetric key here is a Bitwarden encoded key, which tells its kind by its length: the
 * 64 raw bytes of an AES-256-CBC-HMAC key, or a COSE key padded to at least 65 bytes. The native
 * core owns that padding, so a key it returns can be stored and passed back as it is.
 *
 * Every function throws [NativeCryptoException]: [NativeCryptoErrorCode.INVALID_ARGUMENT] for a
 * key or a message of the wrong shape, [NativeCryptoErrorCode.AUTHENTICATION_FAILED] for a
 * message under another key or with a failed tag or signature, and
 * [NativeCryptoErrorCode.NO_USABLE_KEY] for a key that lacks the operation it is asked for.
 */
public object NativeCryptoBitwarden {
    private const val KEY_INSPECT_OPERATION = "bitwarden_key_inspect"
    private const val ENC_STRING_OPEN_OPERATION = "bitwarden_enc_string_open"
    private const val ENC_STRING_SEAL_OPERATION = "bitwarden_enc_string_seal"
    private const val DATA_ENVELOPE_OPEN_OPERATION = "bitwarden_data_envelope_open"
    private const val DATA_ENVELOPE_SEAL_OPERATION = "bitwarden_data_envelope_seal"
    private const val ACCOUNT_STATE_VERIFY_OPERATION = "bitwarden_account_state_verify"

    /** Validates an encoded [key] and names its algorithm. */
    public fun inspectKey(key: ByteArray): NativeBitwardenKeyInfo {
        val payload = NativeCrypto.call(
            operationName = KEY_INSPECT_OPERATION,
            operation = BitwardenKeyInspectOperationProto(BitwardenKeyInspectRequestProto(key)),
        ).requireBytes(KEY_INSPECT_OPERATION)
        val result = decodeNativeCryptoPayload<BitwardenKeyInspectResultProto>(
            KEY_INSPECT_OPERATION,
            payload,
        )
        return NativeBitwardenKeyInfo(
            algorithm = result.algorithm.toPublic()
                ?: throw malformedResponse(KEY_INSPECT_OPERATION),
            canSealEncString = result.canSealEncString,
        )
    }

    /**
     * Opens the COSE_Encrypt0 of a type 7 EncString, the bytes after its `7.` prefix.
     *
     * An XAES-256-GCM or an XChaCha20-Poly1305 [key] opens a message of its own algorithm, and a
     * 64-byte key opens the AES-256-CBC-HMAC-SHA256 AEAD profile. A wrapped symmetric key is
     * returned in its encoded form.
     */
    public fun openEncString(
        key: ByteArray,
        coseEncrypt0: ByteArray,
    ): NativeBitwardenOpenedEncString {
        val payload = NativeCrypto.call(
            operationName = ENC_STRING_OPEN_OPERATION,
            operation = BitwardenEncStringOpenOperationProto(
                BitwardenEncStringOpenRequestProto(
                    key = key,
                    coseEncrypt0 = coseEncrypt0,
                ),
            ),
        ).requireBytes(ENC_STRING_OPEN_OPERATION)
        val result = decodeNativeCryptoPayload<BitwardenEncStringOpenResultProto>(
            ENC_STRING_OPEN_OPERATION,
            payload,
        )
        val contentFormat = result.contentFormat.toPublic()
        if (contentFormat == null) {
            result.plaintext.fill(0)
            throw malformedResponse(ENC_STRING_OPEN_OPERATION)
        }
        return NativeBitwardenOpenedEncString(
            plaintext = result.plaintext,
            contentFormat = contentFormat,
        )
    }

    /**
     * Seals the COSE_Encrypt0 of a type 7 EncString under a fresh nonce. Only an XAES-256-GCM
     * [key] that may encrypt seals.
     *
     * A [plaintext] of the [NativeBitwardenContentFormat.UTF8] format must be UTF-8, and one of
     * the [NativeBitwardenContentFormat.SYMMETRIC_KEY] format an encoded key.
     */
    public fun sealEncString(
        key: ByteArray,
        plaintext: ByteArray,
        contentFormat: NativeBitwardenContentFormat,
    ): ByteArray {
        val payload = NativeCrypto.call(
            operationName = ENC_STRING_SEAL_OPERATION,
            operation = BitwardenEncStringSealOperationProto(
                BitwardenEncStringSealRequestProto(
                    key = key,
                    plaintext = plaintext,
                    contentFormat = contentFormat.toProto(),
                ),
            ),
        ).requireBytes(ENC_STRING_SEAL_OPERATION)
        return decodeNativeCryptoPayload<BitwardenEncStringSealResultProto>(
            ENC_STRING_SEAL_OPERATION,
            payload,
        ).coseEncrypt0.requireNotEmpty(ENC_STRING_SEAL_OPERATION)
    }

    /**
     * Opens a DataEnvelope sealed for [namespace] with its [contentEncryptionKey] and returns
     * the CBOR document inside, without its padding.
     */
    public fun openDataEnvelope(
        contentEncryptionKey: ByteArray,
        envelope: ByteArray,
        namespace: NativeBitwardenDataEnvelopeNamespace,
    ): ByteArray {
        val payload = NativeCrypto.call(
            operationName = DATA_ENVELOPE_OPEN_OPERATION,
            operation = BitwardenDataEnvelopeOpenOperationProto(
                BitwardenDataEnvelopeOpenRequestProto(
                    contentEncryptionKey = contentEncryptionKey,
                    coseEncrypt0 = envelope,
                    expectedNamespace = namespace.toProto(),
                ),
            ),
        ).requireBytes(DATA_ENVELOPE_OPEN_OPERATION)
        return decodeNativeCryptoPayload<BitwardenDataEnvelopeOpenResultProto>(
            DATA_ENVELOPE_OPEN_OPERATION,
            payload,
        ).cbor.requireNotEmpty(DATA_ENVELOPE_OPEN_OPERATION)
    }

    /**
     * Seals the CBOR document [cbor] into a DataEnvelope for [namespace], under a fresh
     * AES-256-GCM content-encryption key that may only decrypt.
     */
    public fun sealDataEnvelope(
        cbor: ByteArray,
        namespace: NativeBitwardenDataEnvelopeNamespace,
    ): NativeBitwardenSealedDataEnvelope {
        val payload = NativeCrypto.call(
            operationName = DATA_ENVELOPE_SEAL_OPERATION,
            operation = BitwardenDataEnvelopeSealOperationProto(
                BitwardenDataEnvelopeSealRequestProto(
                    cbor = cbor,
                    namespace = namespace.toProto(),
                ),
            ),
        ).requireBytes(DATA_ENVELOPE_SEAL_OPERATION)
        val result = decodeNativeCryptoPayload<BitwardenDataEnvelopeSealResultProto>(
            DATA_ENVELOPE_SEAL_OPERATION,
            payload,
        )
        if (result.coseEncrypt0.isEmpty() || result.contentEncryptionKey.isEmpty()) {
            result.contentEncryptionKey.fill(0)
            throw malformedResponse(DATA_ENVELOPE_SEAL_OPERATION)
        }
        return NativeBitwardenSealedDataEnvelope(
            envelope = result.coseEncrypt0,
            contentEncryptionKey = result.contentEncryptionKey,
        )
    }

    /**
     * Verifies the signed state of a v2 account at unlock.
     *
     * The [userKey] must be an XAES-256-GCM key. It opens [wrappedSigningKey], the
     * COSE_Encrypt0 of the account's wrapped Ed25519 or ML-DSA-44 signing key, whose verifying
     * half then checks [signedPublicKey] and [signedSecurityState]. The signing key stays in
     * the native core.
     *
     * Throws [NativeCryptoException] with [NativeCryptoErrorCode.AUTHENTICATION_FAILED] for a
     * state the account did not sign.
     */
    public fun verifyAccountState(
        userKey: ByteArray,
        wrappedSigningKey: ByteArray,
        signedPublicKey: ByteArray,
        signedSecurityState: ByteArray,
    ): NativeBitwardenAccountState {
        val payload = NativeCrypto.call(
            operationName = ACCOUNT_STATE_VERIFY_OPERATION,
            operation = BitwardenAccountStateVerifyOperationProto(
                BitwardenAccountStateVerifyRequestProto(
                    userKey = userKey,
                    wrappedSigningKey = wrappedSigningKey,
                    signedPublicKey = signedPublicKey,
                    signedSecurityState = signedSecurityState,
                ),
            ),
        ).requireBytes(ACCOUNT_STATE_VERIFY_OPERATION)
        val result = decodeNativeCryptoPayload<BitwardenAccountStateVerifyResultProto>(
            ACCOUNT_STATE_VERIFY_OPERATION,
            payload,
        )
        // A version past Long.MAX_VALUE would decode as a negative number.
        if (result.securityVersion < 0) {
            throw malformedResponse(ACCOUNT_STATE_VERIFY_OPERATION)
        }
        return NativeBitwardenAccountState(
            publicKeySpki = result.publicKeySpki.requireNotEmpty(ACCOUNT_STATE_VERIFY_OPERATION),
            securityVersion = result.securityVersion,
        )
    }
}

private fun ByteArray.requireNotEmpty(operation: String): ByteArray =
    if (isEmpty()) throw malformedResponse(operation) else this

private fun malformedResponse(operation: String): NativeCryptoException = NativeCryptoException(
    operation = operation,
    code = NativeCryptoErrorCode.MALFORMED_RESPONSE,
)

private fun NativeBitwardenContentFormat.toProto(): BitwardenContentFormatProto = when (this) {
    NativeBitwardenContentFormat.UTF8 -> BitwardenContentFormatProto.UTF8
    NativeBitwardenContentFormat.PKCS8_PRIVATE_KEY -> BitwardenContentFormatProto.PKCS8_PRIVATE_KEY
    NativeBitwardenContentFormat.SPKI_PUBLIC_KEY -> BitwardenContentFormatProto.SPKI_PUBLIC_KEY
    NativeBitwardenContentFormat.SYMMETRIC_KEY -> BitwardenContentFormatProto.SYMMETRIC_KEY
    NativeBitwardenContentFormat.OCTET_STREAM -> BitwardenContentFormatProto.OCTET_STREAM
    NativeBitwardenContentFormat.CBOR -> BitwardenContentFormatProto.CBOR
}

private fun BitwardenContentFormatProto.toPublic(): NativeBitwardenContentFormat? = when (this) {
    BitwardenContentFormatProto.UNSPECIFIED -> null
    BitwardenContentFormatProto.UTF8 -> NativeBitwardenContentFormat.UTF8
    BitwardenContentFormatProto.PKCS8_PRIVATE_KEY -> NativeBitwardenContentFormat.PKCS8_PRIVATE_KEY
    BitwardenContentFormatProto.SPKI_PUBLIC_KEY -> NativeBitwardenContentFormat.SPKI_PUBLIC_KEY
    BitwardenContentFormatProto.SYMMETRIC_KEY -> NativeBitwardenContentFormat.SYMMETRIC_KEY
    BitwardenContentFormatProto.OCTET_STREAM -> NativeBitwardenContentFormat.OCTET_STREAM
    BitwardenContentFormatProto.CBOR -> NativeBitwardenContentFormat.CBOR
}

private fun BitwardenKeyAlgorithmProto.toPublic(): NativeBitwardenKeyAlgorithm? = when (this) {
    BitwardenKeyAlgorithmProto.UNSPECIFIED -> null
    BitwardenKeyAlgorithmProto.AES_256_CBC_HMAC_SHA256 ->
        NativeBitwardenKeyAlgorithm.AES_256_CBC_HMAC_SHA256

    BitwardenKeyAlgorithmProto.XAES_256_GCM -> NativeBitwardenKeyAlgorithm.XAES_256_GCM
    BitwardenKeyAlgorithmProto.XCHACHA20_POLY1305 -> NativeBitwardenKeyAlgorithm.XCHACHA20_POLY1305
    BitwardenKeyAlgorithmProto.AES_256_GCM -> NativeBitwardenKeyAlgorithm.AES_256_GCM
}

private fun NativeBitwardenDataEnvelopeNamespace.toProto(): BitwardenDataEnvelopeNamespaceProto =
    when (this) {
        NativeBitwardenDataEnvelopeNamespace.VAULT_ITEM ->
            BitwardenDataEnvelopeNamespaceProto.VAULT_ITEM
    }
