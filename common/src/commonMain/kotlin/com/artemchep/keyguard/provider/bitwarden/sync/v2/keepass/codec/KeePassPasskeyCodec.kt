package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec

import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryValue
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.service.passkey.useKeyOrNull
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.service.text.decodeOrNull
import com.artemchep.keyguard.common.util.useAndClear
import com.artemchep.keyguard.util.webauthn.PasskeyBase64
import com.artemchep.keyguard.util.webauthn.PasskeyCredentialId
import com.artemchep.keyguard.util.webauthn.crypto.NativePasskeyCrypto
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyProfile
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.CipherSourceCanonicalPaths
import com.artemchep.keyguard.core.store.bitwarden.CipherSourceData
import com.artemchep.keyguard.core.store.bitwarden.SourceBinding
import com.artemchep.keyguard.core.store.bitwarden.SourceProjectionId
import com.artemchep.keyguard.core.store.bitwarden.SourceRepresentation
import com.artemchep.keyguard.core.store.bitwarden.SourceRole
import kotlin.time.Instant

/**
 * Parser contract for the KeePassXC/KPEX passkey field layout.
 *
 * Fields consumed or written:
 *
 * | KeePass field                       | Direction | Parser use                         |
 * |-------------------------------------|-----------|------------------------------------|
 * | `KPEX_PASSKEY_USERNAME`             | both      | User name; falls back from KPXC key. |
 * | `KPXC_PASSKEY_USERNAME`             | decode    | Legacy username fallback.          |
 * | `KPEX_PASSKEY_CREDENTIAL_ID`        | both      | Base64url of the credential ID bytes. |
 * | `KPEX_PASSKEY_GENERATED_USER_ID`    | decode    | Legacy credential-id fallback.     |
 * | `KPEX_PASSKEY_PRIVATE_KEY_PEM`      | both      | PKCS#8 PEM private key, concealed. |
 * | `KPEX_PASSKEY_RELYING_PARTY`        | both      | Relying-party id.                  |
 * | `KPEX_PASSKEY_USER_HANDLE`          | both      | Base64url user handle, concealed.  |
 * | `KPEX_PASSKEY_FLAG_BE`              | both      | Backup-eligible boolean.           |
 * | `KPEX_PASSKEY_FLAG_BS`              | both      | Backup-state boolean.              |
 * | `KPEX_PASSKEY_PRF`                  | both      | Base64url PRF secret, concealed.   |
 * | `Passkey` field and `Passkey` tag   | decode    | Display markers consumed if seen.  |
 *
 * No field names the algorithm: every app takes it from the private key, which may
 * be of any [PasskeyKeyProfile].
 *
 * Decode requires username, credential id, private key, relying party, and user
 * handle to be valid; the PRF secret is optional. An entry without one of them, or
 * with a key Keyguard can't sign with, keeps its fields as custom fields. Because
 * KPEX lacks full Bitwarden metadata, decode reconstructs a public-key discoverable
 * credential with counter `0`, display name equal to username, and the supplied
 * creation date. Backup flags are stored in binding parameters.
 *
 * KeePassXC uses the credential ID field as is, so it holds the base64url of
 * the ID's bytes. Keyguard stores a 16-byte ID in the UUID form, so decode
 * reads the field back into that form; it also reads the UUID form, which
 * older versions wrote to the field as is.
 *
 * Encode writes KPEX only for a public-key discoverable credential with valid
 * base64url id/user handle, non-blank relying party, a private key Keyguard can
 * sign with, and a decodable PRF secret if it has one. KPEX has no field for a PRF
 * secret without user verification, so a credential with one is not representable
 * either. Other credentials are left to the parent codec's concealed
 * `FIDO2 Credentials Blob #<index>` fallback.
 *
 * Encode also keeps a passkey of another app in place. A key Keyguard can't sign with
 * returns as is to the KPEX fields it came from, and a new passkey doesn't join KPEX
 * fields that decode left as custom fields.
 */
