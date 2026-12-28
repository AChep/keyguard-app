package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.ui.text.AnnotatedString
import arrow.optics.dsl.notNull
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.effectTap
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.io.toIO
import com.artemchep.keyguard.common.model.DOrganization
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.login
import com.artemchep.keyguard.common.model.password
import com.artemchep.keyguard.common.model.passwordRevisionDate
import com.artemchep.keyguard.common.model.passwordStrength
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.GetTotpCode
import com.artemchep.keyguard.common.util.PROTOCOL_ANDROID_APP
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.feature.favicon.AppIconUrl
import com.artemchep.keyguard.feature.home.vault.component.VaultViewTotpBadge
import com.artemchep.keyguard.feature.home.vault.component.obscureCardNumber
import com.artemchep.keyguard.feature.home.vault.model.DefaultVaultItemPresentation
import com.artemchep.keyguard.feature.home.vault.model.VaultItem2
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.model.VaultItemPresentation
import com.artemchep.keyguard.feature.home.vault.model.short
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.concealedText
import com.artemchep.keyguard.ui.icons.iconImageVector
import com.artemchep.keyguard.ui.icons.presentation
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.flow.StateFlow
import com.artemchep.keyguard.ui.theme.toColor

suspend fun DSecret.toVaultListItem(
    copy: CopyText,
    translator: TranslatorScope,
    getTotpCode: GetTotpCode,
    appIcons: Boolean,
    websiteIcons: Boolean,
    concealFields: Boolean,
    groupId: String? = null,
    organizationsById: Map<String, DOrganization>,
    onClick: (List<FlatItemAction>) -> VaultItem2.Item.Action,
    onClickAttachment: suspend (DSecret.Attachment) -> (() -> Unit)?,
    onClickPasskey: suspend (DSecret.Login.Fido2Credentials) -> (() -> Unit)?,
    onClickPassword: suspend (DSecret.Login) -> (() -> Unit)?,
    actionFactory: VaultItemActionFactory = VaultItemActionFactory { _, _ -> null },
    localStateFlow: StateFlow<VaultItem2.Item.LocalState>? = null,
    localStateSource: VaultItem2.Item.LocalStateSource =
        VaultItem2.Item.LocalStateSource.PerItem(requireNotNull(localStateFlow)),
): VaultItem2.Item {
    val cf = shouldConceal(concealFields)
    val actions = buildVaultItemCopyActions(
        copy = copy,
        getTotpCode = getTotpCode,
        concealFields = cf,
    )

    val presentation = toVaultItemPresentation(
        appIcons = appIcons,
        websiteIcons = websiteIcons,
    )
    return VaultItem2.Item(
        id = id,
        source = this,
        accentLight = accentLight.toColor(),
        accentDark = accentDark.toColor(),
        accountId = accountId,
        groupId = groupId,
        revisionDate = revisionDate,
        createdDate = createdDate,
        feature = when {
            organizationId != null -> {
                val org = organizationsById[organizationId]
                if (org != null) {
                    VaultItem2.Item.Feature.Organization(
                        name = org.name,
                        accentColors = org.accentColor,
                    )
                } else {
                    VaultItem2.Item.Feature.None
                }
            }

            login?.totp?.token != null -> {
                val token = login.totp.token
                VaultItem2.Item.Feature.Totp(token)
            }

            else -> VaultItem2.Item.Feature.None
        },
        copyText = copy,
        token = login?.totp?.token,
        passwords = listOfNotNull(login)
            .mapNotNull {
                val onClick = onClickPassword(it)
                    ?: return@mapNotNull null
                VaultItem2.Item.Password(
                    conceal = cf,
                    source = it,
                    onClick = onClick
                        .takeUnless { reprompt },
                )
            }
            .toImmutableList(),
        passkeys = login?.fido2Credentials.orEmpty()
            .mapNotNull {
                val onClick = onClickPasskey(it)
                    ?: return@mapNotNull null
                VaultItem2.Item.Passkey(
                    source = it,
                    onClick = onClick,
                )
            }
            .toImmutableList(),
        attachments2 = attachments
            .mapNotNull {
                val onClick = onClickAttachment(it)
                    ?: return@mapNotNull null
                VaultItem2.Item.Attachment(
                    source = it,
                    onClick = onClick,
                )
            }
            .toImmutableList(),
        password = DSecret.login.notNull.password.getOrNull(this),
        passwordRevisionDate = DSecret.login.notNull.passwordRevisionDate.getOrNull(this),
        score = DSecret.login.notNull.passwordStrength.getOrNull(this),
        icon = presentation.icon,
        type = type.name,
        folderId = folderId,
        favourite = favorite,
        attachments = attachments.isNotEmpty(),
        title = presentation.title,
        text = if (isKeptCopy) {
            val label = translator.translate(Res.string.native_kept_copy_title)
            listOfNotNull(label, presentation.text?.takeIf { it.isNotBlank() }).joinToString(" · ")
        } else {
            presentation.text
        },
        action = actionFactory.create(this, actions)
            ?: onClick(actions),
        localStateSource = localStateSource,
    )
}

