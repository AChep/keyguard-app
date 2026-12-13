package com.artemchep.keyguard.apple.lists

import com.artemchep.keyguard.apple.KeyguardCore
import com.artemchep.keyguard.apple.core.CoreControllers
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.util.webauthn.crypto.NativePasskeyCrypto
import com.artemchep.keyguard.util.webauthn.crypto.PasskeySignatureAlgorithm
import com.artemchep.keyguard.util.webauthn.registrationAlgorithms

/**
 * The AutoFill credential provider: suggestions, credentials, one-time codes and passkeys. Reached
 * through [KeyguardCore.autofill].
 */
@Suppress("TooManyFunctions") // One Swift-facing forwarder per bridge action.
class KeyguardAutofillCore internal constructor(
    private val controllers: CoreControllers,
) {
    companion object {
        fun supportsPasskeyRegistration(coseAlgorithm: Int): Boolean =
            PasskeySignatureAlgorithm.fromCoseOrNull(coseAlgorithm) in NativePasskeyCrypto.registrationAlgorithms
    }

    private val autofillController get() = controllers.autofillController
    private val passkeyController get() = controllers.passkeyController

    // AutoFill (credential provider)

    fun observeAutofillChanges(onChange: (Boolean) -> Unit, onFailure: () -> Unit): KeyguardCancellable =
        autofillController.observeChanges(onChange, onFailure)

    @Throws(Exception::class)
    suspend fun loadAutofillIndex(): com.artemchep.keyguard.apple.lists.AutofillIndexSnapshot? =
        autofillController.loadIndex()

    /** [recordId] is `accountId|cipherId` (an index or suggestion record id); null while locked or when gone. */
    @Throws(Exception::class)
    suspend fun loadAutofillCredential(recordId: String): AutofillCredentialSnapshot? =
        autofillController.loadAutofillCredential(recordId)

    /**
     * [serviceIdentifiers] are URLs / domains from `ASCredentialServiceIdentifier`. Matches come first (ranked like
     * the Android provider, `suggested` set), then every other login with a password. Empty while locked.
     */
    @Throws(Exception::class)
    suspend fun loadAutofillSuggestions(
        serviceIdentifiers: List<String>,
    ): List<AutofillSuggestionSnapshot> =
        autofillController.loadAutofillSuggestions(serviceIdentifiers)

    /** Like [loadAutofillSuggestions], but only logins with a valid TOTP secret. */
    @Throws(Exception::class)
    suspend fun loadOneTimeCodeSuggestions(
        serviceIdentifiers: List<String>,
    ): List<AutofillSuggestionSnapshot> =
        autofillController.loadOneTimeCodeSuggestions(serviceIdentifiers)

    /** TOTP code of the login [recordId] (`accountId|cipherId`); null while locked, when gone or without TOTP. */
    @Throws(Exception::class)
    suspend fun loadOneTimeCode(recordId: String): String? =
        autofillController.loadOneTimeCode(recordId)

    @Throws(Exception::class)
    suspend fun loadPasskeyRegistrationSuggestions(serviceIdentifiers: List<String>): List<AutofillSuggestionSnapshot> =
        autofillController.loadPasskeyRegistrationSuggestions(serviceIdentifiers)

    @Throws(Exception::class)
    suspend fun loadMatchingPasskeyIdentities(
        rpId: String,
        allowedCredentialIds: List<ByteArray>,
    ): List<PasskeyIdentitySnapshot> =
        passkeyController.loadMatchingPasskeyIdentities(rpId, allowedCredentialIds)

    /** Call after consent, inside the provider's store lock and before the write ([createPasskey]). */
    @Throws(Exception::class)
    suspend fun hasExcludedPasskeyCredential(rpId: String, credentialIds: List<ByteArray>): Boolean =
        passkeyController.hasExcludedPasskeyCredential(rpId, credentialIds)

    /**
     * [recordId] is a [PasskeyIdentitySnapshot.recordId]; the system supplies [clientDataHash]. Null while locked, or
     * when the credential is gone or does not match [expectedRpId] / [expectedCredentialId]. Invalid requests and
     * signing errors throw. [prfFirst] and [prfSecond] are the PRF inputs for this passkey, if the request has any.
     */
    @Throws(Exception::class)
    suspend fun assertPasskey(
        recordId: String,
        clientDataHash: ByteArray,
        expectedRpId: String,
        expectedCredentialId: ByteArray,
        allowedCredentialIds: List<ByteArray>,
        userVerification: String?,
        userVerified: Boolean,
        prfFirst: ByteArray?,
        prfSecond: ByteArray?,
    ): PasskeyAssertionSnapshot? =
        passkeyController.assertPasskey(
            recordId = recordId,
            clientDataHash = clientDataHash,
            expectedRpId = expectedRpId,
            expectedCredentialId = expectedCredentialId,
            allowedCredentialIds = allowedCredentialIds,
            userVerification = userVerification,
            userVerified = userVerified,
            prfFirst = prfFirst,
            prfSecond = prfSecond,
        )

    /**
     * Attaches a new passkey ("none" attestation) to the login [cipherRecordId] (`accountId|cipherId`). Null when
     * the login is gone or read-only, or saving fails; crypto errors throw. [prfRequested] creates a passkey that
     * supports the PRF, and [prfFirst] and [prfSecond] are the PRF inputs, if the request has any.
     * [coseAlgorithm] is the provider's first supported choice from the request.
     * An unsupported algorithm throws before generating a key.
     */
    @Throws(Exception::class)
    suspend fun createPasskey(
        cipherRecordId: String,
        rpId: String,
        rpName: String?,
        userName: String?,
        userDisplayName: String?,
        userHandle: ByteArray,
        coseAlgorithm: Int,
        userVerification: String?,
        userVerified: Boolean,
        prfRequested: Boolean,
        prfFirst: ByteArray?,
        prfSecond: ByteArray?,
    ): PasskeyRegistrationSnapshot? =
        passkeyController.createPasskey(
            cipherRecordId = cipherRecordId,
            rpId = rpId,
            rpName = rpName,
            userName = userName,
            userDisplayName = userDisplayName,
            userHandle = userHandle,
            coseAlgorithm = coseAlgorithm,
            userVerification = userVerification,
            userVerified = userVerified,
            prfRequested = prfRequested,
            prfFirst = prfFirst,
            prfSecond = prfSecond,
        )
}
