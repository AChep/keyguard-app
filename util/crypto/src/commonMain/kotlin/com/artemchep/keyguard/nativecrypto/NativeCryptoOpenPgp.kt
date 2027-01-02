@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.artemchep.keyguard.nativecrypto

import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.protobuf.ProtoBuf

public sealed interface NativeOpenPgpPublicKeyParseResult {
    public data class Success(
        val keys: List<NativeOpenPgpPublicKeyInfo>,
        /**
         * Number of independent certificates omitted because their version is not
         * supported, they are malformed, or their policy evaluation exceeds the
         * per-certificate work budget. Such certificates are tolerated rather than
         * fatal when another recoverable certificate succeeds.
         */
        val skippedCertificates: Int = 0,
    ) : NativeOpenPgpPublicKeyParseResult

    public data class Error(
        val reason: NativeOpenPgpPublicKeyParseError,
    ) : NativeOpenPgpPublicKeyParseResult
}

public enum class NativeOpenPgpPublicKeyParseError {
    EMPTY,
    MALFORMED,
    UNSUPPORTED_KEY_VERSION,
    MULTIPLE_CERTIFICATES,
}

public data class NativeOpenPgpCertificationAuthority(
    val publicKey: ByteArray,
    val primaryFingerprint: String,
)

public data class NativeOpenPgpUserIdInfo(
    /** Stable identifier derived from the exact OpenPGP identity packet body. */
    val identityId: String,
    val userId: String,
    val primary: Boolean = false,
    val revoked: Boolean = false,
    val canRevoke: Boolean = false,
    val canReplace: Boolean = false,
    val canMakePrimary: Boolean = false,
)

public data class NativeOpenPgpPublicKeyInfo(
    val fingerprint: String,
    val keygrip: String?,
    val keyId: String,
    val algorithm: String,
    val bitStrength: Int?,
    val userIds: List<String>,
    val emails: List<String>,
    val createdAtEpochSeconds: Long?,
    val expiresAtEpochSeconds: Long?,
    val revoked: Boolean,
    /** Certificate-wide: the primary key or any usable subkey can sign. */
    val canSign: Boolean,
    /** Certificate-wide: the primary key or any usable subkey can encrypt. */
    val canEncrypt: Boolean,
    val publicKeyArmored: String,
    val subkeys: List<NativeOpenPgpPublicSubKeyInfo>,
    /**
     * Whether a policy-acceptable self-signature authenticates this key.
     *
     * A reported key with `authenticated == false` is bound only by a
     * signature below the hash policy: it authorizes nothing, but renewal can
     * still reissue that signature with a modern algorithm.
     */
    val authenticated: Boolean = true,
    /**
     * Whether recertification may reissue this key's own self-signatures.
     *
     * This is what tells the two `authenticated == false` keys apart:
     * [NativeOpenPgpRenewalAuthorization.TEMPLATE_ONLY] is the weak-hash key a
     * renewal repairs, [NativeOpenPgpRenewalAuthorization.NONE] is the key a
     * renewal cannot touch. Subkeys carry no such field: an unauthenticated
     * subkey is only reported when it is template-renewable.
     */
    val renewal: NativeOpenPgpRenewalAuthorization =
        NativeOpenPgpRenewalAuthorization.NONE,
    /** Policy-authenticated textual User IDs paired with their stable packet identifiers. */
    val userIdDetails: List<NativeOpenPgpUserIdInfo> = emptyList(),
    /** Distinct digest names from verified renewal-only self-signatures; display metadata only. */
    val weakSelfSignatureAlgorithms: List<String> = emptyList(),
    val userIdHistory: List<NativeOpenPgpUserIdInfo> = emptyList(),
    val canModifyUserIds: Boolean = false,
    /** The primary key's own signing capability, unlike the certificate-wide [canSign]. */
    val primaryCanSign: Boolean = false,
    /** The primary key's own encryption capability, unlike the certificate-wide [canEncrypt]. */
    val primaryCanEncrypt: Boolean = false,
    /** The primary key's own authentication capability. */
    val primaryCanAuthenticate: Boolean = false,
    /** See [NativeOpenPgpPublicSubKeyInfo.sshKeyType]. */
    val primarySshKeyType: NativeSshKeyType? = null,
)

public data class NativeOpenPgpPublicSubKeyInfo(
    val fingerprint: String,
    val keygrip: String?,
    val keyId: String,
    val algorithm: String,
    val bitStrength: Int?,
    val canSign: Boolean,
    val canEncrypt: Boolean,
    val revoked: Boolean,
    val createdAtEpochSeconds: Long?,
    val expiresAtEpochSeconds: Long?,
    /** See [NativeOpenPgpPublicKeyInfo.authenticated]. */
    val authenticated: Boolean = true,
    /** Distinct digest names from verified renewal-only bindings; display metadata only. */
    val weakSelfSignatureAlgorithms: List<String> = emptyList(),
    val canAuthenticate: Boolean = false,
    /**
     * The SSH key type of a key that [canAuthenticate]. `null` without that
     * capability, and when Keyguard's SSH keys do not support its algorithm.
     */
    val sshKeyType: NativeSshKeyType? = null,
)

/** Payload signature result; signing-key policy is reported separately in `warnings`. */
public enum class NativeOpenPgpVerificationStatus {
    VALID,
    INVALID,
    MISSING_PUBLIC_KEY,
}

public enum class NativeOpenPgpVerificationWarning {
    /** The signature may verify mathematically, but the signing authority is revoked. */
    KEY_REVOKED,

    /** The signature may verify mathematically, but the signing authority is expired. */
    KEY_EXPIRED,

    /** The signature statement has expired and is therefore reported as invalid. */
    SIGNATURE_EXPIRED,

    /**
     * Equally recent authenticated policy signatures disagree about the effective key policy.
     * The payload signature may still be cryptographically valid, but signer identity and
     * capabilities cannot be uniquely authenticated.
     */
    POLICY_CONFLICT,

    /**
     * The data signature is bound to a digest algorithm that is no longer considered
     * collision resistant (SHA-1 or MD5). Such signatures are never reported as valid.
     */
    WEAK_DIGEST,
}

public data class NativeOpenPgpVerification(
    val status: NativeOpenPgpVerificationStatus,
    val keyId: String,
    val fingerprint: String?,
    val userIds: List<String>,
    val createdAtEpochSeconds: Long?,
    val warnings: List<NativeOpenPgpVerificationWarning>,
    /** One leaf result per input signature, in packet order. */
    val signatures: List<NativeOpenPgpVerification> = emptyList(),
) {
    /** True only for an unqualified valid result under Keyguard's caller policy. */
    public val isPolicyAccepted: Boolean
        get() = status == NativeOpenPgpVerificationStatus.VALID && warnings.isEmpty()
}

public data class NativeOpenPgpClearVerifyResult(
    val verification: NativeOpenPgpVerification,
    /** True when every recovered body line is valid UTF-8. */
    val bodyValidUtf8: Boolean,
)

public data class NativeOpenPgpMetadataResolution(
    val certificates: List<NativeOpenPgpCertificateResolution>,
    val evaluatedAtEpochSeconds: Long,
    val policyRevision: Int,
)

public enum class NativeOpenPgpKeyComponentRole {
    PRIMARY,
    SUBKEY,
}

public enum class NativeOpenPgpAgentOperation {
    SIGN,
    DECRYPT,
}

public enum class NativeOpenPgpPolicyUse {
    SIGN_NEW_DATA,
    ENCRYPT_NEW_DATA,
}

/** Effective revocation state at the metadata evaluation time. */
public enum class NativeOpenPgpRevocationStatus {
    NOT_REVOKED,
    REVOKED,
    INDETERMINATE,
}

/**
 * Whether recertification may reissue a component's own self-signatures.
 *
 * [TEMPLATE_ONLY] is the legacy rescue tier: the component authenticates
 * nothing, yet renewal stays available because the renewal is exactly what
 * replaces its weak-hash self-signatures with modern ones. It authorizes no
 * other operation. [NONE] covers every refusal, including revoked components;
 * revocation is reported through its own fields.
 */
public enum class NativeOpenPgpRenewalAuthorization {
    AUTHENTICATED,
    TEMPLATE_ONLY,
    NONE,
}

public data class NativeOpenPgpKeyComponentIndex(
    val fingerprint: String,
    val role: NativeOpenPgpKeyComponentRole,
    val publicKeyAlgorithmId: Int,
    val algorithm: String,
    val keygrips: List<String>,
    val storedSecretMaterial: Boolean,
    val agentOperations: Set<NativeOpenPgpAgentOperation>,
    /** The message reader supports this algorithm, independent of key validity or secret availability. */
    val supportsMessageDecryption: Boolean = false,
)

public data class NativeOpenPgpLegacyDesignatedRevoker(
    val publicKeyAlgorithmId: Int,
    val fingerprint: String,
    val keyClass: Int,
    val sensitive: Boolean,
)

public data class NativeOpenPgpCertificateIndex(
    val primaryFingerprint: String,
    val components: List<NativeOpenPgpKeyComponentIndex>,
    val legacyDesignatedRevokers: List<NativeOpenPgpLegacyDesignatedRevoker>,
)

public data class NativeOpenPgpComponentPolicy(
    val fingerprint: String,
    val allowedNewDataUses: Set<NativeOpenPgpPolicyUse>,
    val renewal: NativeOpenPgpRenewalAuthorization =
        NativeOpenPgpRenewalAuthorization.NONE,
    val revocationStatus: NativeOpenPgpRevocationStatus =
        NativeOpenPgpRevocationStatus.INDETERMINATE,
)

public data class NativeOpenPgpCertificateResolution(
    val index: NativeOpenPgpCertificateIndex,
    val policy: List<NativeOpenPgpComponentPolicy>,
)

public enum class NativeOpenPgpKeyKind {
    LEGACY_ED25519_X25519,
    RSA,
    ED25519_X25519,

    /** RFC 9980 ML-DSA-65+Ed25519 and ML-KEM-768+X25519, v6 only. */
    ML_DSA_65_ML_KEM_768,
}

private fun NativeOpenPgpKeyKind.supports(
    version: NativeOpenPgpKeyVersion,
): Boolean = when (this) {
    NativeOpenPgpKeyKind.RSA -> true
    NativeOpenPgpKeyKind.LEGACY_ED25519_X25519 -> version == NativeOpenPgpKeyVersion.V4
    NativeOpenPgpKeyKind.ED25519_X25519,
    NativeOpenPgpKeyKind.ML_DSA_65_ML_KEM_768,
    -> version == NativeOpenPgpKeyVersion.V6
}

public enum class NativeOpenPgpKeyVersion {
    V4,
    V6,
}

public class NativeOpenPgpKeyMaterial(
    val privateKeyArmored: ByteArray,
    val publicKeyArmored: ByteArray,
    val fingerprint: String,
)

public sealed interface NativeOpenPgpKeyImportResult {
    public class Success(
        val keyMaterial: NativeOpenPgpKeyMaterial,
    ) : NativeOpenPgpKeyImportResult

    /**
     * Some encrypted components are still locked.
     *
     * @property lockedFingerprints upper-case hex fingerprints of the components that no
     * passphrase unlocked, primary key first.
     * @property unlockingPassphraseIndexes indexes into the request passphrases that unlocked at
     * least one component.
     */
    public data class NeedsPassphrase(
        val formatLabel: String,
        val lockedFingerprints: List<String>,
        val unlockingPassphraseIndexes: Set<Int>,
    ) : NativeOpenPgpKeyImportResult

    public data class Error(
        val reason: NativeOpenPgpKeyImportError,
    ) : NativeOpenPgpKeyImportResult
}

public enum class NativeOpenPgpKeyImportError {
    EMPTY,
    UNSUPPORTED_FORMAT,
    INVALID_PASSPHRASE,
    MALFORMED_KEY,
}

public enum class NativeOpenPgpProtectionMode {
    SEIPD_V1_MDC,
    GNUPG_OCB,
    SEIPD_V2_AEAD,
}

public class NativeOpenPgpEncryptResult(
    val data: ByteArray,
    val protectionMode: NativeOpenPgpProtectionMode,
)

public enum class NativeOpenPgpDecryptionWarning {
    /** RFC 9580 Section 12.4: successful historical decryption used RSA below 3072 bits. */
    WEAK_RSA_KEY,

    /** RFC 9580 Section 12.6: successful historical decryption used deprecated ElGamal. */
    ELGAMAL_KEY,
}

public class NativeOpenPgpDecryptResult(
    val data: ByteArray,
    val verification: NativeOpenPgpVerification?,
    /** See [NativeOpenPgpLiteralMetadata] for its authenticity limits. */
    val metadata: NativeOpenPgpLiteralMetadata?,
    /** True when the input was encrypted rather than accepted signed-only. */
    val encrypted: Boolean,
    /**
     * Raw value of the message "Charset:" armor header, when exactly one is
     * present. Armor headers sit outside every integrity envelope, so this
     * is an unauthenticated transport hint that anyone in the path can add
     * or alter; prefer inspecting [data] itself over trusting it.
     */
    val declaredCharset: String?,
    /** Exact primary key or subkey component that recovered the session key. */
    val decryptionKeyFingerprint: String? = null,
    /** Deprecation warnings for the component that recovered the session key. */
    val warnings: List<NativeOpenPgpDecryptionWarning> = emptyList(),
)

public class NativeOpenPgpEncryptFinal(
    val data: ByteArray,
    val protectionMode: NativeOpenPgpProtectionMode,
)

public class NativeOpenPgpDecryptFinal(
    val data: ByteArray,
    val verification: NativeOpenPgpVerification?,
    /** See [NativeOpenPgpLiteralMetadata] for its authenticity limits. */
    val metadata: NativeOpenPgpLiteralMetadata?,
    /** True when the input was encrypted rather than accepted signed-only. */
    val encrypted: Boolean,
    /**
     * Raw value of the message "Charset:" armor header, when exactly one is
     * present. Armor headers sit outside every integrity envelope, so this
     * is an unauthenticated transport hint that anyone in the path can add
     * or alter; prefer inspecting [data] itself over trusting it.
     */
    val declaredCharset: String?,
    /** Exact primary key or subkey component that recovered the session key. */
    val decryptionKeyFingerprint: String? = null,
    /** Deprecation warnings for the component that recovered the session key. */
    val warnings: List<NativeOpenPgpDecryptionWarning> = emptyList(),
)

/**
 * Header of the OpenPGP literal data packet. OpenPGP signatures cover only
 * the literal *data*, never this header — so when [NativeOpenPgpDecryptResult.encrypted]
 * is false, every field except [originalSize] is attacker-malleable even
 * while the signature verifies as valid. For encrypted messages the header
 * is integrity-protected by the encryption envelope, but it is still
 * whatever the sender chose to claim.
 */
public class NativeOpenPgpLiteralMetadata(
    /**
     * Raw file name bytes embedded by the sender: unauthenticated and
     * unvalidated. Unsafe to use as a filesystem path (may contain path
     * separators or traversal) and unsafe to render unescaped (may contain
     * control characters; see GnuPG CVE-2018-12020 "SigSpoof").
     */
    val fileName: ByteArray,
    val format: Int,
    val modificationTimeEpochSeconds: Long,
    /**
     * Actual decoded plaintext size in bytes, counted by the native layer —
     * not the sender-declared length.
     */
    val originalSize: Long,
)

public sealed interface NativeOpenPgpExpirationUpdateResult {
    public class Success(
        val keyMaterial: NativeOpenPgpKeyMaterial,
        val certificateIndex: NativeOpenPgpCertificateIndex,
    ) : NativeOpenPgpExpirationUpdateResult

    public data class Error(
        val reason: NativeOpenPgpExpirationUpdateError,
        val retryAtEpochSeconds: Long? = null,
    ) : NativeOpenPgpExpirationUpdateResult
}

public enum class NativeOpenPgpExpirationUpdateError {
    EMPTY_PRIVATE_KEY,
    MALFORMED_KEY,
    FINGERPRINT_MISMATCH,
    NO_COMPONENTS_SELECTED,
    COMPONENT_NOT_FOUND,
    REVOKED_COMPONENT,
    UNRESOLVED_REVOCATION_AUTHORITY,
    UNSUPPORTED_KEY_VERSION,
    MISSING_SECRET_KEY,
    PROTECTED_SECRET_KEY,
    MISSING_SELF_SIGNATURE,
    INVALID_EXPIRATION,
    TIME_CONFLICT,
    SIGNATURE_VERIFICATION_FAILED,
    METADATA_RESOLUTION_FAILED,
    INTERNAL_FAILURE,
    UNSUPPORTED_SIGNING_HASH,
}

public sealed interface NativeOpenPgpCertificateMaterialReconcileV2Result {
    public class Success(
        val localPublicMaterial: ByteArray,
        val localSecretMaterial: ByteArray?,
        val transferablePublicCertificate: ByteArray?,
        val transferableSecretKey: ByteArray?,
        val primaryFingerprint: String,
        val contributions: NativeOpenPgpCertificateMaterialContributions,
        val withheldReasons: Set<NativeOpenPgpCertificateMaterialWithheldReason>,
    ) : NativeOpenPgpCertificateMaterialReconcileV2Result

    public data class Error(
        val failure: NativeOpenPgpCertificateMaterialReconcileFailure,
    ) : NativeOpenPgpCertificateMaterialReconcileV2Result
}

public data class NativeOpenPgpCertificateMaterialContributions(
    val existingPublic: NativeOpenPgpCertificateMaterialInputContribution,
    val incomingPublic: NativeOpenPgpCertificateMaterialInputContribution,
    val existingSecret: NativeOpenPgpCertificateMaterialInputContribution,
    val incomingSecret: NativeOpenPgpCertificateMaterialInputContribution,
)

public data class NativeOpenPgpCertificateMaterialInputContribution(
    val present: Boolean,
    val uniquePublicEvidence: Boolean,
    val uniqueSecretCapability: Boolean,
)

