package com.artemchep.keyguard.apple.lists

import com.artemchep.keyguard.common.service.directorywatcher.FileWatcherService
import com.artemchep.keyguard.common.service.file.FileAccessToken
import com.artemchep.keyguard.copy.FileWatcherServiceApple
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.di.resolveOrCancel
import com.artemchep.keyguard.di.withKoin
import com.artemchep.keyguard.di.withVaultSession
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.platform.util.hasAutofill
import com.artemchep.keyguard.platform.withTestAppleStorage
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.util.webauthn.ENABLE_ES384_PASSKEY_CREATION
import com.artemchep.keyguard.util.webauthn.ENABLE_ES512_PASSKEY_CREATION
import com.artemchep.keyguard.util.webauthn.ENABLE_ML_DSA_PASSKEY_CREATION
import com.artemchep.keyguard.util.webauthn.PasskeyCredentialId
import com.artemchep.keyguard.util.webauthn.WebAuthnAllowedCredentialDescriptors
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeout
import org.koin.dsl.module

class AutofillMetadataTest {
    private val now = Instant.fromEpochSeconds(1)
    private val uri = BitwardenCipher.Login.Uri(uri = "https://example.test")
    private fun cipher(login: BitwardenCipher.Login) = BitwardenCipher(
        accountId = "account", cipherId = "item", revisionDate = now,
        service = BitwardenService(), name = "Login", notes = null, favorite = false,
        reprompt = BitwardenCipher.RepromptType.None, type = BitwardenCipher.Type.Login, login = login,
    )
    private fun passkey(id: String?) = BitwardenCipher.Login.Fido2Credentials(
        credentialId = id, keyType = "public-key", keyAlgorithm = "ECDSA", keyCurve = "P-256",
        keyValue = "AQID", rpId = "example.test", rpName = null, counter = "0",
        userHandle = "dXNlcg", discoverable = "true", creationDate = now,
    )

    @Test
    fun extensionSessionDefersMutationSyncWithoutResolvingNetworkServices() = kotlinx.coroutines.test.runTest {
        // The extension session must stay usable without instantiating any
        // networking, sync or licensing service: both queue use cases resolve to
        // no-ops in the AutoFill runtime.
        val overrides = module {
            single<com.artemchep.keyguard.platform.AppleSessionMode> {
                com.artemchep.keyguard.platform.AppleSessionMode.AUTOFILL
            }
            single<com.artemchep.keyguard.common.usecase.GetLicensePremium> {
                object : com.artemchep.keyguard.common.usecase.GetLicensePremium {
                    override fun invoke() = kotlinx.coroutines.flow.flowOf(false)
                }
            }
        }
        withTestAppleStorage { directories ->
            directories.withKoin(overrides) { koin ->
                val masterKey = com.artemchep.keyguard.common.model.MasterKey(
                    com.artemchep.keyguard.common.model.MasterKdfVersion.V1, ByteArray(32),
                )
                koin.withVaultSession(masterKey) { session ->
                    session.resolveOrCancel { get<com.artemchep.keyguard.common.usecase.QueueSyncById>() }(
                        com.artemchep.keyguard.common.model.AccountId("account"),
                    ).bind()
                    session.resolveOrCancel { get<com.artemchep.keyguard.common.usecase.QueueSyncAll>() }().bind()
                    val watcher = session.resolveOrCancel { get<FileWatcherService>() }
                    assertFalse(watcher is FileWatcherServiceApple)
                    val events = withTimeout(1_000L) {
                        watcher.uriChangedFlow(
                            uri = "file:///tmp/autofill.kdbx",
                            accessToken = FileAccessToken("invalid-bookmark"),
                        ).toList()
                    }
                    assertTrue(events.isEmpty())
                }
            }
        }
    }

    @Test
    fun releaseCapabilitiesIncludeAppleAndDesktopButNotUnsupportedAndroidDevices() {
        assertTrue(Platform.Mobile.Ios.Native.hasAutofill())
        assertTrue(Platform.Desktop.MacOS.Native(majorVersion = 26).hasAutofill())
        // The browser extension.
        assertTrue(Platform.Desktop.MacOS.Jvm(majorVersion = 26).hasAutofill())
        assertTrue(Platform.Mobile.Android(false, false, 35).hasAutofill())
        assertFalse(Platform.Mobile.Android(true, false, 35).hasAutofill())
        assertFalse(Platform.Mobile.Android(false, true, 35).hasAutofill())
    }