internal class KeePassPasskeyCodec(
    private val base64Service: Base64Service,
) {
    /** Whether the entry holds a passkey, even one that [decode] can't read. */
    fun detects(remote: Entry): Boolean = PRIVATE_KEY_FIELD_KEY in remote.fields

    fun decode(
        scope: DecodeToCipherScope,
        remote: Entry,
        creationDate: Instant,
    ): DecodedPasskeys {
        val source = decodeCanonicalPasskey(remote)
            ?: return DecodedPasskeys(
                credentials = emptyList(),
                bindings = emptyList(),
            )

        source.sourceFields().forEach { field ->
            scope.consumeField(field.key)
        }
        scope.consumeField(PASSKEY_DISPLAY_FIELD_KEY)
        scope.consumeTag(PASSKEY_TAG)

        return DecodedPasskeys(
            credentials = listOf(source.toCredential(creationDate)),
            bindings = listOf(source.toBinding(remote)),
        )
    }

    /** [customFields] are the item's own fields, with the KPEX fields that [decode] left there. */
    fun encode(
        credentials: List<BitwardenCipher.Login.Fido2Credentials>,
        sourceData: CipherSourceData?,
        customFields: List<BitwardenCipher.Field> = emptyList(),
    ): EncodedPasskeys {
        if (credentials.isEmpty()) {
            return EncodedPasskeys(
                writes = emptyList(),
                encodedCount = 0,
                sourceData = sourceData.rebuildKeepass(
                    stripPaths = setOf(CipherSourceCanonicalPaths.LOGIN_FIDO2_CREDENTIALS),
                    newBindings = emptyList(),
                ),
            )
        }

        val credential = credentials.first()
        val binding = credential.credentialId?.let { credentialId ->
            sourceData
                .keepassBindingsFor(setOf(CipherSourceCanonicalPaths.LOGIN_FIDO2_CREDENTIALS))
                .bindingFor(
                    path = CipherSourceCanonicalPaths.LOGIN_FIDO2_CREDENTIALS,
                    selector = mapOf(SELECTOR_CREDENTIAL_ID to credentialId),
                )
        }
        val encoded = credential
            .takeIf { it.isKpexRepresentable() }
            ?.takeUnless { customFields.any { field -> field.isLeftoverOfAnotherPasskey(binding) } }
            ?.let { encodeCredential(credential = it, binding = binding) }
        return if (encoded != null) {
            EncodedPasskeys(
                writes = encoded.writes,
                encodedCount = 1,
                sourceData = sourceData.rebuildKeepass(
                    stripPaths = setOf(CipherSourceCanonicalPaths.LOGIN_FIDO2_CREDENTIALS),
                    newBindings = listOf(encoded.binding),
                ),
            )
        } else {
            EncodedPasskeys(
                writes = emptyList(),
                encodedCount = 0,
                sourceData = sourceData.rebuildKeepass(
                    stripPaths = setOf(CipherSourceCanonicalPaths.LOGIN_FIDO2_CREDENTIALS),
                    newBindings = emptyList(),
                ),
            )
        }
    }

    /**
     * Whether writing a passkey with the [binding] to the KPEX fields would replace a
     * passkey that [decode] could not read, or give the next [decode] a part of one.
     */
    private fun BitwardenCipher.Field.isLeftoverOfAnotherPasskey(
        binding: SourceBinding?,
    ): Boolean = name == PRIVATE_KEY_FIELD_KEY ||
            binding == null && name?.startsWith(FIELD_KEY_PREFIX) == true

    private fun decodeCanonicalPasskey(
        remote: Entry,
    ): DecodedPasskeySource? {
        val username = selectField(
            remote = remote,
            canonicalKey = USERNAME_FIELD_KEY,
            fallbackKey = USERNAME_FALLBACK_FIELD_KEY,
            role = SOURCE_ROLE_USERNAME,
            representationId = KeePassPasskeyRepresentationIds.TEXT,
            validate = { it.isNotBlank() },
        ) ?: return null
        val (credentialId, storedCredentialId) = decodeCredentialId(remote)
            ?: return null
        val relyingParty = remote.fields[RELYING_PARTY_FIELD_KEY]
            ?.takeIf { value -> value.content.isNotBlank() }
            ?.let { value ->
                DecodedPasskeySourceField(
                    key = RELYING_PARTY_FIELD_KEY,
                    value = value,
                    role = SOURCE_ROLE_RELYING_PARTY,
                    representationId = KeePassPasskeyRepresentationIds.TEXT,
                )
            } ?: return null
        val userHandle = remote.fields[USER_HANDLE_FIELD_KEY]
            ?.takeIf { value -> isValidBase64Url(value.content) }
            ?.let { value ->
                DecodedPasskeySourceField(
                    key = USER_HANDLE_FIELD_KEY,
                    value = value,
                    role = SOURCE_ROLE_USER_HANDLE,
                    representationId = KeePassPasskeyRepresentationIds.BASE64URL,
                )
            } ?: return null
        val (privateKey, storedPrivateKey) = decodePrivateKey(remote)
            ?: return null
        val backupEligible = remote.fields[BACKUP_ELIGIBLE_FIELD_KEY]
            ?.let { value -> parsePasskeyBool(value.content)?.let { value to it } }
        val backupState = remote.fields[BACKUP_STATE_FIELD_KEY]
            ?.let { value -> parsePasskeyBool(value.content)?.let { value to it } }
        val prfSecret = remote.fields[PRF_FIELD_KEY]
            ?.takeIf { value -> isValidBase64Url(value.content) }
            ?.let { value ->
                DecodedPasskeySourceField(
                    key = PRF_FIELD_KEY,
                    value = value,
                    role = SOURCE_ROLE_PRF,
                    representationId = KeePassPasskeyRepresentationIds.BASE64URL,
                )
            }

        return DecodedPasskeySource(
            username = username,
            credentialId = credentialId,
            storedCredentialId = storedCredentialId,
            privateKey = privateKey,
            storedPrivateKey = storedPrivateKey,
            relyingParty = relyingParty,
            userHandle = userHandle,
            backupEligible = backupEligible,
            backupState = backupState,
            prfSecret = prfSecret,
        )
    }

    /** The credential ID field and the form Keyguard stores the ID in. */
    private fun decodeCredentialId(
        remote: Entry,
    ): Pair<DecodedPasskeySourceField, String>? {
        val field = selectField(
            remote = remote,
            canonicalKey = CREDENTIAL_ID_FIELD_KEY,
            fallbackKey = GENERATED_USER_ID_FIELD_KEY,
            role = SOURCE_ROLE_CREDENTIAL_ID,
            representationId = KeePassPasskeyRepresentationIds.BASE64URL,
            validate = ::isValidBase64Url,
        ) ?: return null
        return base64UrlToCredentialId(field.value.content)
            ?.let { storedCredentialId -> field to storedCredentialId }
    }

    /** The private key field and the key in it; `null` for a key Keyguard can't sign with. */
    private fun decodePrivateKey(
        remote: Entry,
    ): Pair<DecodedPasskeySourceField, StoredPrivateKey>? {
        val value = remote.fields[PRIVATE_KEY_FIELD_KEY] ?: return null
        val field = DecodedPasskeySourceField(
            key = PRIVATE_KEY_FIELD_KEY,
            value = value,
            role = SOURCE_ROLE_PRIVATE_KEY,
            representationId = KeePassPasskeyRepresentationIds.PKCS8_PEM,
        )
        return pemBody(value.content)
            ?.let(base64Service::decodeOrNull)
            ?.useAndClear(::storedPrivateKeyOrNull)
            ?.let { storedPrivateKey -> field to storedPrivateKey }
    }

    private fun selectField(
        remote: Entry,
        canonicalKey: String,
        fallbackKey: String,
        role: SourceRole,
        representationId: SourceRepresentation,
        validate: (String) -> Boolean,
    ): DecodedPasskeySourceField? {
        val canonical = remote.fields[canonicalKey]
        if (canonical != null && validate(canonical.content)) {
            return DecodedPasskeySourceField(
                key = canonicalKey,
                value = canonical,
                role = role,
                representationId = representationId,
            )
        }
        val fallback = remote.fields[fallbackKey]
        if (fallback != null && validate(fallback.content)) {
            return DecodedPasskeySourceField(
                key = fallbackKey,
                value = fallback,
                role = role,
                representationId = representationId,
            )
        }
        return null
    }

    private fun DecodedPasskeySource.toCredential(
        creationDate: Instant,
    ): BitwardenCipher.Login.Fido2Credentials = BitwardenCipher.Login.Fido2Credentials(
        credentialId = storedCredentialId,
        keyType = PUBLIC_KEY_CREDENTIAL_TYPE,
        keyAlgorithm = storedPrivateKey.profile.keyAlgorithm,
        keyCurve = storedPrivateKey.profile.keyCurve,
        keyValue = storedPrivateKey.keyValue,
        rpId = relyingParty.value.content,
        rpName = null,
        counter = DEFAULT_COUNTER,
        userHandle = userHandle.value.content,
        userName = username.value.content,
        userDisplayName = username.value.content,
        discoverable = DEFAULT_DISCOVERABLE,
        creationDate = creationDate,
        prfSecret = prfSecret?.value?.content,
    )

    private fun DecodedPasskeySource.toBinding(
        remote: Entry,
    ): SourceBinding = sourceBinding(
        canonicalPaths = listOf(CipherSourceCanonicalPaths.LOGIN_FIDO2_CREDENTIALS),
        sourceFields = sourceFields().map { field ->
            decodedSourceFieldRef(
                remote = remote,
                key = field.key,
                value = field.value,
                role = field.role,
                representationId = field.representationId,
            )
        },
        projectionId = KeePassPasskeyProjectionIds.KPEX_PASSKEY,
        selector = mapOf(SELECTOR_CREDENTIAL_ID to storedCredentialId),
        parameters = buildMap {
            backupEligible?.let { put(PARAM_BACKUP_ELIGIBLE, it.second.toString()) }
            backupState?.let { put(PARAM_BACKUP_STATE, it.second.toString()) }
        },
    )

    // Decode hardcodes these values (toCredential), so the KPEX fields would lose others.
    private fun BitwardenCipher.Login.Fido2Credentials.isKpexRepresentable(): Boolean =
        keyType == PUBLIC_KEY_CREDENTIAL_TYPE &&
                discoverable == DEFAULT_DISCOVERABLE &&
                prfSecretWithoutUv == null

    private fun encodeCredential(
        credential: BitwardenCipher.Login.Fido2Credentials,
        binding: SourceBinding?,
    ): EncodedBindingPasskey? {
        val storedCredentialId = credential.credentialId ?: return null
        val credentialId = credentialIdToBase64Url(storedCredentialId) ?: return null
        // The KDBX passkey field set has no way to say "no user handle", so a
        // credential without one is not projectable.
        val userHandle = credential.userHandle?.takeIf(::isValidBase64Url)
            ?: return null
        if (credential.rpId.isBlank()) return null

        val username = credential.userName
            ?.takeIf { it.isNotBlank() }
            ?: credential.userDisplayName
                ?.takeIf { it.isNotBlank() }
            ?: return null
        val backupEligible = binding
            ?.parameters
            ?.get(PARAM_BACKUP_ELIGIBLE)
            ?.toBooleanStrictOrNull()
            ?: DEFAULT_BACKUP_ELIGIBLE
        val backupState = binding
            ?.parameters
            ?.get(PARAM_BACKUP_STATE)
            ?.toBooleanStrictOrNull()
            ?: DEFAULT_BACKUP_STATE
        // A PRF secret that does not decode is left for the lossless blob path.
        val prfSecret = credential.prfSecret
            ?.let { prfSecretToBase64Url(it) ?: return null }
        // Older versions also decoded keys that Keyguard can't sign with.
        val privateKeyPem = encodePrivateKey(credential.keyValue, keepUnusable = binding != null)
            ?: return null

        val writes = listOfNotNull(
            keepassFieldWrite(USERNAME_FIELD_KEY, username, concealed = false),
            keepassFieldWrite(CREDENTIAL_ID_FIELD_KEY, credentialId, concealed = true),
            keepassFieldWrite(PRIVATE_KEY_FIELD_KEY, privateKeyPem, concealed = true),
            keepassFieldWrite(RELYING_PARTY_FIELD_KEY, credential.rpId, concealed = false),
            keepassFieldWrite(USER_HANDLE_FIELD_KEY, userHandle, concealed = true),
            keepassFieldWrite(BACKUP_ELIGIBLE_FIELD_KEY, backupEligible.toKeePassBool(), concealed = false),
            keepassFieldWrite(BACKUP_STATE_FIELD_KEY, backupState.toKeePassBool(), concealed = false),
            prfSecret?.let { keepassFieldWrite(PRF_FIELD_KEY, it, concealed = true) },
        )
        val binding2 = sourceBinding(
            canonicalPaths = listOf(CipherSourceCanonicalPaths.LOGIN_FIDO2_CREDENTIALS),
            sourceFields = writes.mapIndexed { index, write ->
                encodedSourceFieldRef(
                    key = write.key,
                    concealed = write.value.isConcealed(),
                    role = roleForKey(write.key),
                    representationId = representationForKey(write.key),
                    order = index,
                )
            },
            projectionId = KeePassPasskeyProjectionIds.KPEX_PASSKEY,
            selector = mapOf(SELECTOR_CREDENTIAL_ID to storedCredentialId),
            parameters = mapOf(
                PARAM_BACKUP_ELIGIBLE to backupEligible.toString(),
                PARAM_BACKUP_STATE to backupState.toString(),
            ),
        )
        return EncodedBindingPasskey(
            writes = writes,
            binding = binding2,
        )
    }

    // KeePassXC uses the credential ID as is, so it must be the
    // base64url of the ID's bytes, not a UUID as Keyguard stores it.
    private fun credentialIdToBase64Url(
        value: String,
    ): String? = PasskeyCredentialId.encodeOrNull(value)
        ?.let(PasskeyBase64::encodeToString)

    // Keyguard stores a 16-byte ID as a UUID. Older versions
    // wrote that UUID to the field as is, so it is read too.
    private fun base64UrlToCredentialId(
        value: String,
    ): String? = PasskeyCredentialId.encodeOrNull(value)
        ?.let(PasskeyCredentialId::decode)

    // KeePassXC keeps the PRF secret as unpadded base64url.
    private fun prfSecretToBase64Url(
        value: String,
    ): String? = PasskeyBase64.decodePrfSecretOrNull(value)
        ?.let(PasskeyBase64::encodeToString)

    /**
     * Writes the canonical PKCS#8 form of the key, the only one that some apps read. A
     * key Keyguard can't sign with is written as is if [keepUnusable], `null` otherwise.
     */
    private fun encodePrivateKey(
        keyValue: String,
        keepUnusable: Boolean,
    ): String? = PasskeyBase64.decodeStoredKeyOrNull(keyValue)?.useAndClear { der ->
        NativePasskeyCrypto.useKeyOrNull(der) { key -> derToPem(key.privateKeyPkcs8) }
            ?: der.takeIf { keepUnusable }?.let(::derToPem)
    }

    private fun derToPem(
        der: ByteArray,
    ): String {
        val body = base64Service.encodeToString(der)
            .chunked(PEM_LINE_LENGTH)
            .joinToString("\n")
        return "$PRIVATE_KEY_BEGIN\n$body\n$PRIVATE_KEY_END"
    }

    private fun pemBody(
        value: String,
    ): String? {
        val trimmed = value.trim()
        if (!trimmed.startsWith(PRIVATE_KEY_BEGIN)) return null
        if (!trimmed.endsWith(PRIVATE_KEY_END)) return null
        return trimmed
            .removePrefix(PRIVATE_KEY_BEGIN)
            .removeSuffix(PRIVATE_KEY_END)
            .filterNot { it.isWhitespace() }
            .takeIf { it.isNotEmpty() }
    }

    private fun isValidBase64Url(
        value: String,
    ): Boolean {
        if (!BASE64_URL_REGEX.matches(value)) return false
        return runCatchingNonFatal {
            PasskeyBase64.decode(value).isNotEmpty()
        }.getOrDefault(false)
    }

    private fun parsePasskeyBool(
        value: String,
    ): Boolean? = when (value.trim().lowercase()) {
        "1", "true" -> true
        "0", "false" -> false
        else -> null
    }

    private fun Boolean.toKeePassBool(): String = if (this) "1" else "0"

    private fun DecodedPasskeySource.sourceFields(): List<DecodedPasskeySourceField> = buildList {
        add(username)
        add(credentialId)
        add(privateKey)
        add(relyingParty)
        add(userHandle)
        backupEligible?.let { (value, _) ->
            add(
                DecodedPasskeySourceField(
                    key = BACKUP_ELIGIBLE_FIELD_KEY,
                    value = value,
                    role = SOURCE_ROLE_BACKUP_ELIGIBLE,
                    representationId = KeePassPasskeyRepresentationIds.BOOL,
                ),
            )
        }
        backupState?.let { (value, _) ->
            add(
                DecodedPasskeySourceField(
                    key = BACKUP_STATE_FIELD_KEY,
                    value = value,
                    role = SOURCE_ROLE_BACKUP_STATE,
                    representationId = KeePassPasskeyRepresentationIds.BOOL,
                ),
            )
        }
        prfSecret?.let(::add)
    }

    private fun roleForKey(key: String): SourceRole? = when (key) {
        USERNAME_FIELD_KEY -> SOURCE_ROLE_USERNAME
        CREDENTIAL_ID_FIELD_KEY -> SOURCE_ROLE_CREDENTIAL_ID
        PRIVATE_KEY_FIELD_KEY -> SOURCE_ROLE_PRIVATE_KEY
        RELYING_PARTY_FIELD_KEY -> SOURCE_ROLE_RELYING_PARTY
        USER_HANDLE_FIELD_KEY -> SOURCE_ROLE_USER_HANDLE
        BACKUP_ELIGIBLE_FIELD_KEY -> SOURCE_ROLE_BACKUP_ELIGIBLE
        BACKUP_STATE_FIELD_KEY -> SOURCE_ROLE_BACKUP_STATE
        PRF_FIELD_KEY -> SOURCE_ROLE_PRF
        else -> null
    }

    private fun representationForKey(key: String): SourceRepresentation? = when (key) {
        USERNAME_FIELD_KEY, RELYING_PARTY_FIELD_KEY -> KeePassPasskeyRepresentationIds.TEXT
        CREDENTIAL_ID_FIELD_KEY, USER_HANDLE_FIELD_KEY, PRF_FIELD_KEY -> KeePassPasskeyRepresentationIds.BASE64URL
        PRIVATE_KEY_FIELD_KEY -> KeePassPasskeyRepresentationIds.PKCS8_PEM
        BACKUP_ELIGIBLE_FIELD_KEY, BACKUP_STATE_FIELD_KEY -> KeePassPasskeyRepresentationIds.BOOL
        else -> null
    }

    data class DecodedPasskeys(
        val credentials: List<BitwardenCipher.Login.Fido2Credentials>,
        val bindings: List<SourceBinding>,
    )

    data class EncodedPasskeys(
        val writes: List<KeePassFieldWrite>,
        /** Number of leading credentials stored in KPEX fields, either zero or one. */
        val encodedCount: Int,
        val sourceData: CipherSourceData?,
    )

    private data class DecodedPasskeySource(
        val username: DecodedPasskeySourceField,
        val credentialId: DecodedPasskeySourceField,
        /** The form Keyguard stores the [credentialId] in. */
        val storedCredentialId: String,
        val privateKey: DecodedPasskeySourceField,
        /** The form Keyguard stores the [privateKey] in. */
        val storedPrivateKey: StoredPrivateKey,
        val relyingParty: DecodedPasskeySourceField,
        val userHandle: DecodedPasskeySourceField,
        val backupEligible: Pair<EntryValue, Boolean>?,
        val backupState: Pair<EntryValue, Boolean>?,
        val prfSecret: DecodedPasskeySourceField?,
    )

    private data class DecodedPasskeySourceField(
        val key: String,
        val value: EntryValue,
        val role: SourceRole,
        val representationId: SourceRepresentation,
    )

    private data class EncodedBindingPasskey(
        val writes: List<KeePassFieldWrite>,
        val binding: SourceBinding,
    )

    private companion object {
        const val FIELD_KEY_PREFIX = "KPEX_PASSKEY_"
        const val USERNAME_FIELD_KEY = "KPEX_PASSKEY_USERNAME"
        const val USERNAME_FALLBACK_FIELD_KEY = "KPXC_PASSKEY_USERNAME"
        const val CREDENTIAL_ID_FIELD_KEY = "KPEX_PASSKEY_CREDENTIAL_ID"
        const val GENERATED_USER_ID_FIELD_KEY = "KPEX_PASSKEY_GENERATED_USER_ID"
        const val PRIVATE_KEY_FIELD_KEY = "KPEX_PASSKEY_PRIVATE_KEY_PEM"
        const val RELYING_PARTY_FIELD_KEY = "KPEX_PASSKEY_RELYING_PARTY"
        const val USER_HANDLE_FIELD_KEY = "KPEX_PASSKEY_USER_HANDLE"
        const val BACKUP_ELIGIBLE_FIELD_KEY = "KPEX_PASSKEY_FLAG_BE"
        const val BACKUP_STATE_FIELD_KEY = "KPEX_PASSKEY_FLAG_BS"
        const val PRF_FIELD_KEY = "KPEX_PASSKEY_PRF"
        const val PASSKEY_DISPLAY_FIELD_KEY = "Passkey"
        const val PASSKEY_TAG = "Passkey"

        val SOURCE_ROLE_USERNAME = SourceRole("username")
        val SOURCE_ROLE_CREDENTIAL_ID = SourceRole("credentialId")
        val SOURCE_ROLE_PRIVATE_KEY = SourceRole("privateKey")
        val SOURCE_ROLE_RELYING_PARTY = SourceRole("relyingParty")
        val SOURCE_ROLE_USER_HANDLE = SourceRole("userHandle")
        val SOURCE_ROLE_BACKUP_ELIGIBLE = SourceRole("backupEligible")
        val SOURCE_ROLE_BACKUP_STATE = SourceRole("backupState")
        val SOURCE_ROLE_PRF = SourceRole("prfSecret")

        const val SELECTOR_CREDENTIAL_ID = "credentialId"
        const val PARAM_BACKUP_ELIGIBLE = "backupEligible"
        const val PARAM_BACKUP_STATE = "backupState"

        const val PUBLIC_KEY_CREDENTIAL_TYPE = "public-key"
        const val DEFAULT_COUNTER = "0"
        const val DEFAULT_DISCOVERABLE = "true"
        const val DEFAULT_BACKUP_ELIGIBLE = true
        const val DEFAULT_BACKUP_STATE = true

        const val PRIVATE_KEY_BEGIN = "-----BEGIN PRIVATE KEY-----"
        const val PRIVATE_KEY_END = "-----END PRIVATE KEY-----"
        const val PEM_LINE_LENGTH = 64

        val BASE64_URL_REGEX = Regex("^[A-Za-z0-9_-]+$")
    }
}

