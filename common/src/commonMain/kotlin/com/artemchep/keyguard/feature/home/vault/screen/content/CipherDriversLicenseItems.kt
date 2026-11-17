package com.artemchep.keyguard.feature.home.vault.screen.content

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.formatDateOrRaw
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import kotlinx.coroutines.flow.flow
import org.jetbrains.compose.resources.StringResource

/**
 * The driver's license of [cipher]: its holder, number, issuer and dates,
 * in the order Bitwarden shows them. The license number is concealed as a
 * card number is.
 */
internal fun RememberStateFlowScope.cipherDriversLicenseItems(
    context: CipherContentContext,
    cipher: DSecret,
) = flow<VaultViewItem> {
    val display = context.display
    val secrecy = context.secrecy
    val dateFormatter = context.services.dateFormatter
    val driversLicense = cipher.driversLicense ?: return@flow

    suspend fun field(
        key: String,
        value: String?,
        title: StringResource,
        verify: ((() -> Unit) -> Unit)? = null,
        visibility: Visibility = Visibility(),
        copyTitle: StringResource = Res.string.copy,
        copyType: CopyText.Type = CopyText.Type.VALUE,
        shortcut: KeyShortcut? = null,
        monospace: Boolean = false,
    ) = value?.takeIf { it.isNotEmpty() }?.let {
        create(
            copy = context.copy,
            cryptoGenerator = context.services.cryptoGenerator,
            cipherLocalId = cipher.id,
            id = display.id("driversLicense.$key"),
            accountId = context.account.id,
            title = translate(title),
            value = it,
            shortcut = shortcut,
            verify = verify,
            visibility = visibility,
            copyTitle = copyTitle.wrap(),
            copyType = copyType,
            monospace = monospace,
            elevated = true,
        )
    }

    suspend fun dateField(
        key: String,
        value: String?,
        title: StringResource,
    ) = field(
        key = key,
        value = value?.let(dateFormatter::formatDateOrRaw),
        title = title,
    )

    val items = listOfNotNull(
        field("firstName", driversLicense.firstName, Res.string.identity_first_name),
        field("middleName", driversLicense.middleName, Res.string.identity_middle_name),
        field("lastName", driversLicense.lastName, Res.string.identity_last_name),
        field(
            key = "licenseNumber",
            value = driversLicense.licenseNumber,
            title = Res.string.license_number,
            verify = secrecy.secretVerify(),
            visibility = secrecy.concealedVisibility(),
            copyTitle = Res.string.copy_license_number,
            copyType = CopyText.Type.LICENSE_NUMBER,
            shortcut = display.shortcut(KeyShortcut(GlobalShortcutKey.C, isCtrlPressed = true)),
            monospace = true,
        ),
        dateField("dateOfBirth", driversLicense.dateOfBirth, Res.string.drivers_license_date_of_birth),
        field("issuingCountry", driversLicense.issuingCountry, Res.string.drivers_license_issuing_country),
        field("issuingState", driversLicense.issuingState, Res.string.drivers_license_issuing_state),
        field("issuingAuthority", driversLicense.issuingAuthority, Res.string.drivers_license_issuing_authority),
        dateField("issueDate", driversLicense.issueDate, Res.string.drivers_license_issue_date),
        dateField("expirationDate", driversLicense.expirationDate, Res.string.expiration_date),
        field("licenseClass", driversLicense.licenseClass, Res.string.drivers_license_class),
    )
    items.forEach { emit(it) }
}
