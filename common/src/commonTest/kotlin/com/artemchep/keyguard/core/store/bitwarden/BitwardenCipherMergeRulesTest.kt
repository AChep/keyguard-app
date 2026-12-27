package com.artemchep.keyguard.core.store.bitwarden

import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.service.patch.ModelDiffUtil
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class BitwardenCipherMergeRulesTest {
    @Test
    fun `merge preserves an icon reset alongside remote notes`() {
        val base = loginCipher().copy(customIcon = KeePassIcon.Warning)
        val local = base.copy(customIcon = null, iconImage = EntryImage.None)
        val remote = base.copy(notes = "Updated")

        assertEquals(remote.copy(customIcon = null, iconImage = EntryImage.None), merge(base, local, remote))
    }

    @Test
    fun `a conflicting remote icon wins together with its image`() {
        val base = loginCipher()
        val local = base.copy(customIcon = KeePassIcon.Warning, iconImage = EntryImage.None)
        val remote = base.copy(customIcon = KeePassIcon.World, iconImage = EntryImage("remote"))

        assertEquals(remote, merge(base, local, remote))
    }

    @Test
    fun `merge keeps local password rotation and remote totp setup`() {
        val oldPasswordStrength = passwordStrength(
            password = "mail-password-2023",
            crackTimeSeconds = 1L,
        )
        val localPasswordStrength = passwordStrength(
            password = "mail-password-2024-from-phone",
            crackTimeSeconds = 2L,
        )
        val oldRemote = loginCipher(
            password = "mail-password-2023",
            passwordStrength = oldPasswordStrength,
            passwordRevisionDate = PASSWORD_REVISION_OLD,
        )
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            login = oldRemote.login?.copy(
                password = "mail-password-2024-from-phone",
                passwordStrength = localPasswordStrength,
                passwordRevisionDate = PASSWORD_REVISION_LOCAL,
            ),
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            login = oldRemote.login?.copy(
                totp = TOTP,
            ),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals("mail-password-2024-from-phone", merged.login?.password)
        assertEquals(localPasswordStrength, merged.login?.passwordStrength)
        assertEquals(PASSWORD_REVISION_LOCAL, merged.login?.passwordRevisionDate)
        assertEquals(TOTP, merged.login?.totp)
    }

    @Test
    fun `merge keeps local reprompt enable and remote notes edit`() {
        val oldRemote = loginCipher(
            reprompt = BitwardenCipher.RepromptType.None,
        )
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            reprompt = BitwardenCipher.RepromptType.Password,
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            notes = "Personal mailbox updated on web",
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals(BitwardenCipher.RepromptType.Password, merged.reprompt)
        assertEquals("Personal mailbox updated on web", merged.notes)
    }

    @Test
    fun `merge prefers remote password conflict but keeps local custom field`() {
        val oldPasswordStrength = passwordStrength(
            password = "mail-password-2023",
            crackTimeSeconds = 1L,
        )
        val localPasswordStrength = passwordStrength(
            password = "mail-password-edited-offline",
            crackTimeSeconds = 2L,
        )
        val remotePasswordStrength = passwordStrength(
            password = "mail-password-reset-on-web",
            crackTimeSeconds = 3L,
        )
        val recoveryCode = hiddenField(
            name = "Recovery code",
            value = "paper wallet 42",
        )
        val oldRemote = loginCipher(
            password = "mail-password-2023",
            passwordStrength = oldPasswordStrength,
            passwordRevisionDate = PASSWORD_REVISION_OLD,
        )
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            fields = listOf(recoveryCode),
            login = oldRemote.login?.copy(
                password = "mail-password-edited-offline",
                passwordStrength = localPasswordStrength,
                passwordRevisionDate = PASSWORD_REVISION_LOCAL,
            ),
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            login = oldRemote.login?.copy(
                password = "mail-password-reset-on-web",
                passwordStrength = remotePasswordStrength,
                passwordRevisionDate = PASSWORD_REVISION_REMOTE,
            ),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals("mail-password-reset-on-web", merged.login?.password)
        assertEquals(remotePasswordStrength, merged.login?.passwordStrength)
        assertEquals(PASSWORD_REVISION_REMOTE, merged.login?.passwordRevisionDate)
        assertEquals(listOf(recoveryCode), merged.fields)
    }

    @Test
    fun `merge clears password strength that does not match winning password`() {
        val oldPasswordStrength = passwordStrength(
            password = "mail-password-2023",
            crackTimeSeconds = 1L,
        )
        val oldRemote = loginCipher(
            password = "mail-password-2023",
            passwordStrength = oldPasswordStrength,
            passwordRevisionDate = PASSWORD_REVISION_OLD,
        )
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            login = oldRemote.login?.copy(
                password = "mail-password-2024-from-phone",
                passwordStrength = oldPasswordStrength,
                passwordRevisionDate = PASSWORD_REVISION_LOCAL,
            ),
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            notes = "Personal mailbox updated on web",
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals("mail-password-2024-from-phone", merged.login?.password)
        assertNull(merged.login?.passwordStrength)
    }

    @Test
    fun `merge keeps local password pair when remote only changes password revision date`() {
        val oldRemote = loginCipher(
            password = "mail-password-2023",
            passwordRevisionDate = PASSWORD_REVISION_OLD,
        )
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            login = oldRemote.login?.copy(
                password = "mail-password-2024-from-phone",
                passwordRevisionDate = PASSWORD_REVISION_LOCAL,
            ),
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            login = oldRemote.login?.copy(
                passwordRevisionDate = PASSWORD_REVISION_REMOTE,
            ),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals("mail-password-2024-from-phone", merged.login?.password)
        assertEquals(PASSWORD_REVISION_LOCAL, merged.login?.passwordRevisionDate)
    }

    @Test
    fun `merge keeps remote password pair when local only changes password revision date`() {
        val oldRemote = loginCipher(
            password = "mail-password-2023",
            passwordRevisionDate = PASSWORD_REVISION_OLD,
        )
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            login = oldRemote.login?.copy(
                passwordRevisionDate = PASSWORD_REVISION_LOCAL,
            ),
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            login = oldRemote.login?.copy(
                password = "mail-password-reset-on-web",
            ),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals("mail-password-reset-on-web", merged.login?.password)
        assertEquals(PASSWORD_REVISION_OLD, merged.login?.passwordRevisionDate)
    }

    @Test
    fun `merge uses newest revision when both devices set same password`() {
        val oldRemote = loginCipher(
            password = "mail-password-2023",
            passwordRevisionDate = PASSWORD_REVISION_OLD,
        )
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            login = oldRemote.login?.copy(
                password = "mail-password-2024",
                passwordRevisionDate = PASSWORD_REVISION_LOCAL_NEWEST,
            ),
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            login = oldRemote.login?.copy(
                password = "mail-password-2024",
                passwordRevisionDate = PASSWORD_REVISION_REMOTE,
            ),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals("mail-password-2024", merged.login?.password)
        assertEquals(PASSWORD_REVISION_LOCAL_NEWEST, merged.login?.passwordRevisionDate)
    }

    @Test
    fun `merge combines custom fields added on different devices`() {
        val supportPin = hiddenField(
            name = "Support PIN",
            value = "3471",
        )
        val recoveryEmail = textField(
            name = "Recovery email",
            value = "alice.recovery@example.com",
        )
        val newsletterOptIn = booleanField(
            name = "Newsletter opt-in",
            value = "true",
        )
        val oldRemote = loginCipher(
            fields = listOf(supportPin),
        )
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            fields = listOf(
                supportPin,
                recoveryEmail,
            ),
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            fields = listOf(
                supportPin,
                newsletterOptIn,
            ),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals(
            listOf(
                supportPin,
                recoveryEmail,
                newsletterOptIn,
            ),
            merged.fields,
        )
    }

    @Test
    fun `merge combines passkeys created on different devices`() {
        val phonePasskey = passkey(
            credentialId = "phone-credential",
            rpId = "github.com",
            rpName = "GitHub",
            userName = "alice",
            creationDate = PASSKEY_CREATED_LOCAL,
        )
        val browserPasskey = passkey(
            credentialId = "browser-credential",
            rpId = "github.com",
            rpName = "GitHub",
            userName = "alice@example.com",
            creationDate = PASSKEY_CREATED_REMOTE,
        )
        val oldRemote = loginCipher()
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            login = oldRemote.login?.copy(
                fido2Credentials = listOf(phonePasskey),
            ),
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            login = oldRemote.login?.copy(
                fido2Credentials = listOf(browserPasskey),
            ),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals(
            listOf(
                phonePasskey,
                browserPasskey,
            ),
            merged.login?.fido2Credentials,
        )
    }

    @Test
    fun `merge unions signatures for same android uri`() {
        val baseUri = BitwardenCipher.Login.Uri(
            uri = "androidapp://com.example.app",
            match = BitwardenCipher.Login.Uri.MatchType.Exact,
        )
        val oldRemote = loginCipher(
            uris = listOf(baseUri),
        )
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            login = oldRemote.login?.copy(
                uris = listOf(
                    baseUri.copy(
                        signatures = listOf(
                            BitwardenCipher.Login.Uri.Signature(FINGERPRINT_A),
                        ),
                    ),
                ),
            ),
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            login = oldRemote.login?.copy(
                uris = listOf(
                    baseUri.copy(
                        signatures = listOf(
                            BitwardenCipher.Login.Uri.Signature(FINGERPRINT_B),
                        ),
                    ),
                ),
            ),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals(
            listOf(
                FINGERPRINT_A,
                FINGERPRINT_B,
            ),
            merged.login?.uris?.single()?.signatures?.map { it.certFingerprintSha256 },
        )
    }

    @Test
    fun `merge keeps local password removal and remote totp setup`() {
        val oldRemote = loginCipher(
            password = "mail-password-2023",
            passwordRevisionDate = PASSWORD_REVISION_OLD,
        )
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            login = oldRemote.login?.copy(
                password = null,
                passwordRevisionDate = null,
            ),
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            login = oldRemote.login?.copy(
                totp = TOTP,
            ),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals(null, merged.login?.password)
        assertEquals(null, merged.login?.passwordRevisionDate)
        assertEquals(TOTP, merged.login?.totp)
    }

    @Test
    fun `merge keeps remote totp removal and local password rotation`() {
        val oldRemote = loginCipher(
            password = "mail-password-2023",
            passwordRevisionDate = PASSWORD_REVISION_OLD,
            totp = TOTP,
        )
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            login = oldRemote.login?.copy(
                password = "mail-password-2024-from-phone",
                passwordRevisionDate = PASSWORD_REVISION_LOCAL,
            ),
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            login = oldRemote.login?.copy(
                totp = null,
            ),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals("mail-password-2024-from-phone", merged.login?.password)
        assertEquals(PASSWORD_REVISION_LOCAL, merged.login?.passwordRevisionDate)
        assertEquals(null, merged.login?.totp)
    }

    @Test
    fun `merge applies local custom field removal and remote custom field addition`() {
        val supportPin = hiddenField(
            name = "Support PIN",
            value = "3471",
        )
        val recoveryCode = hiddenField(
            name = "Recovery code",
            value = "paper wallet 42",
        )
        val recoveryEmail = textField(
            name = "Recovery email",
            value = "alice.recovery@example.com",
        )
        val oldRemote = loginCipher(
            fields = listOf(
                supportPin,
                recoveryCode,
            ),
        )
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            fields = listOf(supportPin),
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            fields = listOf(
                supportPin,
                recoveryCode,
                recoveryEmail,
            ),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals(
            listOf(
                supportPin,
                recoveryEmail,
            ),
            merged.fields,
        )
    }

    @Test
    fun `merge applies remote passkey removal and local passkey addition`() {
        val oldLaptopPasskey = passkey(
            credentialId = "old-laptop-credential",
            rpId = "github.com",
            rpName = "GitHub",
            userName = "alice",
            creationDate = PASSKEY_CREATED_OLD,
        )
        val phonePasskey = passkey(
            credentialId = "phone-credential",
            rpId = "github.com",
            rpName = "GitHub",
            userName = "alice",
            creationDate = PASSKEY_CREATED_LOCAL,
        )
        val oldRemote = loginCipher(
            fido2Credentials = listOf(oldLaptopPasskey),
        )
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            login = oldRemote.login?.copy(
                fido2Credentials = listOf(
                    oldLaptopPasskey,
                    phonePasskey,
                ),
            ),
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            login = oldRemote.login?.copy(
                fido2Credentials = emptyList(),
            ),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals(
            listOf(phonePasskey),
            merged.login?.fido2Credentials,
        )
    }

    @Test
    fun `merge preserves both custom field edits when same field changes differently`() {
        val oldRecoveryCode = hiddenField(
            name = "Recovery code",
            value = "paper wallet 42",
        )
        val localRecoveryCode = hiddenField(
            name = "Recovery code",
            value = "phone backup 84",
        )
        val remoteRecoveryCode = hiddenField(
            name = "Recovery code",
            value = "web backup 126",
        )
        val oldRemote = loginCipher(
            fields = listOf(oldRecoveryCode),
        )
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            fields = listOf(localRecoveryCode),
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            fields = listOf(remoteRecoveryCode),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals(
            listOf(
                localRecoveryCode,
                remoteRecoveryCode,
            ),
            merged.fields,
        )
    }

    @Test
    fun `merge preserves both passkey edits when same passkey changes differently`() {
        val oldPasskey = passkey(
            credentialId = "shared-credential",
            rpId = "github.com",
            rpName = "GitHub",
            userName = "alice",
            creationDate = PASSKEY_CREATED_OLD,
        )
        val localPasskey = oldPasskey.copy(
            counter = "1",
        )
        val remotePasskey = oldPasskey.copy(
            userDisplayName = "Alice Web",
        )
        val oldRemote = loginCipher(
            fido2Credentials = listOf(oldPasskey),
        )
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            login = oldRemote.login?.copy(
                fido2Credentials = listOf(localPasskey),
            ),
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            login = oldRemote.login?.copy(
                fido2Credentials = listOf(remotePasskey),
            ),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals(
            listOf(
                localPasskey,
                remotePasskey,
            ),
            merged.login?.fido2Credentials,
        )
    }

    @Test
    fun `merge keeps local favorite and remote bank account edit`() {
        val oldRemote = bankAccountCipher()
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            favorite = true,
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            bankAccount = oldRemote.bankAccount?.copy(
                accountNumber = "0009876543",
                bankContactPhone = "555-0199",
            ),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals(true, merged.favorite)
        assertEquals(BitwardenCipher.Type.BankAccount, merged.type)
        assertEquals(
            oldRemote.bankAccount?.copy(
                accountNumber = "0009876543",
                bankContactPhone = "555-0199",
            ),
            merged.bankAccount,
        )
    }

    @Test
    fun `merge combines bank account edits of different members`() {
        val oldRemote = bankAccountCipher()
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            bankAccount = oldRemote.bankAccount?.copy(pin = "9999"),
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            bankAccount = oldRemote.bankAccount?.copy(iban = null),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals(
            oldRemote.bankAccount?.copy(
                pin = "9999",
                iban = null,
            ),
            merged.bankAccount,
        )
        assertMergeKeepsLocalMembers(
            oldRemote = oldRemote,
            currentLocal = oldRemote.copy(
                bankAccount = withEveryMember(BitwardenCipher.BankAccount.serializer()),
            ),
        )
    }

    @Test
    fun `merge keeps local favorite and remote driver's license edit`() {
        val oldRemote = driversLicenseCipher()
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            favorite = true,
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            driversLicense = oldRemote.driversLicense?.copy(
                expirationDate = "2032-01-01",
                licenseClass = "C",
            ),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals(true, merged.favorite)
        assertEquals(BitwardenCipher.Type.DriversLicense, merged.type)
        assertEquals(
            oldRemote.driversLicense?.copy(
                expirationDate = "2032-01-01",
                licenseClass = "C",
            ),
            merged.driversLicense,
        )
    }

    @Test
    fun `merge combines driver's license edits of different members`() {
        val oldRemote = driversLicenseCipher()
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            driversLicense = oldRemote.driversLicense?.copy(licenseNumber = "D0054321"),
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            driversLicense = oldRemote.driversLicense?.copy(middleName = null),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals(
            oldRemote.driversLicense?.copy(
                licenseNumber = "D0054321",
                middleName = null,
            ),
            merged.driversLicense,
        )
        assertMergeKeepsLocalMembers(
            oldRemote = oldRemote,
            currentLocal = oldRemote.copy(
                driversLicense = withEveryMember(BitwardenCipher.DriversLicense.serializer()),
            ),
        )
    }

    @Test
    fun `merge keeps local favorite and remote passport edit`() {
        val oldRemote = passportCipher()
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            favorite = true,
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            passport = oldRemote.passport?.copy(
                expirationDate = "2033-01-01",
                passportType = "D",
            ),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals(true, merged.favorite)
        assertEquals(BitwardenCipher.Type.Passport, merged.type)
        assertEquals(
            oldRemote.passport?.copy(
                expirationDate = "2033-01-01",
                passportType = "D",
            ),
            merged.passport,
        )
    }

    @Test
    fun `merge combines passport edits of different members`() {
        val oldRemote = passportCipher()
        val currentLocal = oldRemote.copy(
            revisionDate = LOCAL_REVISION,
            passport = oldRemote.passport?.copy(passportNumber = "P0246813"),
        )
        val currentRemote = oldRemote.copy(
            revisionDate = REMOTE_REVISION,
            passport = oldRemote.passport?.copy(birthPlace = null),
        )

        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = currentRemote,
        )

        assertEquals(
            oldRemote.passport?.copy(
                passportNumber = "P0246813",
                birthPlace = null,
            ),
            merged.passport,
        )
        assertMergeKeepsLocalMembers(
            oldRemote = oldRemote,
            currentLocal = oldRemote.copy(
                passport = withEveryMember(BitwardenCipher.Passport.serializer()),
            ),
        )
    }

    @Test
    fun `merge keeps local edits of every card and identity member`() {
        val card = loginCipher().copy(
            type = BitwardenCipher.Type.Card,
            login = null,
            card = BitwardenCipher.Card(number = "4111111111111111"),
        )
        assertMergeKeepsLocalMembers(
            oldRemote = card,
            currentLocal = card.copy(card = withEveryMember(BitwardenCipher.Card.serializer())),
        )
        val identity = loginCipher().copy(
            type = BitwardenCipher.Type.Identity,
            login = null,
            identity = BitwardenCipher.Identity(firstName = "Alice"),
        )
        assertMergeKeepsLocalMembers(
            oldRemote = identity,
            currentLocal = identity.copy(identity = withEveryMember(BitwardenCipher.Identity.serializer())),
        )
    }

    /** A member without a merge rule goes back to its remote value. */
    private fun assertMergeKeepsLocalMembers(
        oldRemote: BitwardenCipher,
        currentLocal: BitwardenCipher,
    ) {
        val merged = merge(
            oldRemote = oldRemote,
            currentLocal = currentLocal,
            currentRemote = oldRemote.copy(notes = "Updated"),
        )

        assertEquals(currentLocal.copy(notes = "Updated"), merged)
    }

    /** Sets every member of a type that has text members only, also one that is added later. */
    @OptIn(ExperimentalSerializationApi::class)
    private fun <T> withEveryMember(serializer: KSerializer<T>): T = Json.decodeFromJsonElement(
        serializer,
        JsonObject(serializer.descriptor.elementNames.associateWith { JsonPrimitive("local $it") }),
    )

    private fun merge(
        oldRemote: BitwardenCipher,
        currentLocal: BitwardenCipher,
        currentRemote: BitwardenCipher,
    ): BitwardenCipher = with(ModelDiffUtil()) {
        BitwardenCipher
            .getMergeRules()
            .merge(
                base = oldRemote,
                a = currentLocal,
                b = currentRemote,
            ) as BitwardenCipher
    }

    private fun loginCipher(
        password: String? = "mail-password-2023",
        passwordStrength: BitwardenCipher.Login.PasswordStrength? = null,
        passwordRevisionDate: Instant? = PASSWORD_REVISION_OLD,
        totp: String? = null,
        fields: List<BitwardenCipher.Field> = emptyList(),
        fido2Credentials: List<BitwardenCipher.Login.Fido2Credentials> = emptyList(),
        reprompt: BitwardenCipher.RepromptType = BitwardenCipher.RepromptType.Password,
        uris: List<BitwardenCipher.Login.Uri> = listOf(
            BitwardenCipher.Login.Uri(
                uri = "https://mail.proton.me",
                match = BitwardenCipher.Login.Uri.MatchType.Host,
            ),
        ),
    ) = BitwardenCipher(
        accountId = "account-1",
        cipherId = "cipher-1",
        revisionDate = BASE_REVISION,
        createdDate = CREATED_AT,
        service = BitwardenService(
            remote = BitwardenService.Remote(
                id = "remote-cipher-1",
                revisionDate = BASE_REVISION,
                deletedDate = null,
            ),
        ),
        keyBase64 = "cipher-key",
        name = "Proton Mail",
        notes = "Personal mailbox",
        favorite = false,
        fields = fields,
        reprompt = reprompt,
        type = BitwardenCipher.Type.Login,
        login = BitwardenCipher.Login(
            username = "alice@example.com",
            password = password,
            passwordStrength = passwordStrength,
            passwordRevisionDate = passwordRevisionDate,
            uris = uris,
            fido2Credentials = fido2Credentials,
            totp = totp,
        ),
    )

    private fun bankAccountCipher() = loginCipher().copy(
        name = "Checking",
        type = BitwardenCipher.Type.BankAccount,
        login = null,
        bankAccount = BitwardenCipher.BankAccount(
            bankName = "Fixture Savings Bank",
            nameOnAccount = "Alice",
            accountType = "checking",
            accountNumber = "0001234567",
            routingNumber = "110000000",
            branchNumber = "0007",
            pin = "0042",
            swiftCode = "FIXTGB2LXXX",
            iban = "GB82WEST12345698765432",
            bankContactPhone = "+1 555 0199",
        ),
    )

    private fun driversLicenseCipher() = loginCipher().copy(
        name = "License",
        type = BitwardenCipher.Type.DriversLicense,
        login = null,
        driversLicense = BitwardenCipher.DriversLicense(
            firstName = "Fixture",
            middleName = "Middle",
            lastName = "Holder",
            dateOfBirth = "1990-02-03",
            licenseNumber = "D0012345",
            issuingCountry = "NL",
            issuingState = "Noord-Holland",
            issueDate = "2021-04-05",
            expirationDate = "2031-04-05",
            issuingAuthority = "Fixture Licensing Office",
            licenseClass = "B",
        ),
    )

    private fun passportCipher() = loginCipher().copy(
        name = "Passport",
        type = BitwardenCipher.Type.Passport,
        login = null,
        passport = BitwardenCipher.Passport(
            surname = "Holder",
            givenName = "Fixture",
            dateOfBirth = "1988-07-09",
            sex = "X",
            birthPlace = "Fixture City",
            nationality = "Dutch",
            issuingCountry = "NL",
            passportNumber = "0F1234567",
            passportType = "P",
            nationalIdentificationNumber = "000123456",
            issuingAuthority = "Fixture Passport Office",
            issueDate = "2022-06-07",
            expirationDate = "2032-06-07",
        ),
    )

    private fun passwordStrength(
        password: String,
        crackTimeSeconds: Long,
    ) = BitwardenCipher.Login.PasswordStrength(
        password = password,
        crackTimeSeconds = crackTimeSeconds,
        version = 1L,
    )

    private fun textField(
        name: String,
        value: String,
    ) = BitwardenCipher.Field(
        name = name,
        value = value,
        type = BitwardenCipher.Field.Type.Text,
    )

    private fun hiddenField(
        name: String,
        value: String,
    ) = BitwardenCipher.Field(
        name = name,
        value = value,
        type = BitwardenCipher.Field.Type.Hidden,
    )

    private fun booleanField(
        name: String,
        value: String,
    ) = BitwardenCipher.Field(
        name = name,
        value = value,
        type = BitwardenCipher.Field.Type.Boolean,
    )

    private fun passkey(
        credentialId: String,
        rpId: String,
        rpName: String,
        userName: String,
        creationDate: Instant,
    ) = BitwardenCipher.Login.Fido2Credentials(
        credentialId = credentialId,
        keyType = "public-key",
        keyAlgorithm = "ECDSA",
        keyCurve = "P-256",
        keyValue = "$credentialId-public-key",
        rpId = rpId,
        rpName = rpName,
        counter = "0",
        userHandle = "$credentialId-user-handle",
        userName = userName,
        userDisplayName = "Alice",
        discoverable = "true",
        creationDate = creationDate,
    )

    private companion object {
        val CREATED_AT = Instant.parse("2024-01-01T08:00:00Z")
        val BASE_REVISION = Instant.parse("2024-01-10T08:00:00Z")
        val LOCAL_REVISION = Instant.parse("2024-01-11T09:15:00Z")
        val REMOTE_REVISION = Instant.parse("2024-01-11T10:20:00Z")
        val PASSWORD_REVISION_OLD = Instant.parse("2024-01-10T08:00:00Z")
        val PASSWORD_REVISION_LOCAL = Instant.parse("2024-01-11T09:10:00Z")
        val PASSWORD_REVISION_LOCAL_NEWEST = Instant.parse("2024-01-11T11:00:00Z")
        val PASSWORD_REVISION_REMOTE = Instant.parse("2024-01-11T10:00:00Z")
        val PASSKEY_CREATED_OLD = Instant.parse("2024-01-10T08:30:00Z")
        val PASSKEY_CREATED_LOCAL = Instant.parse("2024-01-11T09:30:00Z")
        val PASSKEY_CREATED_REMOTE = Instant.parse("2024-01-11T10:30:00Z")

        const val TOTP = "JBSWY3DPEHPK3PXP"
        const val FINGERPRINT_A =
            "00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF"
        const val FINGERPRINT_B =
            "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99"
    }

}