public enum class NativeOpenPgpCertificateMaterialWithheldReason {
    NO_TRANSFERABLE_PUBLIC_CERTIFICATE,
    LOCAL_PUBLIC_EVIDENCE,
    SECRET_MATERIAL_NOT_TRANSFERABLE,
}

public sealed interface NativeOpenPgpCertificateMaterialReconcileFailure {
    public data class InvalidInputs(
        val existingPublic: NativeOpenPgpCertificateMaterialInputError?,
        val incomingPublic: NativeOpenPgpCertificateMaterialInputError?,
        val existingSecret: NativeOpenPgpCertificateMaterialInputError?,
        val incomingSecret: NativeOpenPgpCertificateMaterialInputError?,
    ) : NativeOpenPgpCertificateMaterialReconcileFailure

    public data class Pair(
        val reason: NativeOpenPgpCertificateMaterialPairError,
    ) : NativeOpenPgpCertificateMaterialReconcileFailure
}

public enum class NativeOpenPgpCertificateMaterialInputError {
    EMPTY_CERTIFICATE,
    MALFORMED_CERTIFICATE,
    UNSUPPORTED_KEY_VERSION,
    FINGERPRINT_MISMATCH,
    COMPONENT_COLLISION,
    RESOURCE_LIMIT,
    UNSUPPORTED_TSK_LAYOUT,
}

public enum class NativeOpenPgpCertificateMaterialPairError {
    MISSING_MATERIAL,
    FINGERPRINT_MISMATCH,
    COMPONENT_COLLISION,
    RESOURCE_LIMIT,
    INVALID_REBUILT_OUTPUT,
    CONFLICTING_SECRET_MATERIAL,
}

public sealed interface NativeOpenPgpUserIdRevocationResult {
    public class Success(
        val keyMaterial: NativeOpenPgpKeyMaterial,
        val certificateIndex: NativeOpenPgpCertificateIndex,
        /**
         * Minimal transferable public certificate containing the revocation.
         * Empty when unchanged or when the mutation is local-only.
         */
        val revocationCertificateArmored: ByteArray,
        /**
         * False when the same effective revocation was already present. A local-only
         * change has this set to true while [revocationCertificateArmored] is empty.
         */
        val changed: Boolean,
        val effectiveAtEpochSeconds: Long,
    ) : NativeOpenPgpUserIdRevocationResult

    public data class Error(
        val reason: NativeOpenPgpUserIdMutationError,
        val retryAtEpochSeconds: Long? = null,
    ) : NativeOpenPgpUserIdRevocationResult
}

public sealed interface NativeOpenPgpUserIdChange {
    public data class Add(
        val userId: String,
    ) : NativeOpenPgpUserIdChange

    public data class MakePrimary(
        val identityId: String,
    ) : NativeOpenPgpUserIdChange
}

public sealed interface NativeOpenPgpUserIdUpdateResult {
    public class Success(
        val keyMaterial: NativeOpenPgpKeyMaterial,
        val certificateIndex: NativeOpenPgpCertificateIndex,
        val changed: Boolean,
    ) : NativeOpenPgpUserIdUpdateResult

    public data class Error(
        val reason: NativeOpenPgpUserIdMutationError,
        val retryAtEpochSeconds: Long? = null,
    ) : NativeOpenPgpUserIdUpdateResult
}

public sealed interface NativeOpenPgpUserIdReplacementResult {
    public class Success(
        val keyMaterial: NativeOpenPgpKeyMaterial,
        val certificateIndex: NativeOpenPgpCertificateIndex,
        /**
         * Minimal transferable certificate containing both replacement statements.
         * Empty when unchanged or when the mutation is local-only.
         */
        val replacementCertificateArmored: ByteArray,
        /**
         * False when the exact replacement was already effective. A local-only
         * change has this set to true while [replacementCertificateArmored] is empty.
         */
        val changed: Boolean,
        val effectiveAtEpochSeconds: Long,
        val oldIdentityId: String,
        val newIdentityId: String,
        val primaryUserId: String,
    ) : NativeOpenPgpUserIdReplacementResult

    public data class Error(
        val reason: NativeOpenPgpUserIdMutationError,
        val retryAtEpochSeconds: Long? = null,
    ) : NativeOpenPgpUserIdReplacementResult
}

public enum class NativeOpenPgpUserIdMutationError {
    EMPTY_PRIVATE_KEY,
    MALFORMED_KEY,
    FINGERPRINT_MISMATCH,
    TARGET_NOT_FOUND,
    TARGET_INACTIVE,
    INVALID_NEW_USER_ID,
    SAME_IDENTITY,
    DUPLICATE_IDENTITY,
    PREVIOUSLY_REVOKED_IDENTITY,
    AMBIGUOUS_PRIMARY,
    UNSUPPORTED_KEY_VERSION,
    PROTECTED_SECRET_KEY,
    MISSING_SELF_SIGNATURE,
    NON_REVOCABLE,
    UNSUPPORTED_TEMPLATE,
    TIME_CONFLICT,
    SIGNATURE_VERIFICATION_FAILED,
    METADATA_RESOLUTION_FAILED,
    INTERNAL_FAILURE,
    CERTIFICATE_REVOKED,
    UNRESOLVED_REVOCATION_AUTHORITY,
    UNSUPPORTED_SIGNING_HASH,

    /** Authenticated certificate policy is ambiguous; advancing the clock cannot resolve it. */
    POLICY_CONFLICT,
    LAST_USER_ID,
}

public sealed interface NativeOpenPgpAgentSignResult {
    public class Success(
        val canonicalSexp: ByteArray,
    ) : NativeOpenPgpAgentSignResult

    public data class Error(
        val reason: NativeOpenPgpAgentError,
    ) : NativeOpenPgpAgentSignResult
}

public sealed interface NativeOpenPgpAgentDecryptResult {
    public class Success(
        val canonicalSexp: ByteArray,
    ) : NativeOpenPgpAgentDecryptResult

    public data class Error(
        val reason: NativeOpenPgpAgentError,
    ) : NativeOpenPgpAgentDecryptResult
}

public enum class NativeOpenPgpAgentError {
    KEY_NOT_FOUND,
    UNSUPPORTED_ALGORITHM,
}

public interface NativeOpenPgpVerificationSession : AutoCloseable {
    /** Supplies at most 64 KiB of the detached signature's body. */
    public fun update(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size - offset,
    )

    /** Finishes and consumes this session, returning the authenticated result. */
    public fun finish(): NativeOpenPgpVerification

    /** Releases this session. This operation is idempotent. */
    override fun close()
}

public interface NativeOpenPgpClearVerificationSession : AutoCloseable {
    /**
     * Supplies at most 64 KiB of the cleartext-signed document and returns
     * the dash-unescaped body bytes recovered so far. The structural line
     * ending before the signature armor and unauthenticated trailing spaces
     * and tabs are excluded. Line endings are preserved as received; the
     * signature covers only the CRLF-canonical form of the text, so their
     * exact bytes are attacker-malleable even in a valid document (GnuPG
     * and RNP recover them the same way). The returned plaintext is
     * provisional until [finish] succeeds.
     */
    public fun update(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size - offset,
    ): ByteArray

    /** Finishes and consumes this session, returning the authenticated result. */
    public fun finish(): NativeOpenPgpClearVerifyResult

    /** Releases this session. This operation is idempotent. */
    override fun close()
}

public class NativeOpenPgpDetachedSignFinal(
    val signature: ByteArray,
    /** OpenPGP hash algorithm ID from the completed signature packet. */
    val hashAlgorithmId: Int,
)

public interface NativeOpenPgpDetachedSigningSession : AutoCloseable {
    /** Supplies at most 64 KiB of the exact file body to sign. */
    public fun update(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size - offset,
    )

    /** Finishes and consumes this session, returning the detached signature. */
    public fun finish(): ByteArray = finishWithMetadata().signature

    /** Finishes and consumes this session, including the digest used by the signer. */
    public fun finishWithMetadata(): NativeOpenPgpDetachedSignFinal

    /** Releases this session. This operation is idempotent. */
    override fun close()
}

public interface NativeOpenPgpClearSigningSession : AutoCloseable {
    /**
     * Supplies at most 64 KiB of UTF-8 cleartext and returns the next
     * cleartext-signature framework chunk. A contiguous run of spaces and
     * tabs across updates is limited to 64 KiB.
     */
    public fun update(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size - offset,
    ): ByteArray

    /** Finishes and consumes this session, returning the armored signature trailer. */
    public fun finish(): ByteArray

    /** Releases this session. This operation is idempotent. */
    override fun close()
}

public interface NativeOpenPgpEncryptionSession : AutoCloseable {
    /** Supplies plaintext and returns the next encrypted output chunk. */
    public fun update(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size - offset,
    ): ByteArray

    /** Finishes and consumes this session, returning final bytes and the selected mode. */
    public fun finish(): NativeOpenPgpEncryptFinal

    /** Releases this session. This operation is idempotent. */
    override fun close()
}

public interface NativeOpenPgpDecryptionSession : AutoCloseable {
    /** Supplies encrypted input and returns provisional plaintext for caller-owned staging. */
    public fun update(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size - offset,
    ): ByteArray

    /**
     * Signals input EOF and returns at most 64 KiB of provisional plaintext.
     * Call repeatedly until empty, then call [finish] before committing plaintext.
     */
    public fun drain(): ByteArray

    /** Authenticates, consumes this session, and returns final provisional plaintext. */
    public fun finish(): NativeOpenPgpDecryptFinal

    /** Releases this session. This operation is idempotent. */
    override fun close()
}

/** Safe, application-internal facade for the OpenPGP read path. */
public object NativeCryptoOpenPgp {
    /** Maximum number of key documents accepted by one native OpenPGP request. */
    public const val MAX_KEY_DOCUMENTS_PER_REQUEST: Int = 64

    /**
     * Maximum plaintext accepted by the in-memory [encrypt] and returned by [decrypt].
     * One MiB of the 16 MiB native envelope remains available for the encoded final chunk and
     * verification metadata. Larger payloads must use [openEncryption] or [openDecryption].
     * Without [NativeCryptoCapability.OPENPGP_MESSAGE_STREAMING], [encrypt] accepts at most 8 MiB.
     */
    public const val MAX_IN_MEMORY_PLAINTEXT_BYTES: Int = 15 * 1024 * 1024

    private const val RSA_3072_KEY_BITS: Int = 3072
    private const val RSA_4096_KEY_BITS: Int = 4096

    /**
     * RSA modulus sizes accepted by the native OpenPGP key generator. This is
     * the source of truth for user-facing key size options; anything offered in
     * the UI must be present in this set.
     */
    public val SUPPORTED_RSA_KEY_BITS: Set<Int> = setOf(
        RSA_3072_KEY_BITS,
        RSA_4096_KEY_BITS,
    )

    public fun parsePublicKeys(
        keyData: ByteArray,
        referenceTimeEpochSeconds: Long? = null,
    ): NativeOpenPgpPublicKeyParseResult {
        requireReferenceTime(referenceTimeEpochSeconds)
        val payload = NativeCrypto.call(
            operationName = "open_pgp_public_key_parse",
            operation = OpenPgpPublicKeyParseOperationProto(
                OpenPgpPublicKeyParseRequestProto(
                    keyData = keyData,
                    referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                ),
            ),
        ).requireBytes("open_pgp_public_key_parse")
        return decodeOpenPgpPublicKeyParseResult("open_pgp_public_key_parse", payload)
    }

    public fun evaluateUserIdCertifications(
        publicKey: ByteArray,
        authorities: List<NativeOpenPgpCertificationAuthority>,
        referenceTimeEpochSeconds: Long? = null,
    ): List<String> {
        require(publicKey.isNotEmpty()) { "OpenPGP public key must not be empty" }
        require(authorities.size < MAX_KEY_DOCUMENTS_PER_REQUEST) {
            "Too many OpenPGP certification authorities"
        }
        authorities.forEach { authority ->
            require(authority.publicKey.isNotEmpty()) {
                "OpenPGP certification authority must not be empty"
            }
            require(authority.primaryFingerprint.isValidOpenPgpFingerprint()) {
                "Invalid OpenPGP certification authority fingerprint"
            }
        }
        requireReferenceTime(referenceTimeEpochSeconds)
        val operation = "open_pgp_user_id_certification_evaluate"
        val payload = NativeCrypto.call(
            operationName = operation,
            operation = OpenPgpUserIdCertificationEvaluateOperationProto(
                OpenPgpUserIdCertificationEvaluateRequestProto(
                    publicKey = publicKey,
                    authorities = authorities.map { authority ->
                        OpenPgpCertificationAuthorityProto(
                            publicKey = authority.publicKey,
                            primaryFingerprint = authority.primaryFingerprint,
                        )
                    },
                    referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                ),
            ),
        ).requireBytes(operation)
        return decodeOpenPgpUserIdCertificationEvaluateResult(operation, payload)
    }

    public fun verifyClearSigned(
        signedDocument: ByteArray,
        publicKeys: List<ByteArray>,
        referenceTimeEpochSeconds: Long? = null,
    ): NativeOpenPgpVerification = verify(
        kind = OpenPgpVerifyKindProto.CLEAR_TEXT,
        content = signedDocument,
        signature = byteArrayOf(),
        publicKeys = publicKeys,
        referenceTimeEpochSeconds = referenceTimeEpochSeconds,
    )

    public fun verifyDetached(
        content: ByteArray,
        signature: ByteArray,
        publicKeys: List<ByteArray>,
        referenceTimeEpochSeconds: Long? = null,
    ): NativeOpenPgpVerification = verify(
        kind = OpenPgpVerifyKindProto.DETACHED,
        content = content,
        signature = signature,
        publicKeys = publicKeys,
        referenceTimeEpochSeconds = referenceTimeEpochSeconds,
    )

    public fun openDetachedVerification(
        signature: ByteArray,
        publicKeys: List<ByteArray>,
        referenceTimeEpochSeconds: Long? = null,
    ): NativeOpenPgpVerificationSession {
        requireReferenceTime(referenceTimeEpochSeconds)
        NativeCrypto.requireCapability(
            NativeCryptoCapability.OPENPGP_DETACHED_VERIFY_STREAMING,
            "open_pgp_detached_verify.stream_open",
        )
        val session = NativeCrypto.openSession(
            operationName = "open_pgp_detached_verify.stream_open",
            operation = OpenPgpDetachedVerifyStreamOpenOperationProto(
                OpenPgpDetachedVerifyStreamOpenRequestProto(
                    signature = signature,
                    publicKeys = publicKeys,
                    referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                ),
            ),
        )
        return NativeOpenPgpVerificationSessionImpl(session)
    }

    public fun openClearVerification(
        publicKeys: List<ByteArray>,
        referenceTimeEpochSeconds: Long? = null,
    ): NativeOpenPgpClearVerificationSession {
        requireReferenceTime(referenceTimeEpochSeconds)
        val session = NativeCrypto.openSession(
            operationName = "open_pgp_clear_verify.stream_open",
            operation = OpenPgpClearVerifyStreamOpenOperationProto(
                OpenPgpClearVerifyStreamOpenRequestProto(
                    publicKeys = publicKeys,
                    referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                ),
            ),
        )
        return NativeOpenPgpClearVerificationSessionImpl(session)
    }

    public fun resolveMetadata(
        privateKeyData: ByteArray?,
        publicKeyData: ByteArray?,
        normalizedFingerprint: String = "",
        candidateRevocationKeys: List<ByteArray> = emptyList(),
        referenceTimeEpochSeconds: Long? = null,
    ): NativeOpenPgpMetadataResolution? {
        requireReferenceTime(referenceTimeEpochSeconds)
        val payload = NativeCrypto.call(
            operationName = "open_pgp_metadata_resolve",
            operation = OpenPgpMetadataResolveOperationProto(
                OpenPgpMetadataResolveRequestProto(
                    privateKeyData = privateKeyData,
                    publicKeyData = publicKeyData,
                    normalizedFingerprint = normalizedFingerprint,
                    candidateRevocationKeys = candidateRevocationKeys,
                    referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                ),
            ),
        ).requireBytes("open_pgp_metadata_resolve")
        return decodeOpenPgpMetadataResolution(
            operation = "open_pgp_metadata_resolve",
            payload = payload,
        )
    }

    public fun generateKey(
        kind: NativeOpenPgpKeyKind,
        userId: String,
        rsaBits: Int = 0,
        creationTimeEpochSeconds: Long,
        expirationSeconds: Long? = null,
        version: NativeOpenPgpKeyVersion = NativeOpenPgpKeyVersion.V4,
    ): NativeOpenPgpKeyMaterial {
        require(userId.isNotBlank()) { "OpenPGP user ID must not be blank" }
        require(creationTimeEpochSeconds >= 0L) { "OpenPGP creation time must not be negative" }
        require(expirationSeconds == null || expirationSeconds in 1L..UInt.MAX_VALUE.toLong()) {
            "OpenPGP expiration must fit an unsigned 32-bit duration"
        }
        when (kind) {
            NativeOpenPgpKeyKind.LEGACY_ED25519_X25519,
            NativeOpenPgpKeyKind.ED25519_X25519,
            NativeOpenPgpKeyKind.ML_DSA_65_ML_KEM_768,
            ->
                require(rsaBits == 0) { "RSA bits must be zero for a modern OpenPGP key" }

            NativeOpenPgpKeyKind.RSA ->
                require(rsaBits in SUPPORTED_RSA_KEY_BITS) {
                    "Unsupported OpenPGP RSA size"
                }
        }
        require(kind.supports(version)) { "OpenPGP key kind does not match its certificate version" }
        val payload = NativeCrypto.call(
            operationName = "open_pgp_key_generate",
            operation = OpenPgpKeyGenerateOperationProto(
                OpenPgpKeyGenerateRequestProto(
                    kind = when (kind) {
                        NativeOpenPgpKeyKind.LEGACY_ED25519_X25519 ->
                            OpenPgpKeyKindProto.LEGACY_ED25519_X25519

                        NativeOpenPgpKeyKind.RSA -> OpenPgpKeyKindProto.RSA
                        NativeOpenPgpKeyKind.ED25519_X25519 -> OpenPgpKeyKindProto.ED25519_X25519
                        NativeOpenPgpKeyKind.ML_DSA_65_ML_KEM_768 ->
                            OpenPgpKeyKindProto.ML_DSA_65_ML_KEM_768
                    },
                    userId = userId,
                    rsaBits = rsaBits,
                    creationTimeEpochSeconds = creationTimeEpochSeconds,
                    expirationSeconds = expirationSeconds?.toUInt(),
                    version = when (version) {
                        NativeOpenPgpKeyVersion.V4 -> OpenPgpKeyVersionProto.V4
                        NativeOpenPgpKeyVersion.V6 -> OpenPgpKeyVersionProto.V6
                    },
                ),
            ),
        ).requireBytes("open_pgp_key_generate")
        return decodePayload<OpenPgpKeyMaterialProto>(
            operation = "open_pgp_key_generate",
            payload = payload,
        ).toPublic(
            operation = "open_pgp_key_generate",
            requirePrivateKey = true,
        )
    }

