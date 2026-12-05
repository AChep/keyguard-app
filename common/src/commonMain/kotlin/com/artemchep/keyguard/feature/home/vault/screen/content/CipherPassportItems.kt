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
 * The passport of [cipher]: its holder, numbers, issuer and dates, in the
 * order Bitwarden shows them. The passport and national ID numbers are
 * concealed as a card number is.
 */
internal fun RememberStateFlowScope.cipherPassportItems(
    context: CipherContentContext,
    cipher: DSecret,
) = flow<VaultViewItem> {
    val display = context.display
    val secrecy = context.secrecy
    val dateFormatter = context.services.dateFormatter
    val passport = cipher.passport ?: return@flow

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
            id = display.id("passport.$key"),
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
        field("givenName", passport.givenName, Res.string.identity_first_name),
        field("surname", passport.surname, Res.string.identity_last_name),
        dateField("dateOfBirth", passport.dateOfBirth, Res.string.date_of_birth),
        field("sex", passport.sex, Res.string.passport_sex),
        field("birthPlace", passport.birthPlace, Res.string.passport_birth_place),
        field("nationality", passport.nationality, Res.string.passport_nationality),
        field(
            key = "passportNumber",
            value = passport.passportNumber,
            title = Res.string.passport_number,
            verify = secrecy.secretVerify(),
            visibility = secrecy.concealedVisibility(),
            copyTitle = Res.string.copy_passport_number,
            copyType = CopyText.Type.PASSPORT_NUMBER,
            shortcut = display.shortcut(KeyShortcut(GlobalShortcutKey.C, isCtrlPressed = true)),
            monospace = true,
        ),
        field("passportType", passport.passportType, Res.string.passport_type),
        field(
            key = "nationalIdentificationNumber",
            value = passport.nationalIdentificationNumber,
            title = Res.string.passport_national_identification_number,
            verify = secrecy.secretVerify(),
            visibility = secrecy.concealedVisibility(),
            monospace = true,
        ),
        field("issuingCountry", passport.issuingCountry, Res.string.issuing_country),
        field("issuingAuthority", passport.issuingAuthority, Res.string.issuing_authority),
        dateField("issueDate", passport.issueDate, Res.string.issue_date),
        dateField("expirationDate", passport.expirationDate, Res.string.expiration_date),
    )
    items.forEach { emit(it) }
}