    @Test
    fun deletedArchivedAndHiddenAccountsCannotResolveOrPublishCredentials() {
        val cipher = cipher(BitwardenCipher.Login(uris = listOf(uri), password = "password"))
        assertTrue(cipher.isAutofillEligible(emptySet()))
        assertFalse(cipher.copy(deletedDate = now).isAutofillEligible(emptySet()))
        assertFalse(cipher.copy(service = cipher.service.copy(deleted = true)).isAutofillEligible(emptySet()))
        assertFalse(cipher.isAutofillEligible(setOf("account")))
        val archived = cipher.copy(archivedDate = now)
        assertFalse(archived.isAutofillEligible(emptySet()))
        // Still stored: an archived passkey excludes another one for the same account.
        assertTrue(archived.isAutofillEligible(emptySet(), includeArchived = true))
    }

    @Test
    fun neverUrisAndDuplicatesAreNotPublished() {
        val cipher = cipher(BitwardenCipher.Login(uris = listOf(
            uri, uri, uri.copy(uri = "https://excluded.test", match = BitwardenCipher.Login.Uri.MatchType.Never),
            uri.copy(uri = null), uri.copy(uri = " "),
        ), password = "password"))
        val identities = listOf(cipher).toAutofillIndex(excludeInheritedUris = false).passwords
        assertEquals(listOf("https://example.test"), identities.map { it.serviceIdentifier })
        assertEquals("account|item", identities.single().recordId)
    }

    @Test
    fun inheritedNeverExcludesPasswordsAndCodesButKeepsExplicitOverridesAndPasskeys() {
        val explicit = uri.copy(match = BitwardenCipher.Login.Uri.MatchType.Exact)
        val ciphers = listOf(cipher(BitwardenCipher.Login(
            uris = listOf(uri, explicit, uri.copy(uri = "https://inherited.test")),
            password = "password",
            totp = "JBSWY3DPEHPK3PXP",
            fido2Credentials = listOf(passkey("59e2144e-f203-48dd-8aa1-65986c24d87d")),
        )))
        val excluded = ciphers.toAutofillIndex(excludeInheritedUris = true)
        // Filtering must happen before deduplication so the explicit override survives.
        assertEquals(listOf(uri.uri), excluded.passwords.map { it.serviceIdentifier })
        assertEquals(excluded.passwords, excluded.oneTimeCodes)
        assertEquals(1, excluded.passkeys.size)
        val restored = ciphers.toAutofillIndex(excludeInheritedUris = false)
        assertEquals(listOf(uri.uri, "https://inherited.test"), restored.passwords.map { it.serviceIdentifier })
    }

    @Test
    fun unparseableTotpIsExcludedFromBothManualPickerAndSystemIndex() {
        val invalid = cipher(BitwardenCipher.Login(uris = listOf(uri), totp = "otpauth://totp/Example?digits=invalid"))
        val valid = cipher(BitwardenCipher.Login(uris = listOf(uri), totp = "JBSWY3DPEHPK3PXP"))
        assertFalse(invalid.hasAutofillOneTimeCode())
        assertFalse(cipher(BitwardenCipher.Login(uris = listOf(uri), totp = " ")).hasAutofillOneTimeCode())
        assertTrue(valid.hasAutofillOneTimeCode())
        assertEquals(1, listOf(invalid, valid).toAutofillIndex(excludeInheritedUris = false).oneTimeCodes.size)
    }