    /**
     * Imports a secret key and removes the protection of every component. Each
     * encrypted component is unlocked by the first of [passphrasesUtf8] that works.
     */
    public fun importKey(
        keyData: ByteArray,
        passphrasesUtf8: List<ByteArray> = emptyList(),
        referenceTimeEpochSeconds: Long? = null,
    ): NativeOpenPgpKeyImportResult {
        require(passphrasesUtf8.size <= OPEN_PGP_MAX_KEY_IMPORT_PASSPHRASES) {
            "At most $OPEN_PGP_MAX_KEY_IMPORT_PASSPHRASES OpenPGP passphrases are allowed"
        }
        requireReferenceTime(referenceTimeEpochSeconds)
        val payload = NativeCrypto.call(
            operationName = "open_pgp_key_import",
            operation = OpenPgpKeyImportOperationProto(
                OpenPgpKeyImportRequestProto(
                    keyData = keyData,
                    referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                    passphrasesUtf8 = passphrasesUtf8,
                ),
            ),
        ).requireBytes("open_pgp_key_import")
        val result = decodePayload<OpenPgpKeyImportResultProto>(
            operation = "open_pgp_key_import",
            payload = payload,
        )
        return when (val outcome = result.result) {
            is OpenPgpKeyImportSuccessOutcomeProto -> {
                val material = outcome.value.keyMaterial
                    ?: malformedOpenPgp("open_pgp_key_import")
                NativeOpenPgpKeyImportResult.Success(
                    material.toPublic(
                        operation = "open_pgp_key_import",
                        requirePrivateKey = true,
                    ),
                )
            }

            is OpenPgpKeyImportNeedsPassphraseOutcomeProto -> outcome.value.toPublic(
                operation = "open_pgp_key_import",
                passphraseCount = passphrasesUtf8.size,
            )

            is OpenPgpKeyImportErrorOutcomeProto -> NativeOpenPgpKeyImportResult.Error(
                reason = when (outcome.value.reason) {
                    OpenPgpKeyImportErrorReasonProto.EMPTY -> NativeOpenPgpKeyImportError.EMPTY
                    OpenPgpKeyImportErrorReasonProto.UNSUPPORTED_FORMAT ->
                        NativeOpenPgpKeyImportError.UNSUPPORTED_FORMAT

                    OpenPgpKeyImportErrorReasonProto.INVALID_PASSPHRASE ->
                        NativeOpenPgpKeyImportError.INVALID_PASSPHRASE

                    OpenPgpKeyImportErrorReasonProto.MALFORMED_KEY ->
                        NativeOpenPgpKeyImportError.MALFORMED_KEY

                    OpenPgpKeyImportErrorReasonProto.UNSPECIFIED ->
                        malformedOpenPgp("open_pgp_key_import")
                },
            )

            null -> malformedOpenPgp("open_pgp_key_import")
        }
    }

    public fun clearSign(
        content: ByteArray,
        privateKey: ByteArray,
        candidateRevocationKeys: List<ByteArray>,
        preferredFingerprint: String = "",
        signatureTimeEpochSeconds: Long? = null,
        referenceTimeEpochSeconds: Long? = null,
    ): ByteArray = sign(
        kind = OpenPgpSignKindProto.CLEAR_TEXT,
        content = content,
        privateKey = privateKey,
        candidateRevocationKeys = candidateRevocationKeys,
        preferredFingerprint = preferredFingerprint,
        armored = true,
        signatureTimeEpochSeconds = signatureTimeEpochSeconds,
        referenceTimeEpochSeconds = referenceTimeEpochSeconds,
    )

    public fun signDetached(
        content: ByteArray,
        privateKey: ByteArray,
        candidateRevocationKeys: List<ByteArray>,
        preferredFingerprint: String = "",
        armored: Boolean = true,
        signatureTimeEpochSeconds: Long? = null,
        referenceTimeEpochSeconds: Long? = null,
    ): ByteArray = sign(
        kind = OpenPgpSignKindProto.DETACHED,
        content = content,
        privateKey = privateKey,
        candidateRevocationKeys = candidateRevocationKeys,
        preferredFingerprint = preferredFingerprint,
        armored = armored,
        signatureTimeEpochSeconds = signatureTimeEpochSeconds,
        referenceTimeEpochSeconds = referenceTimeEpochSeconds,
    )

    public fun encrypt(
        content: ByteArray,
        publicKeys: List<ByteArray>,
        candidateRevocationKeys: List<ByteArray>,
        signingPrivateKey: ByteArray? = null,
        preferredSigningFingerprint: String = "",
        fileName: String,
        armored: Boolean,
        literalTimeEpochSeconds: Long? = null,
        referenceTimeEpochSeconds: Long? = null,
        enableCompression: Boolean = true,
    ): NativeOpenPgpEncryptResult {
        requireEncryptInputs(
            publicKeys = publicKeys,
            signingPrivateKey = signingPrivateKey,
            preferredSigningFingerprint = preferredSigningFingerprint,
            fileName = fileName,
            literalTimeEpochSeconds = literalTimeEpochSeconds,
            referenceTimeEpochSeconds = referenceTimeEpochSeconds,
        )
        requireInMemoryOpenPgpPlaintextSize(
            operation = "open_pgp_encrypt",
            size = content.size,
        )
        if (content.size > OPEN_PGP_ONE_SHOT_MAX_CONTENT_BYTES) {
            if (NativeCryptoCapability.OPENPGP_MESSAGE_STREAMING !in NativeCrypto.capabilities) {
                throw NativeCryptoException("open_pgp_encrypt", NativeCryptoErrorCode.RESOURCE_LIMIT)
            }
            return encryptStreaming(
                content = content,
                publicKeys = publicKeys,
                candidateRevocationKeys = candidateRevocationKeys,
                signingPrivateKey = signingPrivateKey,
                preferredSigningFingerprint = preferredSigningFingerprint,
                fileName = fileName,
                armored = armored,
                literalTimeEpochSeconds = literalTimeEpochSeconds,
                referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                enableCompression = enableCompression,
            )
        }
        val payload = NativeCrypto.call(
            operationName = "open_pgp_encrypt",
            operation = OpenPgpEncryptOperationProto(
                OpenPgpEncryptRequestProto(
                    content = content,
                    publicKeys = publicKeys,
                    signingPrivateKey = signingPrivateKey,
                    preferredSigningFingerprint = preferredSigningFingerprint,
                    fileName = fileName,
                    armored = armored,
                    literalTimeEpochSeconds = literalTimeEpochSeconds,
                    referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                    enableCompression = enableCompression,
                    candidateRevocationKeys = candidateRevocationKeys,
                ),
            ),
        ).requireBytes("open_pgp_encrypt")
        return decodePayload<OpenPgpEncryptResultProto>(
            operation = "open_pgp_encrypt",
            payload = payload,
        ).toPublic("open_pgp_encrypt")
    }

    private fun encryptStreaming(
        content: ByteArray,
        publicKeys: List<ByteArray>,
        candidateRevocationKeys: List<ByteArray>,
        signingPrivateKey: ByteArray?,
        preferredSigningFingerprint: String,
        fileName: String,
        armored: Boolean,
        literalTimeEpochSeconds: Long?,
        referenceTimeEpochSeconds: Long?,
        enableCompression: Boolean,
    ): NativeOpenPgpEncryptResult {
        val stagedOutputs = mutableListOf<ByteArray>()
        var totalOutputSize = 0L
        var primaryFailure: Throwable? = null
        var resultData: ByteArray? = null
        val session = openEncryption(
            publicKeys = publicKeys,
            candidateRevocationKeys = candidateRevocationKeys,
            signingPrivateKey = signingPrivateKey,
            preferredSigningFingerprint = preferredSigningFingerprint,
            fileName = fileName,
            armored = armored,
            literalTimeEpochSeconds = literalTimeEpochSeconds,
            referenceTimeEpochSeconds = referenceTimeEpochSeconds,
            enableCompression = enableCompression,
        )
        val result = try {
            content.forEachStreamChunk { offset, length ->
                totalOutputSize = stageOutput(
                    operation = "open_pgp_encrypt.stream_update",
                    output = session.update(content, offset, length),
                    stagedOutputs = stagedOutputs,
                    previousTotal = totalOutputSize,
                )
            }

            val final = session.finish()
            totalOutputSize = stageOutput(
                operation = "open_pgp_encrypt.stream_update",
                output = final.data,
                stagedOutputs = stagedOutputs,
                previousTotal = totalOutputSize,
            )
            NativeOpenPgpEncryptResult(
                data = mergeStagedOutputs(
                    stagedOutputs = stagedOutputs,
                    totalOutputSize = totalOutputSize.toInt(),
                ).also { resultData = it },
                protectionMode = final.protectionMode,
            )
        } catch (failure: Throwable) {
            primaryFailure = failure
            resultData?.fill(0)
            throw failure
        } finally {
            stagedOutputs.wipeChunks()
            try {
                session.close()
            } catch (closeFailure: Throwable) {
                if (primaryFailure != null) {
                    primaryFailure.addSuppressed(closeFailure)
                } else {
                    resultData?.fill(0)
                    primaryFailure = closeFailure
                }
            }
        }
        primaryFailure?.let { throw it }
        return result
    }

    /**
     * Decrypts an OpenPGP message. When [allowSignedOnly] is true, unencrypted
     * inline-signed messages are also accepted; unsigned literal packets are
     * always rejected.
     * Backends without [NativeCryptoCapability.OPENPGP_MESSAGE_STREAMING]
     * use the 16 MiB control-envelope limit, including ciphertext and keys, and
     * return bounded, authenticated output. Larger messages require streaming.
     */
    public fun decrypt(
        content: ByteArray,
        privateKeys: List<ByteArray>,
        verificationPublicKeys: List<ByteArray> = emptyList(),
        referenceTimeEpochSeconds: Long? = null,
        allowSignedOnly: Boolean = false,
    ): NativeOpenPgpDecryptResult {
        requireDecryptInputs(
            privateKeys = privateKeys,
            referenceTimeEpochSeconds = referenceTimeEpochSeconds,
            allowSignedOnly = allowSignedOnly,
        )
        if (content.isEmpty()) {
            throw NativeCryptoException(
                operation = "open_pgp_decrypt",
                code = NativeCryptoErrorCode.INVALID_ARGUMENT,
            )
        }
        if (NativeCryptoCapability.OPENPGP_MESSAGE_STREAMING !in NativeCrypto.capabilities) {
            return decryptBounded(
                content = content,
                privateKeys = privateKeys,
                verificationPublicKeys = verificationPublicKeys,
                referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                allowSignedOnly = allowSignedOnly,
            )
        }
        return decryptStreaming(
            content = content,
            privateKeys = privateKeys,
            verificationPublicKeys = verificationPublicKeys,
            referenceTimeEpochSeconds = referenceTimeEpochSeconds,
            allowSignedOnly = allowSignedOnly,
        )
    }

    private fun decryptBounded(
        content: ByteArray,
        privateKeys: List<ByteArray>,
        verificationPublicKeys: List<ByteArray>,
        referenceTimeEpochSeconds: Long?,
        allowSignedOnly: Boolean,
    ): NativeOpenPgpDecryptResult {
        if (content.size > NativeCrypto.MAX_CONTROL_ENVELOPE_BYTES) {
            throw NativeCryptoException("open_pgp_decrypt", NativeCryptoErrorCode.RESOURCE_LIMIT)
        }
        val payload = NativeCrypto.call(
            operationName = "open_pgp_decrypt",
            operation = OpenPgpDecryptOperationProto(
                OpenPgpDecryptRequestProto(
                    content = content,
                    privateKeys = privateKeys,
                    verificationPublicKeys = verificationPublicKeys,
                    referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                    allowSignedOnly = allowSignedOnly,
                ),
            ),
        ).requireBytes("open_pgp_decrypt")
        // OpenPgpDecryptResult and OpenPgpDecryptFinal have identical wire fields.
        // Reuse the final decoder's metadata validation and failure zeroization.
        val result = decodePayload<OpenPgpDecryptFinalProto>("open_pgp_decrypt", payload)
            .toPublicDecryptFinal("open_pgp_decrypt")
        try {
            requireInMemoryOpenPgpPlaintextSize("open_pgp_decrypt", result.data.size)
        } catch (failure: Throwable) {
            result.data.fill(0)
            throw failure
        }
        return NativeOpenPgpDecryptResult(
            data = result.data,
            verification = result.verification,
            metadata = result.metadata,
            encrypted = result.encrypted,
            declaredCharset = result.declaredCharset,
            decryptionKeyFingerprint = result.decryptionKeyFingerprint,
            warnings = result.warnings,
        )
    }

    private fun decryptStreaming(
        content: ByteArray,
        privateKeys: List<ByteArray>,
        verificationPublicKeys: List<ByteArray>,
        referenceTimeEpochSeconds: Long?,
        allowSignedOnly: Boolean,
    ): NativeOpenPgpDecryptResult {
        val stagedPlaintext = BoundedOpenPgpPlaintextAccumulator(
            operation = "open_pgp_decrypt",
            maximumBytes = MAX_IN_MEMORY_PLAINTEXT_BYTES,
        )
        var primaryFailure: Throwable? = null
        var resultData: ByteArray? = null
        var deferredCloseFailure: Throwable? = null
        val session = openDecryption(
            privateKeys = privateKeys,
            verificationPublicKeys = verificationPublicKeys,
            referenceTimeEpochSeconds = referenceTimeEpochSeconds,
            allowSignedOnly = allowSignedOnly,
        )
        val result = try {
            content.forEachStreamChunk { offset, length ->
                stagedPlaintext.stage(session.update(content, offset, length))
            }

            while (true) {
                val chunk = session.drain()
                if (chunk.isEmpty()) break
                stagedPlaintext.stage(chunk)
            }

            val final = session.finish()
            stagedPlaintext.stage(final.data)
            NativeOpenPgpDecryptResult(
                data = stagedPlaintext.commit().also { resultData = it },
                verification = final.verification,
                metadata = final.metadata,
                encrypted = final.encrypted,
                declaredCharset = final.declaredCharset,
                decryptionKeyFingerprint = final.decryptionKeyFingerprint,
                warnings = final.warnings,
            )
        } catch (failure: Throwable) {
            primaryFailure = failure
            resultData?.fill(0)
            throw failure
        } finally {
            stagedPlaintext.close()
            try {
                session.close()
            } catch (closeFailure: Throwable) {
                if (primaryFailure != null) {
                    primaryFailure.addSuppressed(closeFailure)
                } else {
                    resultData?.fill(0)
                    deferredCloseFailure = closeFailure
                }
            }
        }
        return deferredCloseFailure?.let { throw it } ?: result
    }

    public fun openDetachedSigning(
        privateKey: ByteArray,
        candidateRevocationKeys: List<ByteArray>,
        preferredFingerprint: String = "",
        armored: Boolean = true,
        signatureTimeEpochSeconds: Long? = null,
        referenceTimeEpochSeconds: Long? = null,
    ): NativeOpenPgpDetachedSigningSession {
        requireSigningInputs(
            privateKey = privateKey,
            preferredFingerprint = preferredFingerprint,
            signatureTimeEpochSeconds = signatureTimeEpochSeconds,
            referenceTimeEpochSeconds = referenceTimeEpochSeconds,
        )
        return NativeOpenPgpDetachedSigningSessionImpl(
            NativeCrypto.openSession(
                operationName = "open_pgp_detached_sign_with_metadata.stream_open",
                operation = OpenPgpDetachedSignWithMetadataStreamOpenOperationProto(
                    OpenPgpDetachedSignStreamOpenRequestProto(
                        privateKey = privateKey,
                        preferredFingerprint = preferredFingerprint,
                        armored = armored,
                        signatureTimeEpochSeconds = signatureTimeEpochSeconds,
                        referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                        candidateRevocationKeys = candidateRevocationKeys,
                    ),
                ),
            ),
        )
    }

    public fun openClearSigning(
        privateKey: ByteArray,
        candidateRevocationKeys: List<ByteArray>,
        preferredFingerprint: String = "",
        signatureTimeEpochSeconds: Long? = null,
        referenceTimeEpochSeconds: Long? = null,
    ): NativeOpenPgpClearSigningSession {
        requireSigningInputs(
            privateKey = privateKey,
            preferredFingerprint = preferredFingerprint,
            signatureTimeEpochSeconds = signatureTimeEpochSeconds,
            referenceTimeEpochSeconds = referenceTimeEpochSeconds,
        )
        return NativeOpenPgpClearSigningSessionImpl(
            NativeCrypto.openSession(
                operationName = "open_pgp_clear_sign.stream_open",
                operation = OpenPgpClearSignStreamOpenOperationProto(
                    OpenPgpClearSignStreamOpenRequestProto(
                        privateKey = privateKey,
                        preferredFingerprint = preferredFingerprint,
                        signatureTimeEpochSeconds = signatureTimeEpochSeconds,
                        referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                        candidateRevocationKeys = candidateRevocationKeys,
                    ),
                ),
            ),
        )
    }