internal fun DSecret.shouldConceal(concealPref: Boolean): Boolean = concealPref || reprompt

fun interface VaultItemActionFactory {
    fun create(
        secret: DSecret,
        copyActions: List<FlatItemAction>,
    ): VaultItem2.Item.Action?
}

internal fun DSecret.buildVaultItemCopyActions(
    copy: CopyText,
    getTotpCode: GetTotpCode,
    concealFields: Boolean,
): List<FlatItemAction> = when (type) {
    DSecret.Type.Login -> listOfNotNull(
        copy.FlatItemAction(
            id = "vaultList.item.copyUsername",
            title = Res.string.copy_username.wrap(),
            value = login?.username,
        ),
        // The list cannot ask to confirm access, so do not
        // offer to copy secrets protected by the re-prompt.
        copy.FlatItemAction(
            id = "vaultList.item.copyPassword",
            title = Res.string.copy_password.wrap(),
            value = login?.password.takeUnless { reprompt },
            hidden = concealFields,
        ),
        login?.totp?.run {
            FlatItemAction(
                id = "vaultList.item.copyOtp",
                icon = Icons.Outlined.ContentCopy,
                title = Res.string.copy_otp_code.wrap(),
                trailing = {
                    Row {
                        VaultViewTotpBadge(
                            totpToken = login.totp.token,
                        )
                    }
                },
                onClick = {
                    getTotpCode(token)
                        .toIO()
                        .effectTap { result ->
                            val code = result.getOrNull()
                                ?: return@effectTap
                            copy.copy(
                                text = code.code,
                                hidden = false,
                                type = CopyText.Type.OTP,
                            )
                        }
                        .attempt()
                        .launchIn(GlobalScope)
                },
            )
        },
    )

    DSecret.Type.Card -> listOfNotNull(
        copy.FlatItemAction(
            id = "vaultList.item.copyCardNumber",
            title = Res.string.copy_card_number.wrap(),
            value = card?.number.takeUnless { reprompt },
            hidden = concealFields,
        ),
        copy.FlatItemAction(
            id = "vaultList.item.copyCvv",
            title = Res.string.copy_cvv_code.wrap(),
            value = card?.code.takeUnless { reprompt },
            hidden = concealFields,
        ),
    )

    DSecret.Type.Identity -> listOfNotNull(
        copy.FlatItemAction(
            id = "vaultList.item.copyPhone",
            title = Res.string.copy_phone_number.wrap(),
            value = identity?.phone,
        ),
        copy.FlatItemAction(
            id = "vaultList.item.copyEmail",
            title = Res.string.copy_email.wrap(),
            value = identity?.email,
        ),
        copy.FlatItemAction(
            id = "vaultList.item.copyPassportNumber",
            title = Res.string.copy_passport_number.wrap(),
            value = identity?.passportNumber,
            hidden = concealFields,
        ),
        copy.FlatItemAction(
            id = "vaultList.item.copyLicenseNumber",
            title = Res.string.copy_license_number.wrap(),
            value = identity?.licenseNumber,
            hidden = concealFields,
        ),
    )

    DSecret.Type.BankAccount -> listOfNotNull(
        copy.FlatItemAction(
            id = "vaultList.item.copyAccountNumber",
            title = Res.string.copy_account_number.wrap(),
            value = bankAccount?.accountNumber.takeUnless { reprompt },
            hidden = concealFields,
        ),
        copy.FlatItemAction(
            id = "vaultList.item.copyRoutingNumber",
            title = Res.string.copy_routing_number.wrap(),
            value = bankAccount?.routingNumber,
        ),
        copy.FlatItemAction(
            id = "vaultList.item.copyIban",
            title = Res.string.copy_iban.wrap(),
            value = bankAccount?.iban.takeUnless { reprompt },
            hidden = concealFields,
        ),
    )

    DSecret.Type.DriversLicense -> listOfNotNull(
        copy.FlatItemAction(
            id = "vaultList.item.copyLicenseNumber",
            title = Res.string.copy_license_number.wrap(),
            value = driversLicense?.licenseNumber.takeUnless { reprompt },
            hidden = concealFields,
        ),
    )

    DSecret.Type.Passport -> listOfNotNull(
        copy.FlatItemAction(
            id = "vaultList.item.copyPassportNumber",
            title = Res.string.copy_passport_number.wrap(),
            value = passport?.passportNumber.takeUnless { reprompt },
            hidden = concealFields,
        ),
    )

    else -> emptyList()
}