    @Test
    fun supportedPasskeyOnlyLoginsAppearInIndexAndPickerWithoutPasswordSuggestions() {
        val id = "59e2144e-f203-48dd-8aa1-65986c24d87d"
        assertTrue(KeyguardAutofillCore.supportsPasskeyRegistration(-7))
        assertEquals(ENABLE_ES384_PASSKEY_CREATION, KeyguardAutofillCore.supportsPasskeyRegistration(-35))
        assertEquals(ENABLE_ES512_PASSKEY_CREATION, KeyguardAutofillCore.supportsPasskeyRegistration(-36))
        assertEquals(ENABLE_ML_DSA_PASSKEY_CREATION, KeyguardAutofillCore.supportsPasskeyRegistration(-48))
        assertEquals(ENABLE_ML_DSA_PASSKEY_CREATION, KeyguardAutofillCore.supportsPasskeyRegistration(-49))
        // EdDSA and RS256 passkeys sign in, but are not created.
        assertFalse(KeyguardAutofillCore.supportsPasskeyRegistration(-8))
        assertFalse(KeyguardAutofillCore.supportsPasskeyRegistration(-257))
        val credentials = listOf(
            passkey(id).copy(keyCurve = "P-384"),
            passkey(id).copy(keyCurve = "P-521"),
            passkey(id).copy(keyAlgorithm = "ML-DSA-44", keyCurve = ""),
            passkey(id).copy(keyAlgorithm = "ML-DSA-65", keyCurve = ""),
            passkey(id).copy(keyAlgorithm = "EdDSA", keyCurve = "Ed25519"),
            passkey(id).copy(keyAlgorithm = "RSASSA-PKCS1-v1_5", keyCurve = ""),
        )
        for (stored in credentials) {
            val ciphers = listOf(cipher(BitwardenCipher.Login(uris = listOf(uri), fido2Credentials = listOf(stored))))
            val snapshot = ciphers.toAutofillIndex(excludeInheritedUris = false)
            assertTrue(snapshot.passwords.isEmpty())
            val bytes = PasskeyCredentialId.encode(id)
            assertContentEquals(bytes, snapshot.passkeys.single().credentialId)
            assertEquals(0, snapshot.skippedPasskeys)
            val allowed = WebAuthnAllowedCredentialDescriptors.fromCredentialIds(listOf(bytes))
            val matches = ciphers.toPasskeyIdentities(rpId = "example.test", allowedCredentials = allowed)
            assertContentEquals(bytes, matches.single().credentialId)
        }
    }

    @Test
    fun malformedPasskeyCannotBlockValidPasswordAndPasskeyIndexing() {
        val id = "59e2144e-f203-48dd-8aa1-65986c24d87d"
        // Keys the authenticator cannot sign with.
        val unsignable = listOf(passkey(id).copy(keyValue = ""), passkey(id).copy(keyCurve = "secp256k1"))
        val cipher = cipher(BitwardenCipher.Login(uris = listOf(uri), password = "password", fido2Credentials = listOf(
            passkey(null), passkey("not-a-uuid").copy(userHandle = "%%%"),
            // A padded user handle carries the same bytes as the canonical one.
            passkey(id).copy(userHandle = "dXNlcg=="),
        ) + unsignable))
        val snapshot = listOf(cipher).toAutofillIndex(excludeInheritedUris = false)
        assertEquals(1, snapshot.passwords.size)
        assertContentEquals("user".encodeToByteArray(), snapshot.passkeys.single().userHandle)
        assertEquals(4, snapshot.skippedPasskeys)
        // Nor are they suggested when a site asks for them.
        val allowed = WebAuthnAllowedCredentialDescriptors.fromCredentialIds(listOf(PasskeyCredentialId.encode(id)))
        val onlyUnsignable = cipher(BitwardenCipher.Login(uris = listOf(uri), fido2Credentials = unsignable))
        val suggested = listOf(onlyUnsignable).toPasskeyIdentities(rpId = "example.test", allowedCredentials = allowed)
        assertTrue(suggested.isEmpty())
    }

    @Test
    fun passkeyPickerRequiresDiscoverabilityAndAUserHandleUnlessCredentialIsExplicitlyAllowed() {
        val id = "59e2144e-f203-48dd-8aa1-65986c24d87d"
        val allowed = WebAuthnAllowedCredentialDescriptors.fromCredentialIds(listOf(PasskeyCredentialId.encode(id)))
        val unrelated = WebAuthnAllowedCredentialDescriptors.fromCredentialIds(listOf(byteArrayOf(1)))
        // Without an allow list, the relying party identifies the account by the user handle.
        for (stored in listOf(passkey(id).copy(discoverable = "false"), passkey(id).copy(userHandle = null))) {
            val ciphers = listOf(cipher(BitwardenCipher.Login(uris = listOf(uri), fido2Credentials = listOf(stored))))
            assertTrue(ciphers.toPasskeyIdentities().isEmpty())
            // An allow list already identifies the account.
            val identity = ciphers.toPasskeyIdentities(rpId = "example.test", allowedCredentials = allowed).single()
            assertEquals(stored.userHandle == null, identity.userHandle.isEmpty())
            assertTrue(ciphers.toPasskeyIdentities(rpId = "other.test", allowedCredentials = allowed).isEmpty())
            assertTrue(ciphers.toPasskeyIdentities(rpId = "example.test", allowedCredentials = unrelated).isEmpty())
        }
    }
}