    public fun openEncryption(
        publicKeys: List<ByteArray>,
        candidateRevocationKeys: List<ByteArray>,
        signingPrivateKey: ByteArray? = null,
        preferredSigningFingerprint: String = "",
        fileName: String,
        armored: Boolean,
        literalTimeEpochSeconds: Long? = null,
        referenceTimeEpochSeconds: Long? = null,
        enableCompression: Boolean = true,
    ): NativeOpenPgpEncryptionSession {
        NativeCrypto.requireCapability(
            NativeCryptoCapability.OPENPGP_MESSAGE_STREAMING,
            "open_pgp_encrypt.stream_open",
        )
        requireEncryptInputs(
            publicKeys = publicKeys,
            signingPrivateKey = signingPrivateKey,
            preferredSigningFingerprint = preferredSigningFingerprint,
            fileName = fileName,
            literalTimeEpochSeconds = literalTimeEpochSeconds,
            referenceTimeEpochSeconds = referenceTimeEpochSeconds,
        )
        return NativeOpenPgpEncryptionSessionImpl(
            NativeCrypto.openSession(
                operationName = "open_pgp_encrypt.stream_open",
                operation = OpenPgpEncryptStreamOpenOperationProto(
                    OpenPgpEncryptStreamOpenRequestProto(
                        publicKeys = publicKeys,
                        signingPrivateKey = signingPrivateKey,
                        preferredSigningFingerprint = preferredSigningFingerprint,
                        fileName = fileName,
                        armored = armored,
                        literalTimeEpochSeconds = literalTimeEpochSeconds,
                        referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                        enableCompression = enableCompression,
                        candidateRevocationKeys = candidateRevocationKeys,
                    ),
                ),
            ),
        )
    }

    /**
     * Opens a decryption stream. When [allowSignedOnly] is true, unencrypted
     * inline-signed messages are also accepted; unsigned literal packets are
     * always rejected. [stagingDirectory] enables disk-backed staging for large
     * legacy encrypted messages and must name an application-private writable directory.
     */
    public fun openDecryption(
        privateKeys: List<ByteArray>,
        verificationPublicKeys: List<ByteArray> = emptyList(),
        referenceTimeEpochSeconds: Long? = null,
        allowSignedOnly: Boolean = false,
        stagingDirectory: String? = null,
    ): NativeOpenPgpDecryptionSession {
        NativeCrypto.requireCapability(
            NativeCryptoCapability.OPENPGP_MESSAGE_STREAMING,
            "open_pgp_decrypt.stream_open",
        )
        requireDecryptInputs(
            privateKeys = privateKeys,
            referenceTimeEpochSeconds = referenceTimeEpochSeconds,
            allowSignedOnly = allowSignedOnly,
        )
        return NativeOpenPgpDecryptionSessionImpl(
            NativeCrypto.openSession(
                operationName = "open_pgp_decrypt.stream_open",
                operation = OpenPgpDecryptStreamOpenOperationProto(
                    OpenPgpDecryptStreamOpenRequestProto(
                        privateKeys = privateKeys,
                        verificationPublicKeys = verificationPublicKeys,
                        referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                        allowSignedOnly = allowSignedOnly,
                        stagingDirectory = stagingDirectory,
                    ),
                ),
            ),
        )
    }

    public fun updateExpiration(
        privateKey: ByteArray,
        publicKey: ByteArray,
        expectedPrimaryFingerprint: String,
        componentFingerprints: List<String>,
        expiresAtEpochSeconds: Long?,
        candidateRevocationKeys: List<ByteArray>,
        referenceTimeEpochSeconds: Long,
    ): NativeOpenPgpExpirationUpdateResult {
        require(referenceTimeEpochSeconds >= 0L) {
            "OpenPGP reference time must not be negative"
        }
        require(expiresAtEpochSeconds == null || expiresAtEpochSeconds >= 0L) {
            "OpenPGP expiration time must not be negative"
        }
        val payload = NativeCrypto.call(
            operationName = "open_pgp_expiration_update",
            operation = OpenPgpExpirationUpdateOperationProto(
                OpenPgpExpirationUpdateRequestProto(
                    privateKey = privateKey,
                    publicKey = publicKey,
                    expectedPrimaryFingerprint = expectedPrimaryFingerprint,
                    componentFingerprints = componentFingerprints,
                    expiresAtEpochSeconds = expiresAtEpochSeconds,
                    candidateRevocationKeys = candidateRevocationKeys,
                    referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                ),
            ),
        ).requireBytes("open_pgp_expiration_update")
        val result = decodePayload<OpenPgpExpirationUpdateResultProto>(
            operation = "open_pgp_expiration_update",
            payload = payload,
        )
        return result.toPublicExpirationUpdateResult("open_pgp_expiration_update")
    }

    /**
     * Unions local certificate evidence while exposing ordinary transferable
     * public and secret objects through separate optional fields.
     */
    public fun reconcileCertificateMaterialV2(
        expectedPrimaryFingerprint: String,
        existingPublicCertificate: ByteArray?,
        incomingPublicCertificate: ByteArray?,
        existingSecretCertificate: ByteArray?,
        incomingSecretCertificate: ByteArray?,
    ): NativeOpenPgpCertificateMaterialReconcileV2Result {
        require(expectedPrimaryFingerprint.isNotEmpty()) {
            "Expected OpenPGP primary fingerprint must not be empty"
        }
        requirePreferredFingerprint(expectedPrimaryFingerprint)
        val operation = "open_pgp_certificate_material_reconcile_v2"
        val payload =
            NativeCrypto
                .call(
                    operationName = operation,
                    operation =
                        OpenPgpCertificateMaterialReconcileV2OperationProto(
                            OpenPgpCertificateMaterialReconcileV2RequestProto(
                                expectedPrimaryFingerprint = expectedPrimaryFingerprint,
                                existingPublicCertificate = existingPublicCertificate,
                                incomingPublicCertificate = incomingPublicCertificate,
                                existingSecretCertificate = existingSecretCertificate,
                                incomingSecretCertificate = incomingSecretCertificate,
                            ),
                        ),
                ).requireBytes(operation)
        return decodePayload<OpenPgpCertificateMaterialReconcileV2ResultProto>(
            operation = operation,
            payload = payload,
        ).toPublicCertificateMaterialReconcileV2Result(
            operation = operation,
            expectedPrimaryFingerprint = expectedPrimaryFingerprint,
            expectedInputPresence =
                listOf(
                    existingPublicCertificate != null,
                    incomingPublicCertificate != null,
                    existingSecretCertificate != null,
                    incomingSecretCertificate != null,
                ),
        )
    }

    /** Creates a signed certification revocation for one exact textual User ID. */
    public fun revokeUserId(
        privateKey: ByteArray,
        publicKey: ByteArray,
        expectedPrimaryFingerprint: String,
        identityId: String,
        candidateRevocationKeys: List<ByteArray>,
        referenceTimeEpochSeconds: Long,
    ): NativeOpenPgpUserIdRevocationResult {
        require(referenceTimeEpochSeconds >= 0L) {
            "OpenPGP reference time must not be negative"
        }
        requirePreferredFingerprint(expectedPrimaryFingerprint)
        requireOpenPgpIdentityId(identityId)
        val operation = "open_pgp_user_id_revocation"
        val payload =
            NativeCrypto
                .call(
                    operationName = operation,
                    operation =
                        OpenPgpUserIdRevocationOperationProto(
                            OpenPgpUserIdRevocationRequestProto(
                                privateKey = privateKey,
                                publicKey = publicKey,
                                expectedPrimaryFingerprint = expectedPrimaryFingerprint,
                                identityId = identityId,
                                candidateRevocationKeys = candidateRevocationKeys,
                                referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                            ),
                        ),
                ).requireBytes(operation)
        return decodePayload<OpenPgpUserIdRevocationResultProto>(
            operation = operation,
            payload = payload,
        ).toPublicUserIdRevocationResult(
            operation = operation,
            expectedPrimaryFingerprint = expectedPrimaryFingerprint,
        )
    }

    /** Self-certifies [newUserId] and retires [oldIdentityId] atomically. */
    public fun replaceUserId(
        privateKey: ByteArray,
        publicKey: ByteArray,
        expectedPrimaryFingerprint: String,
        oldIdentityId: String,
        newUserId: String,
        candidateRevocationKeys: List<ByteArray>,
        referenceTimeEpochSeconds: Long,
    ): NativeOpenPgpUserIdReplacementResult {
        require(referenceTimeEpochSeconds >= 0L) {
            "OpenPGP reference time must not be negative"
        }
        requirePreferredFingerprint(expectedPrimaryFingerprint)
        requireOpenPgpIdentityId(oldIdentityId)
        val operation = "open_pgp_user_id_replacement"
        val payload =
            NativeCrypto
                .call(
                    operationName = operation,
                    operation =
                        OpenPgpUserIdReplacementOperationProto(
                            OpenPgpUserIdReplacementRequestProto(
                                privateKey = privateKey,
                                publicKey = publicKey,
                                expectedPrimaryFingerprint = expectedPrimaryFingerprint,
                                oldIdentityId = oldIdentityId,
                                newUserId = newUserId,
                                candidateRevocationKeys = candidateRevocationKeys,
                                referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                            ),
                        ),
                ).requireBytes(operation)
        return decodePayload<OpenPgpUserIdReplacementResultProto>(
            operation = operation,
            payload = payload,
        ).toPublicUserIdReplacementResult(
            operation = operation,
            expectedPrimaryFingerprint = expectedPrimaryFingerprint,
        )
    }

    /** Adds an identity or selects the primary identity without retiring another identity. */
    public fun updateUserId(
        privateKey: ByteArray,
        publicKey: ByteArray,
        expectedPrimaryFingerprint: String,
        change: NativeOpenPgpUserIdChange,
        candidateRevocationKeys: List<ByteArray>,
        referenceTimeEpochSeconds: Long,
    ): NativeOpenPgpUserIdUpdateResult {
        require(referenceTimeEpochSeconds >= 0L) { "OpenPGP reference time must not be negative" }
        requirePreferredFingerprint(expectedPrimaryFingerprint)
        val changeProto = when (change) {
            is NativeOpenPgpUserIdChange.Add -> OpenPgpUserIdAddChangeProto(change.userId)
            is NativeOpenPgpUserIdChange.MakePrimary -> {
                requireOpenPgpIdentityId(change.identityId)
                OpenPgpUserIdPrimaryChangeProto(change.identityId)
            }
        }
        val operation = "open_pgp_user_id_update"
        val payload = NativeCrypto.call(
            operationName = operation,
            operation = OpenPgpUserIdUpdateOperationProto(
                OpenPgpUserIdUpdateRequestProto(
                    privateKey = privateKey,
                    publicKey = publicKey,
                    expectedPrimaryFingerprint = expectedPrimaryFingerprint,
                    candidateRevocationKeys = candidateRevocationKeys,
                    referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                    change = changeProto,
                ),
            ),
        ).requireBytes(operation)
        return decodePayload<OpenPgpUserIdUpdateResultProto>(operation, payload)
            .toPublicUserIdUpdateResult(operation, expectedPrimaryFingerprint)
    }

    public fun agentSignHash(
        privateKey: ByteArray,
        preferredFingerprint: String,
        hashAlgorithm: String,
        hash: ByteArray,
        candidateRevocationKeys: List<ByteArray>,
    ): NativeOpenPgpAgentSignResult {
        require(privateKey.isNotEmpty()) { "OpenPGP private key must not be empty" }
        val payload = NativeCrypto.call(
            operationName = "open_pgp_agent_sign",
            operation = OpenPgpAgentSignOperationProto(
                OpenPgpAgentSignRequestProto(
                    privateKey = privateKey,
                    preferredFingerprint = preferredFingerprint,
                    hashAlgorithm = hashAlgorithm,
                    hash = hash,
                    candidateRevocationKeys = candidateRevocationKeys,
                ),
            ),
        ).requireBytes("open_pgp_agent_sign")
        val result = decodePayload<OpenPgpAgentSignResultProto>(
            operation = "open_pgp_agent_sign",
            payload = payload,
        )
        return when (val outcome = result.result) {
            is OpenPgpAgentSignSuccessOutcomeProto -> {
                if (outcome.value.canonicalSexp.isEmpty()) {
                    malformedOpenPgp("open_pgp_agent_sign")
                }
                NativeOpenPgpAgentSignResult.Success(outcome.value.canonicalSexp)
            }

            is OpenPgpAgentSignErrorOutcomeProto -> NativeOpenPgpAgentSignResult.Error(
                outcome.value.reason.toPublic("open_pgp_agent_sign"),
            )

            null -> malformedOpenPgp("open_pgp_agent_sign")
        }
    }

    public fun agentDecrypt(
        privateKey: ByteArray,
        preferredFingerprint: String,
        ciphertext: ByteArray,
        unwrapEcdh: Boolean,
    ): NativeOpenPgpAgentDecryptResult {
        require(privateKey.isNotEmpty()) { "OpenPGP private key must not be empty" }
        val payload = NativeCrypto.call(
            operationName = "open_pgp_agent_decrypt",
            operation = OpenPgpAgentDecryptOperationProto(
                OpenPgpAgentDecryptRequestProto(
                    privateKey = privateKey,
                    preferredFingerprint = preferredFingerprint,
                    ciphertext = ciphertext,
                    unwrapEcdh = unwrapEcdh,
                ),
            ),
        ).requireBytes("open_pgp_agent_decrypt")
        val result = decodePayload<OpenPgpAgentDecryptResultProto>(
            operation = "open_pgp_agent_decrypt",
            payload = payload,
        )
        return when (val outcome = result.result) {
            is OpenPgpAgentDecryptSuccessOutcomeProto -> {
                if (outcome.value.canonicalSexp.isEmpty()) {
                    malformedOpenPgp("open_pgp_agent_decrypt")
                }
                NativeOpenPgpAgentDecryptResult.Success(outcome.value.canonicalSexp)
            }

            is OpenPgpAgentDecryptErrorOutcomeProto -> NativeOpenPgpAgentDecryptResult.Error(
                outcome.value.reason.toPublic("open_pgp_agent_decrypt"),
            )

            null -> malformedOpenPgp("open_pgp_agent_decrypt")
        }
    }

    private fun sign(
        kind: OpenPgpSignKindProto,
        content: ByteArray,
        privateKey: ByteArray,
        candidateRevocationKeys: List<ByteArray>,
        preferredFingerprint: String,
        armored: Boolean,
        signatureTimeEpochSeconds: Long?,
        referenceTimeEpochSeconds: Long?,
    ): ByteArray {
        requireSigningInputs(
            privateKey = privateKey,
            preferredFingerprint = preferredFingerprint,
            signatureTimeEpochSeconds = signatureTimeEpochSeconds,
            referenceTimeEpochSeconds = referenceTimeEpochSeconds,
        )
        val result = NativeCrypto.call(
            operationName = "open_pgp_sign",
            operation = OpenPgpSignOperationProto(
                OpenPgpSignRequestProto(
                    kind = kind,
                    content = content,
                    privateKey = privateKey,
                    preferredFingerprint = preferredFingerprint,
                    armored = armored,
                    signatureTimeEpochSeconds = signatureTimeEpochSeconds,
                    referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                    candidateRevocationKeys = candidateRevocationKeys,
                ),
            ),
        ).requireBytes("open_pgp_sign")
        if (result.isEmpty()) malformedOpenPgp("open_pgp_sign")
        return result
    }

    private fun verify(
        kind: OpenPgpVerifyKindProto,
        content: ByteArray,
        signature: ByteArray,
        publicKeys: List<ByteArray>,
        referenceTimeEpochSeconds: Long?,
    ): NativeOpenPgpVerification {
        requireReferenceTime(referenceTimeEpochSeconds)
        val payload = NativeCrypto.call(
            operationName = "open_pgp_verify",
            operation = OpenPgpVerifyOperationProto(
                OpenPgpVerifyRequestProto(
                    kind = kind,
                    content = content,
                    signature = signature,
                    publicKeys = publicKeys,
                    referenceTimeEpochSeconds = referenceTimeEpochSeconds,
                ),
            ),
        ).requireBytes("open_pgp_verify")
        return decodeOpenPgpVerification("open_pgp_verify", payload)
    }
}

internal class BoundedOpenPgpPlaintextAccumulator(
    private val operation: String,
    private val maximumBytes: Int,
) : AutoCloseable {
    private val chunks = mutableListOf<ByteArray>()
    private var size = 0
    private var closed = false

    init {
        require(maximumBytes >= 0) { "Maximum OpenPGP plaintext size must not be negative" }
    }

    /** Takes ownership of [output], including when the plaintext limit is exceeded. */
    fun stage(output: ByteArray) {
        check(!closed) { "OpenPGP plaintext accumulator is closed" }
        if (output.size > maximumBytes - size) {
            output.fill(0)
            clear()
            throw NativeCryptoException(
                operation = operation,
                code = NativeCryptoErrorCode.RESOURCE_LIMIT,
            )
        }
        chunks.stageChunk(output)
        size += output.size
    }

    fun commit(): ByteArray {
        check(!closed) { "OpenPGP plaintext accumulator is closed" }
        var result: ByteArray? = null
        try {
            val destination = ByteArray(size)
            result = destination
            var offset = 0
            chunks.forEach { chunk ->
                chunk.copyInto(destination, destinationOffset = offset)
                offset += chunk.size
            }
            return destination
        } catch (failure: Throwable) {
            result?.fill(0)
            throw failure
        } finally {
            clear()
            closed = true
        }
    }

    override fun close() {
        if (closed) return
        clear()
        closed = true
    }

    private fun clear() {
        chunks.wipeChunks()
        chunks.clear()
        size = 0
    }
}

private fun requireInMemoryOpenPgpPlaintextSize(
    operation: String,
    size: Int,
) {
    if (size > NativeCryptoOpenPgp.MAX_IN_MEMORY_PLAINTEXT_BYTES) {
        throw NativeCryptoException(
            operation = operation,
            code = NativeCryptoErrorCode.RESOURCE_LIMIT,
        )
    }
}