/** The form Keyguard stores a private key in. */
private class StoredPrivateKey(
    val keyValue: String,
    val profile: PasskeyKeyProfile,
)

private fun storedPrivateKeyOrNull(der: ByteArray): StoredPrivateKey? =
    NativePasskeyCrypto.useKeyOrNull(der) { key ->
        StoredPrivateKey(
            keyValue = PasskeyBase64.encodeToString(key.privateKeyPkcs8),
            profile = key.profile,
        )
    }

/**
 * Older versions read every passkey of the KPEX fields as a P-256 one, and kept its key
 * as the file has it. This gives such a passkey the key fields that [decoded] has, so
 * that a merge sees one passkey instead of two.
 */
internal fun BitwardenCipher.withPasskeyKeysOf(decoded: BitwardenCipher): BitwardenCipher {
    val login = login ?: return this
    val decodedPasskeys = decoded.login?.fido2Credentials.orEmpty()
    val passkeys = login.fido2Credentials.map { passkey ->
        val match = decodedPasskeys
            .firstOrNull { it.credentialId == passkey.credentialId && it.rpId == passkey.rpId }
            ?: return@map passkey
        val aligned = passkey.copy(
            keyAlgorithm = match.keyAlgorithm,
            keyCurve = match.keyCurve,
            keyValue = match.keyValue,
        )
        aligned.takeIf { it == passkey || passkey.hasKey(match.keyValue) } ?: passkey
    }
    return copy(login = login.copy(fido2Credentials = passkeys))
}

private fun BitwardenCipher.Login.Fido2Credentials.hasKey(storedKeyValue: String): Boolean =
    PasskeyBase64.decodeStoredKeyOrNull(keyValue)
        ?.useAndClear(::storedPrivateKeyOrNull)
        ?.keyValue == storedKeyValue

internal object KeePassPasskeyProjectionIds {
    val KPEX_PASSKEY = SourceProjectionId("keepass.passkey.kpex")
}

internal object KeePassPasskeyRepresentationIds {
    val TEXT = SourceRepresentation("keepass.passkey.text")
    val BASE64URL = SourceRepresentation("keepass.passkey.base64url")
    val PKCS8_PEM = SourceRepresentation("keepass.passkey.pkcs8-pem")
    val BOOL = SourceRepresentation("keepass.passkey.bool")
}