fun DSecret.toVaultItemPresentation(
    appIcons: Boolean,
    websiteIcons: Boolean,
): VaultItemPresentation = DefaultVaultItemPresentation(
    source = this,
    icon = toVaultItemIcon(
        appIcons = appIcons,
        websiteIcons = websiteIcons,
    ),
    title = AnnotatedString(name.trim()),
    text = vaultItemText().trim(),
)

private fun DSecret.vaultItemText(): String = when (type) {
    DSecret.Type.Login ->
        login?.username
            ?: login?.fido2Credentials
                ?.firstNotNullOfOrNull { it.userDisplayName }
            ?: ""

    DSecret.Type.Card -> obscureCardNumber(card?.number.orEmpty())
    DSecret.Type.Identity -> identity?.firstName.orEmpty()
    DSecret.Type.SecureNote -> if (reprompt) concealedText() else notes
    DSecret.Type.SshKey -> sshKey?.fingerprint.orEmpty()
    DSecret.Type.BankAccount -> bankAccount?.bankName.orEmpty()
    DSecret.Type.DriversLicense -> driversLicense?.let(::driversLicenseText).orEmpty()
    DSecret.Type.Passport -> passport?.let(::passportText).orEmpty()
    DSecret.Type.GpgKey -> gpgKey?.fingerprint.orEmpty()
    DSecret.Type.Environment,
    DSecret.Type.None,
    -> ""
}

/**
 * The subtitle of a driver's license, as Bitwarden shows it: the first and
 * last name, then the issuing state, such as "Jane Doe, CA".
 */
private fun driversLicenseText(
    driversLicense: DSecret.DriversLicense,
): String = holderAndIssuerText(
    names = listOf(
        driversLicense.firstName,
        driversLicense.lastName,
    ),
    issuer = driversLicense.issuingState,
)

/**
 * The subtitle of a passport: the given name and surname, then the
 * issuing country, such as "Fixture Holder, NL".
 */
private fun passportText(
    passport: DSecret.Passport,
): String = holderAndIssuerText(
    names = listOf(
        passport.givenName,
        passport.surname,
    ),
    issuer = passport.issuingCountry,
)

/**
 * The [names] of the holder of a document joined by a space, then its
 * [issuer]; blank parts are left out.
 */
private fun holderAndIssuerText(
    names: List<String?>,
    issuer: String?,
): String {
    val name = names
        .filterNotNull()
        .map(String::trim)
        .filter(String::isNotEmpty)
        .joinToString(separator = " ")
    val issuerText = issuer
        ?.trim()
        .orEmpty()
    return listOf(name, issuerText)
        .filter(String::isNotEmpty)
        .joinToString(separator = ", ")
}

fun DSecret.toVaultItemIcon(
    appIcons: Boolean,
    websiteIcons: Boolean,
): VaultItemIcon {
    val fallback = fallbackIcon(appIcons, websiteIcons)
    return iconImage?.png?.let { VaultItemIcon.CustomImage(it, fallback) } ?: fallback
}

private fun DSecret.fallbackIcon(appIcons: Boolean, websiteIcons: Boolean): VaultItemIcon = kotlin.run {
    customIcon?.takeUnless { it == KeePassIcon.Key }?.let { icon ->
        return VaultItemIcon.VectorIcon(
            imageVector = icon.presentation().vector(),
            predefined = icon,
        )
    }
    val fallbackIcon = kotlin.run fallbackIcon@{
        card?.creditCardType?.icon?.let {
            return@fallbackIcon VaultItemIcon.ImageIcon(imageRes = it)
        }
        if (name.isNotBlank()) {
            return@fallbackIcon VaultItemIcon.TextIcon.short(name)
        }

        VaultItemIcon.VectorIcon(
            imageVector = type.iconImageVector(),
        )
    }

    val appIcon = if (appIcons) {
        uris
            .firstOrNull { uri -> uri.uri.startsWith(PROTOCOL_ANDROID_APP) }
            ?.let { uri ->
                val packageName = uri.uri.substringAfter(PROTOCOL_ANDROID_APP)
                VaultItemIcon.AppIcon(
                    data = AppIconUrl(packageName),
                    fallback = fallbackIcon,
                )
            }
    } else {
        null
    }
    val websiteIcon = if (websiteIcons) {
        favicon
            ?.let { url ->
                VaultItemIcon.WebsiteIcon(
                    data = url,
                    fallback = appIcon ?: fallbackIcon,
                )
            }
    } else {
        null
    }
    websiteIcon ?: appIcon ?: fallbackIcon
}