/**
 * Keeps one-shot armored encryption comfortably below the 16 MiB response envelope after
 * base64 expansion and packet overhead. Larger payloads use the unbounded streaming transport.
 */
internal const val OPEN_PGP_ONE_SHOT_MAX_CONTENT_BYTES: Int = 8 * 1024 * 1024

private class NativeOpenPgpVerificationSessionImpl(
    private val delegate: NativeCryptoSession,
) : NativeOpenPgpVerificationSession {
    override fun update(
        data: ByteArray,
        offset: Int,
        length: Int,
    ) {
        val output = delegate.update(data, offset, length)
        if (output.isNotEmpty()) {
            output.fill(0)
            malformedOpenPgp("open_pgp_detached_verify.stream_update")
        }
    }

    override fun finish(): NativeOpenPgpVerification = decodeOpenPgpVerification(
        operation = "open_pgp_detached_verify.stream_finish",
        payload = delegate.finish(),
    )

    override fun close() {
        delegate.close()
    }
}

private class NativeOpenPgpClearVerificationSessionImpl(
    private val delegate: NativeCryptoSession,
) : NativeOpenPgpClearVerificationSession {
    override fun update(
        data: ByteArray,
        offset: Int,
        length: Int,
    ): ByteArray = delegate.update(data, offset, length)

    override fun finish(): NativeOpenPgpClearVerifyResult {
        val operation = "open_pgp_clear_verify.stream_finish"
        val result = decodePayload<OpenPgpClearVerifyResultProto>(
            operation = operation,
            payload = delegate.finish(),
        )
        val verification = result.verification
            ?: malformedOpenPgp(operation)
        return NativeOpenPgpClearVerifyResult(
            verification = verification.toPublic(operation),
            bodyValidUtf8 = result.bodyValidUtf8,
        )
    }

    override fun close() {
        delegate.close()
    }
}

private class NativeOpenPgpDetachedSigningSessionImpl(
    private val delegate: NativeCryptoSession,
) : NativeOpenPgpDetachedSigningSession {
    override fun update(
        data: ByteArray,
        offset: Int,
        length: Int,
    ) {
        val output = delegate.update(data, offset, length)
        if (output.isNotEmpty()) {
            output.fill(0)
            malformedOpenPgp("open_pgp_detached_sign_with_metadata.stream_update")
        }
    }

    override fun finishWithMetadata(): NativeOpenPgpDetachedSignFinal {
        val operation = "open_pgp_detached_sign_with_metadata.stream_finish"
        return decodePayload<OpenPgpDetachedSignFinalProto>(operation, delegate.finish())
            .toPublicDetachedSignFinal(operation)
    }

    override fun close() {
        delegate.close()
    }
}

internal fun OpenPgpDetachedSignFinalProto.toPublicDetachedSignFinal(
    operation: String,
): NativeOpenPgpDetachedSignFinal {
    if (signature.isEmpty() || hashAlgorithmId !in 1..UByte.MAX_VALUE.toInt()) {
        signature.fill(0)
        malformedOpenPgp(operation)
    }
    return NativeOpenPgpDetachedSignFinal(signature, hashAlgorithmId)
}

private class NativeOpenPgpClearSigningSessionImpl(
    private val delegate: NativeCryptoSession,
) : NativeOpenPgpClearSigningSession {
    override fun update(
        data: ByteArray,
        offset: Int,
        length: Int,
    ): ByteArray = delegate.update(data, offset, length)

    override fun finish(): ByteArray = delegate.finish().also { trailer ->
        if (trailer.isEmpty()) malformedOpenPgp("open_pgp_clear_sign.stream_finish")
    }

    override fun close() {
        delegate.close()
    }
}

private class NativeOpenPgpEncryptionSessionImpl(
    private val delegate: NativeCryptoSession,
) : NativeOpenPgpEncryptionSession {
    override fun update(
        data: ByteArray,
        offset: Int,
        length: Int,
    ): ByteArray = delegate.update(data, offset, length)

    override fun finish(): NativeOpenPgpEncryptFinal {
        val payload = delegate.finish()
        return decodePayload<OpenPgpEncryptFinalProto>(
            operation = "open_pgp_encrypt.stream_finish",
            payload = payload,
        ).toPublic("open_pgp_encrypt.stream_finish")
    }

    override fun close() {
        delegate.close()
    }
}

private class NativeOpenPgpDecryptionSessionImpl(
    private val delegate: NativeCryptoSession,
) : NativeOpenPgpDecryptionSession {
    override fun update(
        data: ByteArray,
        offset: Int,
        length: Int,
    ): ByteArray = delegate.update(data, offset, length)

    override fun drain(): ByteArray = delegate.drain()

    override fun finish(): NativeOpenPgpDecryptFinal {
        val payload = delegate.finish()
        return decodePayload<OpenPgpDecryptFinalProto>(
            operation = "open_pgp_decrypt.stream_finish",
            payload = payload,
        ).toPublicDecryptFinal("open_pgp_decrypt.stream_finish")
    }

    override fun close() {
        delegate.close()
    }
}

private fun OpenPgpKeyMaterialProto.toPublic(
    operation: String,
    requirePrivateKey: Boolean,
): NativeOpenPgpKeyMaterial {
    var ownershipTransferred = false
    return try {
        requireOpenPgpFingerprint(operation, fingerprint)
        if (publicKeyArmored.isEmpty() || (requirePrivateKey && privateKeyArmored.isEmpty())) {
            malformedOpenPgp(operation)
        }
        NativeOpenPgpKeyMaterial(
            privateKeyArmored = privateKeyArmored,
            publicKeyArmored = publicKeyArmored,
            fingerprint = fingerprint,
        ).also {
            ownershipTransferred = true
        }
    } finally {
        if (!ownershipTransferred) clearSensitiveData()
    }
}

internal fun OpenPgpExpirationUpdateResultProto.toPublicExpirationUpdateResult(
    operation: String,
): NativeOpenPgpExpirationUpdateResult = when (val outcome = result) {
    is OpenPgpExpirationUpdateSuccessOutcomeProto -> {
        val keyMaterial = outcome.value.keyMaterial ?: malformedOpenPgp(operation)
        var ownershipTransferred = false
        try {
            val certificateIndex = outcome.value.certificateIndex?.toPublic(operation)
                ?: malformedOpenPgp(operation)
            NativeOpenPgpExpirationUpdateResult.Success(
                keyMaterial = keyMaterial.toPublic(
                    operation = operation,
                    requirePrivateKey = true,
                ),
                certificateIndex = certificateIndex,
            ).also {
                ownershipTransferred = true
            }
        } finally {
            if (!ownershipTransferred) keyMaterial.clearSensitiveData()
        }
    }

    is OpenPgpExpirationUpdateErrorOutcomeProto ->
        NativeOpenPgpExpirationUpdateResult.Error(
            reason = outcome.value.reason.toPublic(operation),
            retryAtEpochSeconds = outcome.value.validatedRetryAt(operation),
        )

    null -> malformedOpenPgp(operation)
}

private fun OpenPgpKeyMaterialProto.clearSensitiveData() {
    privateKeyArmored.fill(0)
    publicKeyArmored.fill(0)
}

private fun hasConsistentPrimaryFingerprint(
    keyMaterial: OpenPgpKeyMaterialProto,
    certificateIndex: NativeOpenPgpCertificateIndex,
    expectedPrimaryFingerprint: String,
): Boolean {
    val actualPrimaryFingerprint = keyMaterial.fingerprint
    if (actualPrimaryFingerprint != certificateIndex.primaryFingerprint) return false
    return expectedPrimaryFingerprint.isEmpty() ||
        actualPrimaryFingerprint == expectedPrimaryFingerprint
}

internal fun OpenPgpCertificateMaterialReconcileV2ResultProto
    .toPublicCertificateMaterialReconcileV2Result(
        operation: String,
        expectedPrimaryFingerprint: String,
        expectedInputPresence: List<Boolean>,
    ): NativeOpenPgpCertificateMaterialReconcileV2Result =
    when (val outcome = result) {
        is OpenPgpCertificateMaterialReconcileV2SuccessOutcomeProto ->
            outcome.value.toPublicCertificateMaterialReconcileV2Success(
                operation = operation,
                expectedPrimaryFingerprint = expectedPrimaryFingerprint,
                expectedInputPresence = expectedInputPresence,
            )

        is OpenPgpCertificateMaterialReconcileV2ErrorOutcomeProto ->
            NativeOpenPgpCertificateMaterialReconcileV2Result.Error(
                failure = outcome.value.toPublicCertificateMaterialReconcileFailure(operation),
            )

        null -> malformedOpenPgp(operation)
    }

private fun OpenPgpCertificateMaterialReconcileV2SuccessProto
    .toPublicCertificateMaterialReconcileV2Success(
        operation: String,
        expectedPrimaryFingerprint: String,
        expectedInputPresence: List<Boolean>,
    ): NativeOpenPgpCertificateMaterialReconcileV2Result.Success {
    val outputs = OwnedReconcileV2Outputs(this)
    val withheldSet = withheldReasons.toPublicWithheldReasons(operation, outputs)
    validateReconcileV2Success(
        operation = operation,
        expectedPrimaryFingerprint = expectedPrimaryFingerprint,
        expectedInputPresence = expectedInputPresence,
        outputs = outputs,
        withheldSet = withheldSet,
    )
    requireOpenPgpFingerprint(operation, primaryFingerprint)
    val publicContributions = contributions
        ?.toPublicCertificateMaterialContributions(
            operation = operation,
            expectedInputPresence = expectedInputPresence,
            clearOwnedOutputs = outputs::clear,
        )
        ?: outputs.malformed(operation)
    return NativeOpenPgpCertificateMaterialReconcileV2Result.Success(
        localPublicMaterial = localPublicMaterial,
        localSecretMaterial = localSecretMaterial,
        transferablePublicCertificate = transferablePublicCertificate,
        transferableSecretKey = transferableSecretKey,
        primaryFingerprint = primaryFingerprint,
        contributions = publicContributions,
        withheldReasons = withheldSet,
    )
}

private fun OpenPgpCertificateMaterialReconcileV2SuccessProto.validateReconcileV2Success(
    operation: String,
    expectedPrimaryFingerprint: String,
    expectedInputPresence: List<Boolean>,
    outputs: OwnedReconcileV2Outputs,
    withheldSet: Set<NativeOpenPgpCertificateMaterialWithheldReason>,
) {
    validateReconcileV2InputPresence(operation, expectedInputPresence, outputs)
    validateReconcileV2OutputMaterial(operation, expectedPrimaryFingerprint, outputs)
    if (!contributions.isComplete()) outputs.malformed(operation)
    validateReconcileV2WithheldReasons(operation, outputs, withheldSet)
}

private fun OpenPgpCertificateMaterialReconcileV2SuccessProto.validateReconcileV2InputPresence(
    operation: String,
    expectedInputPresence: List<Boolean>,
    outputs: OwnedReconcileV2Outputs,
) {
    if (expectedInputPresence.size != OPEN_PGP_RECONCILE_INPUT_COUNT) outputs.malformed(operation)
    val hasSecretInput = expectedInputPresence[EXISTING_SECRET_INPUT_INDEX] ||
        expectedInputPresence[INCOMING_SECRET_INPUT_INDEX]
    if (hasSecretInput != (localSecretMaterial != null)) outputs.malformed(operation)
}

private fun OpenPgpCertificateMaterialReconcileV2SuccessProto.validateReconcileV2OutputMaterial(
    operation: String,
    expectedPrimaryFingerprint: String,
    outputs: OwnedReconcileV2Outputs,
) {
    if (localPublicMaterial.isEmpty() || localSecretMaterial?.isEmpty() == true) outputs.malformed(operation)
    if (transferablePublicCertificate?.isEmpty() == true) outputs.malformed(operation)
    if (transferableSecretKey?.isEmpty() == true) outputs.malformed(operation)
    if (primaryFingerprint != expectedPrimaryFingerprint) outputs.malformed(operation)
    if (transferableSecretKey != null && localSecretMaterial == null) outputs.malformed(operation)
    if (transferableSecretKey != null && transferablePublicCertificate == null) outputs.malformed(operation)
}

private fun OpenPgpCertificateMaterialReconcileV2SuccessProto.validateReconcileV2WithheldReasons(
    operation: String,
    outputs: OwnedReconcileV2Outputs,
    withheldSet: Set<NativeOpenPgpCertificateMaterialWithheldReason>,
) {
    val noTransferablePublic =
        NativeOpenPgpCertificateMaterialWithheldReason.NO_TRANSFERABLE_PUBLIC_CERTIFICATE in withheldSet
    val localPublicWithheld = transferablePublicCertificate != null &&
        !localPublicMaterial.contentEquals(transferablePublicCertificate)
    val secretWithheld = localSecretMaterial != null &&
        (transferableSecretKey == null || !localSecretMaterial.contentEquals(transferableSecretKey))
    if (noTransferablePublic != (transferablePublicCertificate == null)) outputs.malformed(operation)
    if (hasLocalPublicWithheldReason(withheldSet) != localPublicWithheld) outputs.malformed(operation)
    if (hasSecretWithheldReason(withheldSet) != secretWithheld) outputs.malformed(operation)
}

private fun OpenPgpCertificateMaterialContributionsProto?.isComplete(): Boolean =
    this != null && publicContributionsArePresent() && secretContributionsArePresent()

private fun OpenPgpCertificateMaterialContributionsProto.publicContributionsArePresent(): Boolean =
    existingPublic != null && incomingPublic != null

private fun OpenPgpCertificateMaterialContributionsProto.secretContributionsArePresent(): Boolean =
    existingSecret != null && incomingSecret != null

private fun hasLocalPublicWithheldReason(
    reasons: Set<NativeOpenPgpCertificateMaterialWithheldReason>,
): Boolean = NativeOpenPgpCertificateMaterialWithheldReason.LOCAL_PUBLIC_EVIDENCE in reasons

private fun hasSecretWithheldReason(
    reasons: Set<NativeOpenPgpCertificateMaterialWithheldReason>,
): Boolean = NativeOpenPgpCertificateMaterialWithheldReason.SECRET_MATERIAL_NOT_TRANSFERABLE in reasons

private fun OpenPgpCertificateMaterialContributionsProto.toPublicCertificateMaterialContributions(
    operation: String,
    expectedInputPresence: List<Boolean>,
    clearOwnedOutputs: () -> Unit,
): NativeOpenPgpCertificateMaterialContributions {
    fun malformedContribution(): Nothing {
        clearOwnedOutputs()
        malformedOpenPgp(operation)
    }
    return NativeOpenPgpCertificateMaterialContributions(
        existingPublic = (existingPublic ?: malformedContribution())
            .toPublicCertificateMaterialContribution(
                operation,
                expectedInputPresence[EXISTING_PUBLIC_INPUT_INDEX],
                secretInput = false,
                clearOwnedOutputs,
            ),
        incomingPublic = (incomingPublic ?: malformedContribution())
            .toPublicCertificateMaterialContribution(
                operation,
                expectedInputPresence[INCOMING_PUBLIC_INPUT_INDEX],
                secretInput = false,
                clearOwnedOutputs,
            ),
        existingSecret = (existingSecret ?: malformedContribution())
            .toPublicCertificateMaterialContribution(
                operation,
                expectedInputPresence[EXISTING_SECRET_INPUT_INDEX],
                secretInput = true,
                clearOwnedOutputs,
            ),
        incomingSecret = (incomingSecret ?: malformedContribution())
            .toPublicCertificateMaterialContribution(
                operation,
                expectedInputPresence[INCOMING_SECRET_INPUT_INDEX],
                secretInput = true,
                clearOwnedOutputs,
            ),
    )
}

private fun OpenPgpCertificateMaterialReconcileErrorProto
    .toPublicCertificateMaterialReconcileFailure(
        operation: String,
    ): NativeOpenPgpCertificateMaterialReconcileFailure {
    val existingPublic = existingPublicInputError.toPublicCertificateInputError()
    val incomingPublic = incomingPublicInputError.toPublicCertificateInputError()
    val existingSecret = existingSecretInputError.toPublicCertificateInputError()
    val incomingSecret = incomingSecretInputError.toPublicCertificateInputError()
    val pair = pairError.toPublicCertificatePairError()
    val inputFailure = NativeOpenPgpCertificateMaterialReconcileFailure.InvalidInputs(
        existingPublic = existingPublic,
        incomingPublic = incomingPublic,
        existingSecret = existingSecret,
        incomingSecret = incomingSecret,
    )
    val hasInputError = inputFailure.hasAnyInputError()
    if (hasInputError == (pair != null)) malformedOpenPgp(operation)
    return if (hasInputError) {
        inputFailure
    } else {
        NativeOpenPgpCertificateMaterialReconcileFailure.Pair(
            pair ?: malformedOpenPgp(operation),
        )
    }
}

private fun NativeOpenPgpCertificateMaterialReconcileFailure.InvalidInputs.hasAnyInputError(): Boolean =
    hasPublicInputError() || hasSecretInputError()

private fun NativeOpenPgpCertificateMaterialReconcileFailure.InvalidInputs.hasPublicInputError(): Boolean =
    existingPublic != null || incomingPublic != null

private fun NativeOpenPgpCertificateMaterialReconcileFailure.InvalidInputs.hasSecretInputError(): Boolean =
    existingSecret != null || incomingSecret != null

private class OwnedReconcileV2Outputs(
    private val value: OpenPgpCertificateMaterialReconcileV2SuccessProto,
) {
    fun clear() {
        value.localPublicMaterial.fill(0)
        value.localSecretMaterial?.fill(0)
        value.transferablePublicCertificate?.fill(0)
        value.transferableSecretKey?.fill(0)
    }

    fun malformed(operation: String): Nothing {
        clear()
        malformedOpenPgp(operation)
    }
}

