package com.artemchep.keyguard.feature.home.vault.add

import app.keemobile.kotpass.constants.BasicField
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.provider.bitwarden.codec.transport.BitwardenTransportFields
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec.KeePassCardCodec
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec.KeePassFieldKey
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.toPersistentList

// Some providers read metadata out of named fields, even when the corresponding
// property wasn't shared. For example, KeePass reads a hidden "Notes" as ordinary notes.
internal fun ReceivedVaultItem.prepareFields(
    edited: PersistentList<DSecret.Field>,
    accountType: AccountType,
): PersistentList<DSecret.Field> {
    if (edited.isEmpty()) return edited
    // The provider reads the final labels, including any names changed during review.
    return edited.map { field ->
        val name = field.name
        val safeName = if (name != null && field.reservedName(name, accountType, type)) "# $name" else name
        // KeePass decodes unprotected linked-field literals even under ordinary labels.
        val hide = accountType == AccountType.KEEPASS && field.type == DSecret.Field.Type.Text &&
            field.value?.startsWith("linkedId|") == true
        field.copy(name = safeName, type = if (hide) DSecret.Field.Type.Hidden else field.type)
    }.toPersistentList()
}

// Legacy GPG metadata is read directly from fields on every provider, including native accounts.
private fun DSecret.Field.reservedName(
    name: String,
    provider: AccountType,
    itemType: DSecret.Type,
) = name.startsWith("keyguard.") || when (provider) {
    AccountType.BITWARDEN ->
        name == "Custom Icon Name" ||
            (name == BitwardenTransportFields.TAG_FIELD_NAME && type == DSecret.Field.Type.Text)

    AccountType.KEEPASS ->
        name in BasicField.keys || name in keePassMetadata || keePassPrefixes.any(name::startsWith) ||
            (itemType == DSecret.Type.Card && KeePassCardCodec.isCardFieldName(name))

    AccountType.NATIVE -> false
}

private val keePassMetadata = setOf(
    KeePassFieldKey.ARCHIVED_DATE,
    KeePassFieldKey.SOFT_DELETED_DATE,
    KeePassFieldKey.AUTH_REPROMPT,
    KeePassFieldKey.PASSWORD_REVISION_DATE,
    KeePassFieldKey.GPG_PRIVATE_KEY_ARMORED,
    KeePassFieldKey.GPG_PUBLIC_KEY_ARMORED,
    KeePassFieldKey.GPG_FINGERPRINT,
    KeePassFieldKey.ENVIRONMENT_JSON,
    "otp",
    "OTPAuth",
    "TOTP Seed",
    "TOTP Settings",
)

private val keePassPrefixes = listOf(
    "Keyguard: ", "KP2A_URL", "URL_", "URL ", "URL-", "AndroidApp",
    "KPEX_PASSKEY_", "KPXC_PASSKEY_", "FIDO2 Credentials Blob #", "TimeOtp-", "HmacOtp-",
    "card_", "identity_", "bankAccount_", "driversLicense_", "passport_",
)
