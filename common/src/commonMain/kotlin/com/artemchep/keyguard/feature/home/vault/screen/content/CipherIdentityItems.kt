package com.artemchep.keyguard.feature.home.vault.screen.content

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Directions
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Textsms
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.placeholder.create
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.flow.flow

/** The identity of [cipher]: its personal details and address. */
internal fun RememberStateFlowScope.cipherIdentityItems(
    context: CipherContentContext,
    cipher: DSecret,
) = flow<VaultViewItem> {
    val services = context.services
    val display = context.display
    val secrecy = context.secrecy
    val cipherIdentity = cipher.identity ?: return@flow
    val identityItem = kotlin.run {
        val actions = mutableListOf<FlatItemAction>()
        if (cipherIdentity.phone != null) {
            actions += FlatItemAction(
                id = display.id("cipher.identity.callPhone"),
                icon = Icons.Outlined.Call,
                title = Res.string.vault_view_call_phone_action.wrap(),
                onClick = {
                    val intent = NavigationIntent.NavigateToPhone(
                        phoneNumber = cipherIdentity.phone,
                    )
                    navigate(intent)
                },
            )
            actions += FlatItemAction(
                id = display.id("cipher.identity.textPhone"),
                icon = Icons.Outlined.Textsms,
                title = Res.string.vault_view_text_phone_action.wrap(),
                onClick = {
                    val intent = NavigationIntent.NavigateToSms(
                        phoneNumber = cipherIdentity.phone,
                    )
                    navigate(intent)
                },
            )
        }
        if (cipherIdentity.email != null) {
            actions += FlatItemAction(
                id = display.id("cipher.identity.email"),
                icon = Icons.Outlined.Email,
                title = Res.string.vault_view_email_action.wrap(),
                onClick = {
                    val intent = NavigationIntent.NavigateToEmail(
                        email = cipherIdentity.email,
                    )
                    navigate(intent)
                },
            )
        }
        if (
            cipherIdentity.address1 != null ||
            cipherIdentity.address2 != null ||
            cipherIdentity.address3 != null ||
            cipherIdentity.city != null ||
            cipherIdentity.state != null ||
            cipherIdentity.postalCode != null ||
            cipherIdentity.country != null
        ) {
            actions += FlatItemAction(
                id = display.id("cipher.identity.navigate"),
                icon = Icons.Outlined.Directions,
                title = Res.string.vault_view_navigate_action.wrap(),
                onClick = {
                    val intent = NavigationIntent.NavigateToMaps(
                        address1 = cipherIdentity.address1,
                        address2 = cipherIdentity.address2,
                        address3 = cipherIdentity.address3,
                        city = cipherIdentity.city,
                        state = cipherIdentity.state,
                        postalCode = cipherIdentity.postalCode,
                        country = cipherIdentity.country,
                    )
                    navigate(intent)
                },
            )
        }

        VaultViewItem.Identity(
            id = display.id("identity"),
            data = cipherIdentity,
            actions = actions,
        )
    }
    emit(identityItem)

    suspend fun yieldContactField(
        key: String,
        value: String?,
        title: String? = null,
        username: Boolean = false,
    ) {
        if (value == null) {
            return
        }

        val contactFieldItem = create(
            copy = context.copy,
            cryptoGenerator = services.cryptoGenerator,
            cipherLocalId = cipher.id,
            id = display.id("identity.contact.$key"),
            accountId = context.account.id,
            title = title,
            value = value,
            monospace = false,
            elevated = true,
            username = username,
        )
        emit(contactFieldItem)
    }

    if (
        cipherIdentity.phone != null ||
        cipherIdentity.email != null ||
        cipherIdentity.username != null
    ) {
        val contactHeaderItem = VaultViewItem.Section(
            id = display.id("identity.contact.header"),
            text = translate(Res.string.contact_info),
        )
        emit(contactHeaderItem)
    }

    yieldContactField("phone", cipherIdentity.phone, translate(Res.string.phone_number))
    yieldContactField("email", cipherIdentity.email, translate(Res.string.email))
    yieldContactField(
        "username",
        value = cipherIdentity.username,
        title = translate(Res.string.username),
        username = true,
    )

    suspend fun yieldMiscField(
        key: String,
        value: String?,
        title: String? = null,
        conceal: Boolean = false,
    ) {
        if (value == null) {
            return
        }

        val miscFieldItem = create(
            copy = context.copy,
            cryptoGenerator = services.cryptoGenerator,
            cipherLocalId = cipher.id,
            id = display.id("identity.misc.$key"),
            accountId = context.account.id,
            title = title,
            value = value,
            visibility = secrecy.concealedVisibility(
                concealed = conceal,
            ),
            monospace = false,
            elevated = false,
        )
        emit(miscFieldItem)
    }

    if (
        cipherIdentity.company != null ||
        cipherIdentity.ssn != null ||
        cipherIdentity.passportNumber != null ||
        cipherIdentity.licenseNumber != null
    ) {
        val miscHeaderItem = VaultViewItem.Section(
            id = display.id("identity.misc.header"),
            text = translate(Res.string.misc),
        )
        emit(miscHeaderItem)
    }

    yieldMiscField("company", cipherIdentity.company, translate(Res.string.company))
    yieldMiscField(
        "ssn",
        cipherIdentity.ssn,
        title = translate(Res.string.ssn),
        conceal = secrecy.concealFields,
    )
    yieldMiscField(
        "passportNumber",
        cipherIdentity.passportNumber,
        title = translate(Res.string.passport_number),
        conceal = secrecy.concealFields,
    )
    yieldMiscField(
        "licenseNumber",
        cipherIdentity.licenseNumber,
        title = translate(Res.string.license_number),
        conceal = secrecy.concealFields,
    )

    suspend fun yieldAddressField(
        key: String,
        value: String?,
        title: String? = null,
    ) {
        if (value == null) {
            return
        }

        val addressFieldModel = create(
            copy = context.copy,
            cryptoGenerator = services.cryptoGenerator,
            cipherLocalId = cipher.id,
            id = display.id("identity.address.$key"),
            accountId = context.account.id,
            title = title,
            value = value,
            monospace = false,
            elevated = false,
        )
        emit(addressFieldModel)
    }

    if (
        cipherIdentity.address1 != null ||
        cipherIdentity.address2 != null ||
        cipherIdentity.address3 != null ||
        cipherIdentity.city != null ||
        cipherIdentity.state != null ||
        cipherIdentity.postalCode != null ||
        cipherIdentity.country != null
    ) {
        val addressSectionModel = VaultViewItem.Section(
            id = display.id("identity.address.header"),
            text = translate(Res.string.address),
        )
        emit(addressSectionModel)
    }

    yieldAddressField("address1", cipherIdentity.address1)
    yieldAddressField("address2", cipherIdentity.address2)
    yieldAddressField("address3", cipherIdentity.address3)
    yieldAddressField("city", cipherIdentity.city, translate(Res.string.city))
    yieldAddressField("state", cipherIdentity.state, translate(Res.string.state))
    yieldAddressField(
        "postalCode",
        cipherIdentity.postalCode,
        translate(Res.string.postal_code),
    )
    yieldAddressField("country", cipherIdentity.country, translate(Res.string.country))
}