private fun OpenPgpCertificateMaterialInputContributionProto
    .toPublicCertificateMaterialContribution(
        operation: String,
        expectedPresent: Boolean,
        secretInput: Boolean,
        clearOwnedOutputs: () -> Unit,
    ): NativeOpenPgpCertificateMaterialInputContribution {
    val absentWithEvidence = !present && (uniquePublicEvidence || uniqueSecretCapability)
    val publicInputWithSecretCapability = !secretInput && uniqueSecretCapability
    if (present != expectedPresent || absentWithEvidence || publicInputWithSecretCapability) {
        clearOwnedOutputs()
        malformedOpenPgp(operation)
    }
    return NativeOpenPgpCertificateMaterialInputContribution(
        present = present,
        uniquePublicEvidence = uniquePublicEvidence,
        uniqueSecretCapability = uniqueSecretCapability,
    )
}

private fun List<Int>.toPublicWithheldReasons(
    operation: String,
    outputs: OwnedReconcileV2Outputs,
): Set<NativeOpenPgpCertificateMaterialWithheldReason> {
    val reasons = mapTo(mutableSetOf()) { wireValue ->
        when (wireValue) {
            OPEN_PGP_WITHHELD_REASON_NO_TRANSFERABLE_PUBLIC_CERTIFICATE ->
                NativeOpenPgpCertificateMaterialWithheldReason.NO_TRANSFERABLE_PUBLIC_CERTIFICATE

            OPEN_PGP_WITHHELD_REASON_LOCAL_PUBLIC_EVIDENCE ->
                NativeOpenPgpCertificateMaterialWithheldReason.LOCAL_PUBLIC_EVIDENCE

            OPEN_PGP_WITHHELD_REASON_SECRET_MATERIAL_NOT_TRANSFERABLE ->
                NativeOpenPgpCertificateMaterialWithheldReason.SECRET_MATERIAL_NOT_TRANSFERABLE

            else -> outputs.malformed(operation)
        }
    }
    if (reasons.size != size) outputs.malformed(operation)
    return reasons
}

private fun OpenPgpCertificateMaterialInputErrorReasonProto
    .toPublicCertificateInputError(): NativeOpenPgpCertificateMaterialInputError? =
    when (this) {
        OpenPgpCertificateMaterialInputErrorReasonProto.EMPTY_CERTIFICATE -> {
            NativeOpenPgpCertificateMaterialInputError.EMPTY_CERTIFICATE
        }

        OpenPgpCertificateMaterialInputErrorReasonProto.MALFORMED_CERTIFICATE -> {
            NativeOpenPgpCertificateMaterialInputError.MALFORMED_CERTIFICATE
        }

        OpenPgpCertificateMaterialInputErrorReasonProto.UNSUPPORTED_KEY_VERSION -> {
            NativeOpenPgpCertificateMaterialInputError.UNSUPPORTED_KEY_VERSION
        }

        OpenPgpCertificateMaterialInputErrorReasonProto.FINGERPRINT_MISMATCH -> {
            NativeOpenPgpCertificateMaterialInputError.FINGERPRINT_MISMATCH
        }

        OpenPgpCertificateMaterialInputErrorReasonProto.COMPONENT_COLLISION -> {
            NativeOpenPgpCertificateMaterialInputError.COMPONENT_COLLISION
        }

        OpenPgpCertificateMaterialInputErrorReasonProto.RESOURCE_LIMIT -> {
            NativeOpenPgpCertificateMaterialInputError.RESOURCE_LIMIT
        }

        OpenPgpCertificateMaterialInputErrorReasonProto.UNSUPPORTED_TSK_LAYOUT -> {
            NativeOpenPgpCertificateMaterialInputError.UNSUPPORTED_TSK_LAYOUT
        }

        OpenPgpCertificateMaterialInputErrorReasonProto.UNSPECIFIED -> {
            null
        }
    }

private fun OpenPgpCertificateMaterialPairErrorReasonProto
    .toPublicCertificatePairError(): NativeOpenPgpCertificateMaterialPairError? =
    when (this) {
        OpenPgpCertificateMaterialPairErrorReasonProto.MISSING_MATERIAL -> {
            NativeOpenPgpCertificateMaterialPairError.MISSING_MATERIAL
        }

        OpenPgpCertificateMaterialPairErrorReasonProto.FINGERPRINT_MISMATCH -> {
            NativeOpenPgpCertificateMaterialPairError.FINGERPRINT_MISMATCH
        }

        OpenPgpCertificateMaterialPairErrorReasonProto.COMPONENT_COLLISION -> {
            NativeOpenPgpCertificateMaterialPairError.COMPONENT_COLLISION
        }

        OpenPgpCertificateMaterialPairErrorReasonProto.RESOURCE_LIMIT -> {
            NativeOpenPgpCertificateMaterialPairError.RESOURCE_LIMIT
        }

        OpenPgpCertificateMaterialPairErrorReasonProto.INVALID_REBUILT_OUTPUT -> {
            NativeOpenPgpCertificateMaterialPairError.INVALID_REBUILT_OUTPUT
        }

        OpenPgpCertificateMaterialPairErrorReasonProto.CONFLICTING_SECRET_MATERIAL -> {
            NativeOpenPgpCertificateMaterialPairError.CONFLICTING_SECRET_MATERIAL
        }

        OpenPgpCertificateMaterialPairErrorReasonProto.UNSPECIFIED -> {
            null
        }
    }

internal fun OpenPgpUserIdRevocationResultProto.toPublicUserIdRevocationResult(
    operation: String,
    expectedPrimaryFingerprint: String,
): NativeOpenPgpUserIdRevocationResult =
    when (val outcome = result) {
        is OpenPgpUserIdRevocationSuccessOutcomeProto -> {
            val value = outcome.value
            val keyMaterial = value.keyMaterial ?: malformedOpenPgp(operation)
            var ownershipTransferred = false
            try {
                val certificateIndex =
                    value.certificateIndex?.toPublic(operation)
                        ?: malformedOpenPgp(operation)
                requireOpenPgpEpoch(operation, value.effectiveAtEpochSeconds)
                if (!value.changed && value.revocationCertificateArmored.isNotEmpty()) {
                    malformedOpenPgp(operation)
                }
                if (
                    !hasConsistentPrimaryFingerprint(
                        keyMaterial = keyMaterial,
                        certificateIndex = certificateIndex,
                        expectedPrimaryFingerprint = expectedPrimaryFingerprint,
                    )
                ) {
                    malformedOpenPgp(operation)
                }
                NativeOpenPgpUserIdRevocationResult
                    .Success(
                        keyMaterial =
                            keyMaterial.toPublic(
                                operation = operation,
                                requirePrivateKey = true,
                            ),
                        certificateIndex = certificateIndex,
                        revocationCertificateArmored = value.revocationCertificateArmored,
                        changed = value.changed,
                        effectiveAtEpochSeconds = value.effectiveAtEpochSeconds,
                    ).also {
                        ownershipTransferred = true
                    }
            } finally {
                if (!ownershipTransferred) {
                    keyMaterial.clearSensitiveData()
                    value.revocationCertificateArmored.fill(0)
                }
            }
        }

        is OpenPgpUserIdRevocationErrorOutcomeProto -> {
            NativeOpenPgpUserIdRevocationResult.Error(
                outcome.value.reason.toPublicUserIdMutationError(operation),
                outcome.value.validatedRetryAt(operation),
            )
        }

        null -> {
            malformedOpenPgp(operation)
        }
    }

internal fun OpenPgpUserIdReplacementResultProto.toPublicUserIdReplacementResult(
    operation: String,
    expectedPrimaryFingerprint: String,
): NativeOpenPgpUserIdReplacementResult =
    when (val outcome = result) {
        is OpenPgpUserIdReplacementSuccessOutcomeProto -> {
            val value = outcome.value
            val keyMaterial = value.keyMaterial ?: malformedOpenPgp(operation)
            var ownershipTransferred = false
            try {
                val certificateIndex =
                    value.certificateIndex?.toPublic(operation)
                        ?: malformedOpenPgp(operation)
                requireOpenPgpEpoch(operation, value.effectiveAtEpochSeconds)
                if (!value.changed && value.replacementCertificateArmored.isNotEmpty()) {
                    malformedOpenPgp(operation)
                }
                requireOpenPgpIdentityId(operation, value.oldIdentityId)
                requireOpenPgpIdentityId(operation, value.newIdentityId)
                if (
                    !value.primaryUserId.isValidOpenPgpUserId() ||
                    !hasConsistentPrimaryFingerprint(
                        keyMaterial = keyMaterial,
                        certificateIndex = certificateIndex,
                        expectedPrimaryFingerprint = expectedPrimaryFingerprint,
                    )
                ) {
                    malformedOpenPgp(operation)
                }
                NativeOpenPgpUserIdReplacementResult
                    .Success(
                        keyMaterial =
                            keyMaterial.toPublic(
                                operation = operation,
                                requirePrivateKey = true,
                            ),
                        certificateIndex = certificateIndex,
                        replacementCertificateArmored = value.replacementCertificateArmored,
                        changed = value.changed,
                        effectiveAtEpochSeconds = value.effectiveAtEpochSeconds,
                        oldIdentityId = value.oldIdentityId,
                        newIdentityId = value.newIdentityId,
                        primaryUserId = value.primaryUserId,
                    ).also {
                        ownershipTransferred = true
                    }
            } finally {
                if (!ownershipTransferred) {
                    keyMaterial.clearSensitiveData()
                    value.replacementCertificateArmored.fill(0)
                }
            }
        }

        is OpenPgpUserIdReplacementErrorOutcomeProto -> {
            NativeOpenPgpUserIdReplacementResult.Error(
                outcome.value.reason.toPublicUserIdMutationError(operation),
                outcome.value.validatedRetryAt(operation),
            )
        }

        null -> {
            malformedOpenPgp(operation)
        }
    }

@Suppress("CyclomaticComplexMethod", "LongMethod")
private fun OpenPgpUserIdMutationErrorReasonProto.toPublicUserIdMutationError(
    operation: String,
): NativeOpenPgpUserIdMutationError =
    when (this) {
        OpenPgpUserIdMutationErrorReasonProto.EMPTY_PRIVATE_KEY -> {
            NativeOpenPgpUserIdMutationError.EMPTY_PRIVATE_KEY
        }

        OpenPgpUserIdMutationErrorReasonProto.MALFORMED_KEY -> {
            NativeOpenPgpUserIdMutationError.MALFORMED_KEY
        }

        OpenPgpUserIdMutationErrorReasonProto.FINGERPRINT_MISMATCH -> {
            NativeOpenPgpUserIdMutationError.FINGERPRINT_MISMATCH
        }

        OpenPgpUserIdMutationErrorReasonProto.TARGET_NOT_FOUND -> {
            NativeOpenPgpUserIdMutationError.TARGET_NOT_FOUND
        }

        OpenPgpUserIdMutationErrorReasonProto.TARGET_INACTIVE -> {
            NativeOpenPgpUserIdMutationError.TARGET_INACTIVE
        }

        OpenPgpUserIdMutationErrorReasonProto.INVALID_NEW_USER_ID -> {
            NativeOpenPgpUserIdMutationError.INVALID_NEW_USER_ID
        }

        OpenPgpUserIdMutationErrorReasonProto.SAME_IDENTITY -> {
            NativeOpenPgpUserIdMutationError.SAME_IDENTITY
        }

        OpenPgpUserIdMutationErrorReasonProto.DUPLICATE_IDENTITY -> {
            NativeOpenPgpUserIdMutationError.DUPLICATE_IDENTITY
        }

        OpenPgpUserIdMutationErrorReasonProto.PREVIOUSLY_REVOKED_IDENTITY -> {
            NativeOpenPgpUserIdMutationError.PREVIOUSLY_REVOKED_IDENTITY
        }

        OpenPgpUserIdMutationErrorReasonProto.AMBIGUOUS_PRIMARY -> {
            NativeOpenPgpUserIdMutationError.AMBIGUOUS_PRIMARY
        }

        OpenPgpUserIdMutationErrorReasonProto.UNSUPPORTED_KEY_VERSION -> {
            NativeOpenPgpUserIdMutationError.UNSUPPORTED_KEY_VERSION
        }

        OpenPgpUserIdMutationErrorReasonProto.PROTECTED_SECRET_KEY -> {
            NativeOpenPgpUserIdMutationError.PROTECTED_SECRET_KEY
        }

        OpenPgpUserIdMutationErrorReasonProto.MISSING_SELF_SIGNATURE -> {
            NativeOpenPgpUserIdMutationError.MISSING_SELF_SIGNATURE
        }

        OpenPgpUserIdMutationErrorReasonProto.NON_REVOCABLE -> {
            NativeOpenPgpUserIdMutationError.NON_REVOCABLE
        }

        OpenPgpUserIdMutationErrorReasonProto.UNSUPPORTED_TEMPLATE -> {
            NativeOpenPgpUserIdMutationError.UNSUPPORTED_TEMPLATE
        }

        OpenPgpUserIdMutationErrorReasonProto.TIME_CONFLICT -> {
            NativeOpenPgpUserIdMutationError.TIME_CONFLICT
        }

        OpenPgpUserIdMutationErrorReasonProto.SIGNATURE_VERIFICATION_FAILED -> {
            NativeOpenPgpUserIdMutationError.SIGNATURE_VERIFICATION_FAILED
        }

        OpenPgpUserIdMutationErrorReasonProto.METADATA_RESOLUTION_FAILED -> {
            NativeOpenPgpUserIdMutationError.METADATA_RESOLUTION_FAILED
        }

        OpenPgpUserIdMutationErrorReasonProto.INTERNAL_FAILURE -> {
            NativeOpenPgpUserIdMutationError.INTERNAL_FAILURE
        }

        OpenPgpUserIdMutationErrorReasonProto.CERTIFICATE_REVOKED -> {
            NativeOpenPgpUserIdMutationError.CERTIFICATE_REVOKED
        }

        OpenPgpUserIdMutationErrorReasonProto.UNRESOLVED_REVOCATION_AUTHORITY -> {
            NativeOpenPgpUserIdMutationError.UNRESOLVED_REVOCATION_AUTHORITY
        }

        OpenPgpUserIdMutationErrorReasonProto.UNSUPPORTED_SIGNING_HASH -> {
            NativeOpenPgpUserIdMutationError.UNSUPPORTED_SIGNING_HASH
        }

        OpenPgpUserIdMutationErrorReasonProto.POLICY_CONFLICT -> {
            NativeOpenPgpUserIdMutationError.POLICY_CONFLICT
        }

        OpenPgpUserIdMutationErrorReasonProto.LAST_USER_ID -> NativeOpenPgpUserIdMutationError.LAST_USER_ID

        OpenPgpUserIdMutationErrorReasonProto.UNSPECIFIED -> {
            malformedOpenPgp(operation)
        }
    }

private fun OpenPgpExpirationUpdateErrorReasonProto.toPublic(
    operation: String,
): NativeOpenPgpExpirationUpdateError = when (this) {
    OpenPgpExpirationUpdateErrorReasonProto.EMPTY_PRIVATE_KEY ->
        NativeOpenPgpExpirationUpdateError.EMPTY_PRIVATE_KEY

    OpenPgpExpirationUpdateErrorReasonProto.MALFORMED_KEY ->
        NativeOpenPgpExpirationUpdateError.MALFORMED_KEY

    OpenPgpExpirationUpdateErrorReasonProto.FINGERPRINT_MISMATCH ->
        NativeOpenPgpExpirationUpdateError.FINGERPRINT_MISMATCH

    OpenPgpExpirationUpdateErrorReasonProto.NO_COMPONENTS_SELECTED ->
        NativeOpenPgpExpirationUpdateError.NO_COMPONENTS_SELECTED

    OpenPgpExpirationUpdateErrorReasonProto.COMPONENT_NOT_FOUND ->
        NativeOpenPgpExpirationUpdateError.COMPONENT_NOT_FOUND

    OpenPgpExpirationUpdateErrorReasonProto.REVOKED_COMPONENT ->
        NativeOpenPgpExpirationUpdateError.REVOKED_COMPONENT

    OpenPgpExpirationUpdateErrorReasonProto.UNRESOLVED_REVOCATION_AUTHORITY ->
        NativeOpenPgpExpirationUpdateError.UNRESOLVED_REVOCATION_AUTHORITY

    OpenPgpExpirationUpdateErrorReasonProto.UNSUPPORTED_KEY_VERSION ->
        NativeOpenPgpExpirationUpdateError.UNSUPPORTED_KEY_VERSION

    OpenPgpExpirationUpdateErrorReasonProto.MISSING_SECRET_KEY ->
        NativeOpenPgpExpirationUpdateError.MISSING_SECRET_KEY

    OpenPgpExpirationUpdateErrorReasonProto.PROTECTED_SECRET_KEY ->
        NativeOpenPgpExpirationUpdateError.PROTECTED_SECRET_KEY

    OpenPgpExpirationUpdateErrorReasonProto.MISSING_SELF_SIGNATURE ->
        NativeOpenPgpExpirationUpdateError.MISSING_SELF_SIGNATURE

    OpenPgpExpirationUpdateErrorReasonProto.INVALID_EXPIRATION ->
        NativeOpenPgpExpirationUpdateError.INVALID_EXPIRATION

    OpenPgpExpirationUpdateErrorReasonProto.TIME_CONFLICT ->
        NativeOpenPgpExpirationUpdateError.TIME_CONFLICT

    OpenPgpExpirationUpdateErrorReasonProto.SIGNATURE_VERIFICATION_FAILED ->
        NativeOpenPgpExpirationUpdateError.SIGNATURE_VERIFICATION_FAILED

    OpenPgpExpirationUpdateErrorReasonProto.METADATA_RESOLUTION_FAILED ->
        NativeOpenPgpExpirationUpdateError.METADATA_RESOLUTION_FAILED

    OpenPgpExpirationUpdateErrorReasonProto.INTERNAL_FAILURE ->
        NativeOpenPgpExpirationUpdateError.INTERNAL_FAILURE

    OpenPgpExpirationUpdateErrorReasonProto.UNSUPPORTED_SIGNING_HASH ->
        NativeOpenPgpExpirationUpdateError.UNSUPPORTED_SIGNING_HASH

    OpenPgpExpirationUpdateErrorReasonProto.UNSPECIFIED -> malformedOpenPgp(operation)
}

private fun OpenPgpAgentErrorReasonProto.toPublic(
    operation: String,
): NativeOpenPgpAgentError = when (this) {
    OpenPgpAgentErrorReasonProto.KEY_NOT_FOUND -> NativeOpenPgpAgentError.KEY_NOT_FOUND
    OpenPgpAgentErrorReasonProto.UNSUPPORTED_ALGORITHM ->
        NativeOpenPgpAgentError.UNSUPPORTED_ALGORITHM

    OpenPgpAgentErrorReasonProto.UNSPECIFIED -> malformedOpenPgp(operation)
}

private fun OpenPgpProtectionModeProto.toPublic(
    operation: String,
): NativeOpenPgpProtectionMode = when (this) {
    OpenPgpProtectionModeProto.SEIPD_V1_MDC -> NativeOpenPgpProtectionMode.SEIPD_V1_MDC
    OpenPgpProtectionModeProto.GNUPG_OCB -> NativeOpenPgpProtectionMode.GNUPG_OCB
    OpenPgpProtectionModeProto.SEIPD_V2_AEAD -> NativeOpenPgpProtectionMode.SEIPD_V2_AEAD
    OpenPgpProtectionModeProto.UNSPECIFIED -> malformedOpenPgp(operation)
}

private fun OpenPgpEncryptResultProto.toPublic(
    operation: String,
): NativeOpenPgpEncryptResult {
    if (data.isEmpty()) malformedOpenPgp(operation)
    return NativeOpenPgpEncryptResult(
        data = data,
        protectionMode = protectionMode.toPublic(operation),
    )
}

private fun OpenPgpEncryptFinalProto.toPublic(
    operation: String,
): NativeOpenPgpEncryptFinal = NativeOpenPgpEncryptFinal(
    data = data,
    protectionMode = protectionMode.toPublic(operation),
)

internal fun OpenPgpDecryptFinalProto.toPublicDecryptFinal(
    operation: String,
): NativeOpenPgpDecryptFinal {
    var ownershipTransferred = false
    return try {
        val publicWarnings = warnings.map { wireValue ->
            when (OpenPgpDecryptionWarningProto.fromWireValue(wireValue)) {
                OpenPgpDecryptionWarningProto.WEAK_RSA_KEY ->
                    NativeOpenPgpDecryptionWarning.WEAK_RSA_KEY

                OpenPgpDecryptionWarningProto.ELGAMAL_KEY ->
                    NativeOpenPgpDecryptionWarning.ELGAMAL_KEY

                OpenPgpDecryptionWarningProto.UNSPECIFIED,
                null,
                -> malformedOpenPgp(operation)
            }
        }
        if (publicWarnings.toSet().size != publicWarnings.size) {
            malformedOpenPgp(operation)
        }
        decryptionKeyFingerprint?.let { fingerprint ->
            requireOpenPgpFingerprint(operation, fingerprint)
        }
        if (!encrypted && (decryptionKeyFingerprint != null || publicWarnings.isNotEmpty())) {
            malformedOpenPgp(operation)
        }
        NativeOpenPgpDecryptFinal(
            data = data,
            verification = verification?.toPublic(operation),
            metadata = metadata?.toPublic(operation),
            encrypted = encrypted,
            declaredCharset = declaredCharset,
            decryptionKeyFingerprint = decryptionKeyFingerprint,
            warnings = publicWarnings,
        ).also {
            ownershipTransferred = true
        }
    } finally {
        if (!ownershipTransferred) data.fill(0)
    }
}

private fun OpenPgpLiteralMetadataProto.toPublic(
    operation: String,
): NativeOpenPgpLiteralMetadata {
    if (format !in 0..UByte.MAX_VALUE.toInt() ||
        modificationTimeEpochSeconds < 0L ||
        originalSize < 0L
    ) {
        malformedOpenPgp(operation)
    }
    return NativeOpenPgpLiteralMetadata(
        fileName = fileName,
        format = format,
        modificationTimeEpochSeconds = modificationTimeEpochSeconds,
        originalSize = originalSize,
    )
}

private fun OpenPgpPublicKeyInfoProto.toPublic(
    operation: String,
): NativeOpenPgpPublicKeyInfo {
    requireOpenPgpFingerprint(operation, fingerprint)
    requireOpenPgpKeygrip(operation, keygrip)
    requireOpenPgpKeyId(operation, keyId)
    requireOpenPgpAlgorithm(operation, algorithm)
    requireOpenPgpBitStrength(operation, bitStrength)
    requireOpenPgpEpoch(operation, createdAtEpochSeconds)
    requireOpenPgpEpoch(operation, expiresAtEpochSeconds)
    if (publicKeyArmored.isEmpty()) malformedOpenPgp(operation)
    return NativeOpenPgpPublicKeyInfo(
        fingerprint = fingerprint,
        keygrip = keygrip,
        keyId = keyId,
        algorithm = algorithm,
        bitStrength = bitStrength,
        userIds = userIds,
        emails = emails,
        createdAtEpochSeconds = createdAtEpochSeconds,
        expiresAtEpochSeconds = expiresAtEpochSeconds,
        revoked = revoked,
        canSign = canSign,
        canEncrypt = canEncrypt,
        publicKeyArmored = publicKeyArmored,
        subkeys = subkeys.map { value -> value.toPublic(operation) },
        authenticated = authenticated,
        renewal = renewal.toRenewalAuthorizationOrNone(),
        userIdDetails = userIdDetails.map { value -> value.toPublic(operation) },
        userIdHistory = userIdHistory.map { value -> value.toPublic(operation) },
        canModifyUserIds = canModifyUserIds,
        primaryCanSign = primaryCanSign,
        primaryCanEncrypt = primaryCanEncrypt,
        primaryCanAuthenticate = primaryCanAuthenticate,
        primarySshKeyType = primarySshKeyType.toPublicOrNull(),
        weakSelfSignatureAlgorithms = weakSelfSignatureAlgorithms,
    )
}

private fun OpenPgpUserIdInfoProto.toPublic(
    operation: String,
): NativeOpenPgpUserIdInfo {
    requireOpenPgpIdentityId(operation, identityId)
    return NativeOpenPgpUserIdInfo(
        identityId = identityId,
        userId = userId,
        primary = primary,
        revoked = revoked,
        canRevoke = canRevoke,
        canReplace = canReplace,
        canMakePrimary = canMakePrimary,
    )
}

/**
 * A renewal value this build does not know must never look like
 * permission, so anything unrecognized degrades to NONE.
 */
private fun Int.toRenewalAuthorizationOrNone(): NativeOpenPgpRenewalAuthorization = when (this) {
    OPEN_PGP_RENEWAL_AUTHORIZATION_AUTHENTICATED ->
        NativeOpenPgpRenewalAuthorization.AUTHENTICATED

    OPEN_PGP_RENEWAL_AUTHORIZATION_TEMPLATE_ONLY ->
        NativeOpenPgpRenewalAuthorization.TEMPLATE_ONLY

    else -> NativeOpenPgpRenewalAuthorization.NONE
}

private fun OpenPgpPublicSubKeyInfoProto.toPublic(
    operation: String,
): NativeOpenPgpPublicSubKeyInfo {
    requireOpenPgpFingerprint(operation, fingerprint)
    requireOpenPgpKeygrip(operation, keygrip)
    requireOpenPgpKeyId(operation, keyId)
    requireOpenPgpAlgorithm(operation, algorithm)
    requireOpenPgpBitStrength(operation, bitStrength)
    requireOpenPgpEpoch(operation, createdAtEpochSeconds)
    requireOpenPgpEpoch(operation, expiresAtEpochSeconds)
    return NativeOpenPgpPublicSubKeyInfo(
        fingerprint = fingerprint,
        keygrip = keygrip,
        keyId = keyId,
        algorithm = algorithm,
        bitStrength = bitStrength,
        canSign = canSign,
        canEncrypt = canEncrypt,
        revoked = revoked,
        createdAtEpochSeconds = createdAtEpochSeconds,
        expiresAtEpochSeconds = expiresAtEpochSeconds,
        authenticated = authenticated,
        weakSelfSignatureAlgorithms = weakSelfSignatureAlgorithms,
        canAuthenticate = canAuthenticate,
        sshKeyType = sshKeyType.toPublicOrNull(),
    )
}

private fun OpenPgpPublicKeyParseErrorReasonProto.toPublic(
    operation: String,
): NativeOpenPgpPublicKeyParseError = when (this) {
    OpenPgpPublicKeyParseErrorReasonProto.EMPTY -> NativeOpenPgpPublicKeyParseError.EMPTY
    OpenPgpPublicKeyParseErrorReasonProto.MALFORMED -> NativeOpenPgpPublicKeyParseError.MALFORMED
    OpenPgpPublicKeyParseErrorReasonProto.UNSUPPORTED_KEY_VERSION ->
        NativeOpenPgpPublicKeyParseError.UNSUPPORTED_KEY_VERSION

    OpenPgpPublicKeyParseErrorReasonProto.MULTIPLE_CERTIFICATES ->
        NativeOpenPgpPublicKeyParseError.MULTIPLE_CERTIFICATES

    OpenPgpPublicKeyParseErrorReasonProto.UNSPECIFIED -> malformedOpenPgp(operation)
}

internal fun decodeOpenPgpPublicKeyParseResult(
    operation: String,
    payload: ByteArray,
): NativeOpenPgpPublicKeyParseResult {
    val result = decodePayload<OpenPgpPublicKeyParseResultProto>(
        operation = operation,
        payload = payload,
    )
    return when (val outcome = result.result) {
        is OpenPgpPublicKeyParseSuccessOutcomeProto -> {
            val keys = outcome.value.keys.map { value -> value.toPublic(operation) }
            if (keys.isEmpty()) malformedOpenPgp(operation)
            val skipped = outcome.value.skippedCertificates
            if (skipped < 0) malformedOpenPgp(operation)
            NativeOpenPgpPublicKeyParseResult.Success(
                keys = keys,
                skippedCertificates = skipped,
            )
        }

        is OpenPgpPublicKeyParseErrorOutcomeProto ->
            NativeOpenPgpPublicKeyParseResult.Error(
                reason = outcome.value.reason.toPublic(operation),
            )

        null -> malformedOpenPgp(operation)
    }
}

internal fun decodeOpenPgpUserIdCertificationEvaluateResult(
    operation: String,
    payload: ByteArray,
): List<String> {
    val result = decodePayload<OpenPgpUserIdCertificationEvaluateResultProto>(
        operation = operation,
        payload = payload,
    )
    val confirmedUserIds = result.confirmedUserIds.map { packetBody ->
        try {
            packetBody.decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            malformedOpenPgp(operation)
        }
    }
    if (confirmedUserIds.toSet().size != confirmedUserIds.size) {
        malformedOpenPgp(operation)
    }
    return confirmedUserIds
}

internal fun decodeOpenPgpVerification(
    operation: String,
    payload: ByteArray,
): NativeOpenPgpVerification = decodePayload<OpenPgpVerificationProto>(
    operation = operation,
    payload = payload,
).toPublic(operation)

internal fun decodeOpenPgpMetadataResolution(
    operation: String,
    payload: ByteArray,
): NativeOpenPgpMetadataResolution? {
    val result = decodePayload<OpenPgpMetadataResolveResultProto>(
        operation = operation,
        payload = payload,
    )
    return result.resolution?.toPublic(operation)
}

private fun OpenPgpVerificationProto.toPublic(
    operation: String,
    allowSignatureResults: Boolean = true,
): NativeOpenPgpVerification {
    requireOpenPgpKeyId(operation, keyId)
    fingerprint?.let { value -> requireOpenPgpFingerprint(operation, value) }
    requireOpenPgpEpoch(operation, createdAtEpochSeconds)
    val publicStatus = status.toPublicVerificationStatus(operation)
    val publicWarnings = warnings.map { wireValue -> wireValue.toPublicVerificationWarning(operation) }
    if (publicWarnings.toSet().size != publicWarnings.size) {
        malformedOpenPgp(operation)
    }
    if (!allowSignatureResults && signatures.isNotEmpty()) {
        malformedOpenPgp(operation)
    }
    val publicSignatures = signatures.map { result ->
        result.toPublic(
            operation = operation,
            allowSignatureResults = false,
        )
    }
    when (publicStatus) {
        NativeOpenPgpVerificationStatus.MISSING_PUBLIC_KEY -> {
            if (fingerprint != null || userIds.isNotEmpty() || publicWarnings.isNotEmpty()) {
                malformedOpenPgp(operation)
            }
        }

        NativeOpenPgpVerificationStatus.VALID,
        NativeOpenPgpVerificationStatus.INVALID,
            -> if (fingerprint == null) malformedOpenPgp(operation)
    }
    return NativeOpenPgpVerification(
        status = publicStatus,
        keyId = keyId,
        fingerprint = fingerprint,
        userIds = userIds,
        createdAtEpochSeconds = createdAtEpochSeconds,
        warnings = publicWarnings,
        signatures = publicSignatures,
    )
}

private fun OpenPgpVerificationStatusProto.toPublicVerificationStatus(
    operation: String,
): NativeOpenPgpVerificationStatus = when (this) {
    OpenPgpVerificationStatusProto.VALID -> NativeOpenPgpVerificationStatus.VALID
    OpenPgpVerificationStatusProto.INVALID -> NativeOpenPgpVerificationStatus.INVALID
    OpenPgpVerificationStatusProto.MISSING_PUBLIC_KEY ->
        NativeOpenPgpVerificationStatus.MISSING_PUBLIC_KEY

    OpenPgpVerificationStatusProto.UNSPECIFIED -> malformedOpenPgp(operation)
}

private fun Int.toPublicVerificationWarning(operation: String): NativeOpenPgpVerificationWarning =
    when (OpenPgpVerificationWarningProto.fromWireValue(this) ?: malformedOpenPgp(operation)) {
        OpenPgpVerificationWarningProto.KEY_REVOKED -> NativeOpenPgpVerificationWarning.KEY_REVOKED
        OpenPgpVerificationWarningProto.KEY_EXPIRED -> NativeOpenPgpVerificationWarning.KEY_EXPIRED
        OpenPgpVerificationWarningProto.SIGNATURE_EXPIRED ->
            NativeOpenPgpVerificationWarning.SIGNATURE_EXPIRED

        OpenPgpVerificationWarningProto.POLICY_CONFLICT ->
            NativeOpenPgpVerificationWarning.POLICY_CONFLICT

        OpenPgpVerificationWarningProto.WEAK_DIGEST -> NativeOpenPgpVerificationWarning.WEAK_DIGEST
        OpenPgpVerificationWarningProto.UNSPECIFIED -> malformedOpenPgp(operation)
    }

private fun OpenPgpMetadataResolutionV2Proto.toPublic(
    operation: String,
): NativeOpenPgpMetadataResolution {
    if (evaluatedAtEpochSeconds < 0L || policyRevision <= 0 || certificates.isEmpty()) {
        malformedOpenPgp(operation)
    }
    val publicCertificates = certificates.map { certificate ->
        certificate.toPublic(operation, policyRevision)
    }
    if (publicCertificates.map { it.index.primaryFingerprint }.toSet().size != publicCertificates.size) {
        malformedOpenPgp(operation)
    }
    return NativeOpenPgpMetadataResolution(
        certificates = publicCertificates,
        evaluatedAtEpochSeconds = evaluatedAtEpochSeconds,
        policyRevision = policyRevision,
    )
}

private fun OpenPgpCertificateResolutionV2Proto.toPublic(
    operation: String,
    policyRevision: Int,
): NativeOpenPgpCertificateResolution {
    val publicIndex = index?.toPublic(operation) ?: malformedOpenPgp(operation)
    val componentFingerprints = publicIndex.components.mapTo(mutableSetOf()) { it.fingerprint }
    val seenPolicyFingerprints = mutableSetOf<String>()
    val publicPolicy = policy.map { value ->
        value.toPublic(operation, policyRevision, componentFingerprints, seenPolicyFingerprints)
    }
    if (seenPolicyFingerprints != componentFingerprints) malformedOpenPgp(operation)
    return NativeOpenPgpCertificateResolution(
        index = publicIndex,
        policy = publicPolicy,
    )
}

private fun OpenPgpComponentPolicyV2Proto.toPublic(
    operation: String,
    policyRevision: Int,
    componentFingerprints: Set<String>,
    seenPolicyFingerprints: MutableSet<String>,
): NativeOpenPgpComponentPolicy {
    requireOpenPgpFingerprint(operation, fingerprint)
    if (fingerprint !in componentFingerprints || !seenPolicyFingerprints.add(fingerprint)) {
        malformedOpenPgp(operation)
    }
    val publicRevocationStatus = revocationStatus.toPublicRevocationStatus(policyRevision)
    val authorized = publicRevocationStatus == NativeOpenPgpRevocationStatus.NOT_REVOKED
    return NativeOpenPgpComponentPolicy(
        fingerprint = fingerprint,
        allowedNewDataUses = if (authorized) allowedNewDataUses.toPublicPolicyUses() else emptySet(),
        // A policy revision this build does not understand must never look like permission.
        renewal = if (authorized) {
            renewal.toRenewalAuthorizationOrNone()
        } else {
            NativeOpenPgpRenewalAuthorization.NONE
        },
        revocationStatus = publicRevocationStatus,
    )
}

private fun Int.toPublicRevocationStatus(policyRevision: Int): NativeOpenPgpRevocationStatus {
    if (policyRevision != OPEN_PGP_POLICY_REVISION_V2) {
        return NativeOpenPgpRevocationStatus.INDETERMINATE
    }
    return when (this) {
        OPEN_PGP_REVOCATION_STATUS_NOT_REVOKED -> NativeOpenPgpRevocationStatus.NOT_REVOKED
        OPEN_PGP_REVOCATION_STATUS_REVOKED -> NativeOpenPgpRevocationStatus.REVOKED
        else -> NativeOpenPgpRevocationStatus.INDETERMINATE
    }
}

private fun List<Int>.toPublicPolicyUses(): Set<NativeOpenPgpPolicyUse> =
    mapNotNullTo(mutableSetOf()) { wireValue ->
        when (wireValue) {
            OPEN_PGP_POLICY_USE_SIGN_NEW_DATA -> NativeOpenPgpPolicyUse.SIGN_NEW_DATA
            OPEN_PGP_POLICY_USE_ENCRYPT_NEW_DATA -> NativeOpenPgpPolicyUse.ENCRYPT_NEW_DATA
            else -> null
        }
    }

private fun OpenPgpCertificateIndexV2Proto.toPublic(
    operation: String,
): NativeOpenPgpCertificateIndex {
    requireOpenPgpFingerprint(operation, primaryFingerprint)
    if (components.isEmpty()) malformedOpenPgp(operation)
    val seenFingerprints = mutableSetOf<String>()
    val publicComponents = components.mapIndexed { index, value ->
        value.toPublic(operation, index, primaryFingerprint, seenFingerprints)
    }
    val seenRevokers = mutableSetOf<Triple<Int, String, Int>>()
    val publicRevokers = legacyDesignatedRevokers.map { value ->
        value.toPublic(operation, seenRevokers)
    }
    return NativeOpenPgpCertificateIndex(
        primaryFingerprint = primaryFingerprint,
        components = publicComponents,
        legacyDesignatedRevokers = publicRevokers,
    )
}

private fun OpenPgpKeyComponentIndexV2Proto.toPublic(
    operation: String,
    index: Int,
    primaryFingerprint: String,
    seenFingerprints: MutableSet<String>,
): NativeOpenPgpKeyComponentIndex {
    requireOpenPgpFingerprint(operation, fingerprint)
    requireOpenPgpAlgorithm(operation, algorithm)
    if (!seenFingerprints.add(fingerprint)) malformedOpenPgp(operation)
    if (publicKeyAlgorithmId !in 1..UByte.MAX_VALUE.toInt()) malformedOpenPgp(operation)
    if (keygrips.toSet().size != keygrips.size) malformedOpenPgp(operation)
    keygrips.forEach { keygrip -> requireOpenPgpKeygrip(operation, keygrip) }
    val publicRole = role.toPublicKeyComponentRole(operation)
    val isPrimary = publicRole == NativeOpenPgpKeyComponentRole.PRIMARY
    if ((index == 0) != isPrimary) malformedOpenPgp(operation)
    if (isPrimary != (fingerprint == primaryFingerprint)) malformedOpenPgp(operation)
    return NativeOpenPgpKeyComponentIndex(
        fingerprint = fingerprint,
        role = publicRole,
        publicKeyAlgorithmId = publicKeyAlgorithmId,
        algorithm = algorithm,
        keygrips = keygrips,
        storedSecretMaterial = storedSecretMaterial,
        agentOperations = agentOperations.toPublicAgentOperations(),
        supportsMessageDecryption = supportsMessageDecryption,
    )
}

private fun Int.toPublicKeyComponentRole(operation: String): NativeOpenPgpKeyComponentRole =
    when (this) {
        OPEN_PGP_KEY_COMPONENT_ROLE_PRIMARY -> NativeOpenPgpKeyComponentRole.PRIMARY
        OPEN_PGP_KEY_COMPONENT_ROLE_SUBKEY -> NativeOpenPgpKeyComponentRole.SUBKEY
        else -> malformedOpenPgp(operation)
    }

private fun List<Int>.toPublicAgentOperations(): Set<NativeOpenPgpAgentOperation> =
    mapNotNullTo(mutableSetOf()) { wireValue ->
        when (wireValue) {
            OPEN_PGP_AGENT_OPERATION_SIGN -> NativeOpenPgpAgentOperation.SIGN
            OPEN_PGP_AGENT_OPERATION_DECRYPT -> NativeOpenPgpAgentOperation.DECRYPT
            else -> null
        }
    }

private fun OpenPgpLegacyDesignatedRevokerV2Proto.toPublic(
    operation: String,
    seenRevokers: MutableSet<Triple<Int, String, Int>>,
): NativeOpenPgpLegacyDesignatedRevoker {
    requireOpenPgpFingerprint(operation, fingerprint)
    if (publicKeyAlgorithmId !in 1..UByte.MAX_VALUE.toInt()) malformedOpenPgp(operation)
    if (keyClass !in OPEN_PGP_REVOCATION_KEY_CLASSES) malformedOpenPgp(operation)
    if (sensitive != (keyClass and OPEN_PGP_REVOCATION_SENSITIVE_FLAG != 0)) malformedOpenPgp(operation)
    val identity = Triple(publicKeyAlgorithmId, fingerprint, keyClass)
    if (!seenRevokers.add(identity)) malformedOpenPgp(operation)
    return NativeOpenPgpLegacyDesignatedRevoker(
        publicKeyAlgorithmId = publicKeyAlgorithmId,
        fingerprint = fingerprint,
        keyClass = keyClass,
        sensitive = sensitive,
    )
}

private const val OPEN_PGP_POLICY_REVISION_V2 = 2
private const val OPEN_PGP_RECONCILE_INPUT_COUNT = 4
private const val EXISTING_PUBLIC_INPUT_INDEX = 0
private const val INCOMING_PUBLIC_INPUT_INDEX = 1
private const val EXISTING_SECRET_INPUT_INDEX = 2
private const val INCOMING_SECRET_INPUT_INDEX = 3
private const val OPEN_PGP_REVOCATION_SENSITIVE_FLAG = 0x40
private val OPEN_PGP_REVOCATION_KEY_CLASSES = setOf(0x80, 0xC0)
private const val OPEN_PGP_KEY_COMPONENT_ROLE_PRIMARY = 1
private const val OPEN_PGP_KEY_COMPONENT_ROLE_SUBKEY = 2
private const val OPEN_PGP_AGENT_OPERATION_SIGN = 1
private const val OPEN_PGP_AGENT_OPERATION_DECRYPT = 2
private const val OPEN_PGP_POLICY_USE_SIGN_NEW_DATA = 1
private const val OPEN_PGP_POLICY_USE_ENCRYPT_NEW_DATA = 2
private const val OPEN_PGP_RENEWAL_AUTHORIZATION_AUTHENTICATED = 1
private const val OPEN_PGP_RENEWAL_AUTHORIZATION_TEMPLATE_ONLY = 2
private const val OPEN_PGP_REVOCATION_STATUS_NOT_REVOKED = 1
private const val OPEN_PGP_REVOCATION_STATUS_REVOKED = 2
private const val OPEN_PGP_WITHHELD_REASON_NO_TRANSFERABLE_PUBLIC_CERTIFICATE = 1
private const val OPEN_PGP_WITHHELD_REASON_LOCAL_PUBLIC_EVIDENCE = 2
private const val OPEN_PGP_WITHHELD_REASON_SECRET_MATERIAL_NOT_TRANSFERABLE = 3

private inline fun <reified T> decodePayload(
    operation: String,
    payload: ByteArray,
): T = try {
    ProtoBuf.decodeFromByteArray<T>(payload)
} catch (_: SerializationException) {
    malformedOpenPgp(operation)
} catch (_: IllegalArgumentException) {
    malformedOpenPgp(operation)
} finally {
    payload.fill(0)
}

private fun requireReferenceTime(value: Long?) {
    require(value == null || value >= 0L) { "OpenPGP reference time must not be negative" }
}

private fun requireSigningInputs(
    privateKey: ByteArray,
    preferredFingerprint: String,
    signatureTimeEpochSeconds: Long?,
    referenceTimeEpochSeconds: Long?,
) {
    require(privateKey.isNotEmpty()) { "OpenPGP private key must not be empty" }
    requirePreferredFingerprint(preferredFingerprint)
    requireOptionalOpenPgpTime("signature", signatureTimeEpochSeconds)
    requireReferenceTime(referenceTimeEpochSeconds)
}

private fun requireEncryptInputs(
    publicKeys: List<ByteArray>,
    signingPrivateKey: ByteArray?,
    preferredSigningFingerprint: String,
    fileName: String,
    literalTimeEpochSeconds: Long?,
    referenceTimeEpochSeconds: Long?,
) {
    require(publicKeys.isNotEmpty() && publicKeys.all { key -> key.isNotEmpty() }) {
        "At least one non-empty OpenPGP public key is required"
    }
    require(signingPrivateKey == null || signingPrivateKey.isNotEmpty()) {
        "OpenPGP signing private key must not be empty"
    }
    require(signingPrivateKey != null || preferredSigningFingerprint.isEmpty()) {
        "A preferred signing fingerprint requires a signing private key"
    }
    requirePreferredFingerprint(preferredSigningFingerprint)
    require(fileName.isEmpty() || fileName.isNotBlank()) {
        "OpenPGP literal file name must be empty or non-blank"
    }
    requireOptionalOpenPgpTime("literal", literalTimeEpochSeconds)
    requireReferenceTime(referenceTimeEpochSeconds)
}

private fun requireDecryptInputs(
    privateKeys: List<ByteArray>,
    referenceTimeEpochSeconds: Long?,
    allowSignedOnly: Boolean,
) {
    require(
        (allowSignedOnly || privateKeys.isNotEmpty()) &&
                privateKeys.all { key -> key.isNotEmpty() },
    ) {
        "At least one non-empty OpenPGP private key is required"
    }
    requireReferenceTime(referenceTimeEpochSeconds)
}

/** Key IDs are 64-bit values rendered as upper-case hex. */
private const val OPEN_PGP_KEY_ID_HEX_CHARS: Int = 16

/** Keygrips are SHA-1 digests rendered as upper-case hex. */
private const val OPEN_PGP_KEYGRIP_HEX_CHARS: Int = 40

/** Accepts fingerprints from MD5 (32 hex chars) up to SHA-512 (128 hex chars). */
private const val OPEN_PGP_MIN_FINGERPRINT_HEX_CHARS: Int = 32
private const val OPEN_PGP_MAX_FINGERPRINT_HEX_CHARS: Int = 128

/** Maximum number of passphrases accepted by a single native key import. */
const val OPEN_PGP_MAX_KEY_IMPORT_PASSPHRASES: Int = 16

/** Maximum UTF-8 size accepted by native User ID mutations. */
const val OPEN_PGP_MAX_USER_ID_UTF8_BYTES: Int = 1_024

private const val OPEN_PGP_MAX_SIGNATURE_EPOCH_SECONDS: Long = 0xFFFF_FFFFL

private const val OPEN_PGP_IDENTITY_ID_PREFIX = "v1:"
private const val OPEN_PGP_IDENTITY_ID_HEX_CHARS = 64

private fun requirePreferredFingerprint(value: String) {
    require(
        value.isEmpty() || value.isValidOpenPgpFingerprint(),
    ) { "Invalid preferred OpenPGP fingerprint" }
}

/** Applies the exact normalized-fingerprint constraints enforced by native OpenPGP adapters. */
public fun String.isValidOpenPgpFingerprint(): Boolean =
    length in OPEN_PGP_MIN_FINGERPRINT_HEX_CHARS..OPEN_PGP_MAX_FINGERPRINT_HEX_CHARS &&
        length % 2 == 0 &&
        isUpperHex()

private fun requireOpenPgpIdentityId(value: String) {
    require(value.isValidOpenPgpIdentityId()) {
        "OpenPGP identity ID must be the v1 uppercase SHA-256 hex form"
    }
}

private fun String.isValidOpenPgpIdentityId(): Boolean =
    hasOpenPgpIdentityIdEnvelope() &&
        drop(OPEN_PGP_IDENTITY_ID_PREFIX.length).isUpperHex()

private fun String.hasOpenPgpIdentityIdEnvelope(): Boolean =
    startsWith(OPEN_PGP_IDENTITY_ID_PREFIX) &&
        length == OPEN_PGP_IDENTITY_ID_PREFIX.length + OPEN_PGP_IDENTITY_ID_HEX_CHARS

/** Applies the exact input constraints enforced by native OpenPGP User ID mutations. */
public fun String.isValidOpenPgpUserId(): Boolean =
    !isBlank() && none { it.isISOControl() || it == '\u2028' || it == '\u2029' } && hasValidOpenPgpUserIdUtf8Size()

private fun String.hasValidOpenPgpUserIdUtf8Size(): Boolean {
    // JS TextEncoder replaces unpaired surrogates even when strict encoding is
    // requested. Validate UTF-16 before encoding on every target.
    if (length > OPEN_PGP_MAX_USER_ID_UTF8_BYTES) return false
    var index = 0
    var wellFormed = true
    while (index < length && wellFormed) {
        val char = this[index++]
        wellFormed = if (char.isHighSurrogate()) {
            index < length && this[index++].isLowSurrogate()
        } else {
            !char.isLowSurrogate()
        }
    }
    return wellFormed && encodeToByteArray(throwOnInvalidSequence = true).size <= OPEN_PGP_MAX_USER_ID_UTF8_BYTES
}

private fun requireOptionalOpenPgpTime(label: String, value: Long?) {
    require(value == null || value >= 0L) { "OpenPGP $label time must not be negative" }
}

private fun requireOpenPgpEpoch(operation: String, value: Long?) {
    if (value != null && value < 0L) malformedOpenPgp(operation)
}

private fun requireOpenPgpBitStrength(operation: String, value: Int?) {
    if (value != null && value <= 0) malformedOpenPgp(operation)
}

private fun requireOpenPgpAlgorithm(operation: String, value: String) {
    if (value.isEmpty()) malformedOpenPgp(operation)
}

private fun requireOpenPgpIdentityId(operation: String, value: String) {
    if (!value.isValidOpenPgpIdentityId()) malformedOpenPgp(operation)
}

private fun requireOpenPgpKeyId(operation: String, value: String) {
    if (value.length != OPEN_PGP_KEY_ID_HEX_CHARS || !value.isUpperHex()) {
        malformedOpenPgp(operation)
    }
}

private fun OpenPgpKeyImportNeedsPassphraseProto.toPublic(
    operation: String,
    passphraseCount: Int,
): NativeOpenPgpKeyImportResult.NeedsPassphrase {
    if (formatLabel.isBlank() || lockedFingerprints.isEmpty()) malformedOpenPgp(operation)
    lockedFingerprints.forEach { fingerprint -> requireOpenPgpFingerprint(operation, fingerprint) }
    if (unlockingPassphraseIndexes.any { index -> index !in 0 until passphraseCount }) {
        malformedOpenPgp(operation)
    }
    return NativeOpenPgpKeyImportResult.NeedsPassphrase(
        formatLabel = formatLabel,
        lockedFingerprints = lockedFingerprints,
        unlockingPassphraseIndexes = unlockingPassphraseIndexes.toSet(),
    )
}

private fun requireOpenPgpFingerprint(operation: String, value: String) {
    if (!value.isValidOpenPgpFingerprint()) malformedOpenPgp(operation)
}

private fun requireOpenPgpKeygrip(operation: String, value: String?) {
    if (value != null && (value.length != OPEN_PGP_KEYGRIP_HEX_CHARS || !value.isUpperHex())) {
        malformedOpenPgp(operation)
    }
}

private fun String.isUpperHex(): Boolean = all { character ->
    character in '0'..'9' || character in 'A'..'F'
}

private fun malformedOpenPgp(operation: String): Nothing = throw NativeCryptoException(
    operation = operation,
    code = NativeCryptoErrorCode.MALFORMED_RESPONSE,
)

internal fun OpenPgpUserIdUpdateResultProto.toPublicUserIdUpdateResult(
    operation: String,
    expectedPrimaryFingerprint: String,
): NativeOpenPgpUserIdUpdateResult = when (val outcome = result) {
    is OpenPgpUserIdUpdateSuccessOutcomeProto -> {
        val value = outcome.value
        val material = value.keyMaterial ?: malformedOpenPgp(operation)
        var ownershipTransferred = false
        try {
            val index = value.certificateIndex?.toPublic(operation) ?: malformedOpenPgp(operation)
            if (!hasConsistentPrimaryFingerprint(material, index, expectedPrimaryFingerprint)) {
                malformedOpenPgp(operation)
            }
            NativeOpenPgpUserIdUpdateResult.Success(
                keyMaterial = material.toPublic(operation, requirePrivateKey = true),
                certificateIndex = index,
                changed = value.changed,
            ).also { ownershipTransferred = true }
        } finally {
            if (!ownershipTransferred) material.clearSensitiveData()
        }
    }
    is OpenPgpUserIdUpdateErrorOutcomeProto -> NativeOpenPgpUserIdUpdateResult.Error(
        outcome.value.reason.toPublicUserIdMutationError(operation),
        outcome.value.validatedRetryAt(operation),
    )
    null -> malformedOpenPgp(operation)
}

private fun OpenPgpUserIdMutationErrorProto.validatedRetryAt(operation: String): Long? =
    validatedRetryAt(
        operation = operation,
        retryAtEpochSeconds = retryAtEpochSeconds,
        timeConflict = reason == OpenPgpUserIdMutationErrorReasonProto.TIME_CONFLICT,
    )

private fun OpenPgpExpirationUpdateErrorProto.validatedRetryAt(operation: String): Long? =
    validatedRetryAt(
        operation = operation,
        retryAtEpochSeconds = retryAtEpochSeconds,
        timeConflict = reason == OpenPgpExpirationUpdateErrorReasonProto.TIME_CONFLICT,
    )

private fun validatedRetryAt(
    operation: String,
    retryAtEpochSeconds: Long?,
    timeConflict: Boolean,
): Long? = retryAtEpochSeconds?.also {
    requireOpenPgpEpoch(operation, it)
    if (it !in 1L..OPEN_PGP_MAX_SIGNATURE_EPOCH_SECONDS || !timeConflict) {
        malformedOpenPgp(operation)
    }
}
