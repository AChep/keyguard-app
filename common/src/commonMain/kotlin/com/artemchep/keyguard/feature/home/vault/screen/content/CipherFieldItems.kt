package com.artemchep.keyguard.feature.home.vault.screen.content

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.CipherFieldSwitchToggleRequest
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.canEdit
import com.artemchep.keyguard.common.service.placeholder.create
import com.artemchep.keyguard.common.service.sshagent.bookmarks.SshBookmark
import com.artemchep.keyguard.common.service.sshagent.bookmarks.displayHostRange
import com.artemchep.keyguard.common.service.sshagent.bookmarks.parseSshBookmark
import com.artemchep.keyguard.common.service.sshagent.bookmarks.toDisplayString
import com.artemchep.keyguard.common.service.sshagent.bookmarks.toSshCommand
import com.artemchep.keyguard.common.usecase.CipherFieldSwitchToggle
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.SwitchExpressive
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.text.annotate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import org.jetbrains.compose.resources.StringResource

/** The SSH bookmarks of the SSH key of [cipher]. */
internal fun RememberStateFlowScope.cipherSshBookmarkItems(
    context: CipherContentContext,
    cipher: DSecret,
    connectableUrls: Set<String>,
) = flow<VaultViewItem> {
    val display = context.display
    val bookmarks = cipher.sshKey?.bookmarks.orEmpty()
    if (bookmarks.isEmpty()) {
        return@flow
    }
    val section = createSection(
        id = display.id("ssh.bookmark"),
        count = bookmarks.size,
        one = Res.string.ssh_bookmark,
        many = Res.string.ssh_bookmarks,
    )
    emit(section)
    // items
    bookmarks.forEachIndexed { index, bookmark ->
        val item = createSshBookmarkItem(
            id = display.id("ssh.bookmark.$index"),
            value = bookmark.url,
            disabledContentColor = display.disabledContentColor,
            connectableUrls = connectableUrls,
            copy = context.copy,
        )
        emit(item)
    }
}

/** The custom fields of [cipher]. */
internal fun RememberStateFlowScope.cipherCustomFieldItems(
    context: CipherContentContext,
    cipher: DSecret,
) = flow<VaultViewItem> {
    val customFields = cipher.fields
    if (customFields.isEmpty()) {
        return@flow
    }
    val section = createSection(
        id = context.display.id("custom"),
        count = customFields.size,
        one = Res.string.custom_field,
        many = Res.string.custom_fields,
    )
    emit(section)
    // items
    val keys = customFields.detailElementKeys { it.elementId }
    customFields.forEachIndexed { index, field ->
        val item = createCustomFieldItem(
            context = context,
            cipher = cipher,
            index = index,
            id = context.display.id("custom." + keys[index]),
            field = field,
        )
        emit(item)
    }
}

private suspend fun RememberStateFlowScope.createCustomFieldItem(
    context: CipherContentContext,
    cipher: DSecret,
    index: Int,
    id: String,
    field: DSecret.Field,
): VaultViewItem {
    val secrecy = context.secrecy
    return when (field.type) {
        DSecret.Field.Type.Boolean -> createBooleanFieldItem(
            canEdit = context.vault?.canEdit == true,
            live = context.live,
            cipherFieldSwitchToggle = context.services.cipherFieldSwitchToggle,
            cipher = cipher,
            id = id,
            index = index,
            field = field,
        )

        DSecret.Field.Type.Linked -> createLinkedFieldItem(
            id = id,
            field = field,
            contentColor = context.display.contentColor,
        )

        DSecret.Field.Type.Text,
        DSecret.Field.Type.Hidden,
        -> {
            val hiddenField = field.type == DSecret.Field.Type.Hidden
            val concealed = hiddenField && secrecy.concealFields
            create(
                copy = context.copy,
                cryptoGenerator = context.services.cryptoGenerator,
                cipherLocalId = cipher.id,
                id = id,
                accountId = context.account.id,
                title = field.name.orEmpty(),
                value = field.value.orEmpty(),
                verify = secrecy.secretVerify(concealed = concealed),
                visibility = if (hiddenField) secrecy.secretVisibility() else Visibility(),
            )
        }
    }
}

private fun RememberStateFlowScope.createBooleanFieldItem(
    canEdit: Boolean,
    live: CipherLiveRows,
    cipherFieldSwitchToggle: CipherFieldSwitchToggle,
    cipher: DSecret,
    id: String,
    index: Int,
    field: DSecret.Field,
): VaultViewItem.Switch {
    fun createAction(
        value: Boolean,
    ) = FlatItemAction(
        id = "cipher.field.$index.toggleBoolean",
        title = TextHolder.Res(Res.string.custom_field_toggle_boolean_value),
        trailing = {
            SwitchExpressive(
                checked = !value,
                onCheckedChange = null,
                enabled = canEdit,
            )
        },
        onClick = if (canEdit) {
            {
                live.runIfCurrent {
                    val request = mapOf(
                        cipher.id to listOf(
                            CipherFieldSwitchToggleRequest(
                                fieldIndex = index,
                                fieldName = field.name,
                                value = value,
                            ),
                        ),
                    )
                    cipherFieldSwitchToggle
                        .withReads(request, reads = mapOf(cipher.id to cipher.revision))
                        .launchIn(appScope)
                }
            }
        } else {
            null
        },
    )

    val value = field.value?.toBooleanStrictOrNull() ?: false
    val actions = listOf(
        createAction(!value),
    )
    return VaultViewItem.Switch(
        id = id,
        title = field.name.orEmpty(),
        value = value,
        dropdown = actions,
    )
}

/** The row of a custom field that is linked to a field of its item. */
private suspend fun TranslatorScope.createLinkedFieldItem(
    id: String,
    field: DSecret.Field,
    contentColor: Color,
) = VaultViewItem.Label(
    id = id,
    text = annotate(
        field.linkedId.linkedFieldTitle(),
        field.name.orEmpty() to SpanStyle(
            fontFamily = FontFamily.Monospace,
            color = contentColor,
        ),
    ),
)

@Suppress("CyclomaticComplexMethod") // One branch per linked field.
private fun DSecret.Field.LinkedId?.linkedFieldTitle(): StringResource = when (this) {
    DSecret.Field.LinkedId.Login_Username -> Res.string.field_linked_to_username
    DSecret.Field.LinkedId.Login_Password -> Res.string.field_linked_to_password
    DSecret.Field.LinkedId.Card_CardholderName -> Res.string.field_linked_to_card_cardholdername
    DSecret.Field.LinkedId.Card_ExpMonth -> Res.string.field_linked_to_card_expmonth
    DSecret.Field.LinkedId.Card_ExpYear -> Res.string.field_linked_to_card_expyear
    DSecret.Field.LinkedId.Card_Code -> Res.string.field_linked_to_card_code
    DSecret.Field.LinkedId.Card_Brand -> Res.string.field_linked_to_card_brand
    DSecret.Field.LinkedId.Card_Number -> Res.string.field_linked_to_card_number
    DSecret.Field.LinkedId.Identity_Title -> Res.string.field_linked_to_identity_title
    DSecret.Field.LinkedId.Identity_MiddleName -> Res.string.field_linked_to_identity_middlename
    DSecret.Field.LinkedId.Identity_Address1 -> Res.string.field_linked_to_identity_address1
    DSecret.Field.LinkedId.Identity_Address2 -> Res.string.field_linked_to_identity_address2
    DSecret.Field.LinkedId.Identity_Address3 -> Res.string.field_linked_to_identity_address3
    DSecret.Field.LinkedId.Identity_City -> Res.string.field_linked_to_identity_city
    DSecret.Field.LinkedId.Identity_State -> Res.string.field_linked_to_identity_state
    DSecret.Field.LinkedId.Identity_PostalCode -> Res.string.field_linked_to_identity_postalcode
    DSecret.Field.LinkedId.Identity_Country -> Res.string.field_linked_to_identity_country
    DSecret.Field.LinkedId.Identity_Company -> Res.string.field_linked_to_identity_company
    DSecret.Field.LinkedId.Identity_Email -> Res.string.field_linked_to_identity_email
    DSecret.Field.LinkedId.Identity_Phone -> Res.string.field_linked_to_identity_phone
    DSecret.Field.LinkedId.Identity_Ssn -> Res.string.field_linked_to_identity_ssn
    DSecret.Field.LinkedId.Identity_Username -> Res.string.field_linked_to_identity_username
    DSecret.Field.LinkedId.Identity_PassportNumber -> Res.string.field_linked_to_identity_passportnumber
    DSecret.Field.LinkedId.Identity_LicenseNumber -> Res.string.field_linked_to_identity_licensenumber
    DSecret.Field.LinkedId.Identity_FirstName -> Res.string.field_linked_to_identity_firstname
    DSecret.Field.LinkedId.Identity_LastName -> Res.string.field_linked_to_identity_lastname
    DSecret.Field.LinkedId.Identity_FullName -> Res.string.field_linked_to_identity_fullname
    null -> Res.string.field_linked_to_unknown_field
}

/**
 * An `ssh://` field of an SSH key. It looks like a link, but is
 * not a website: no favicon, browser or breach check.
 */
private suspend fun RememberStateFlowScope.createSshBookmarkItem(
    id: String,
    value: String,
    disabledContentColor: Color,
    /** The bookmarks that an app can open. */
    connectableUrls: Set<String>,
    copy: CopyText,
): VaultViewItem.Uri {
    val url = value.trim()
    val bookmark = parseSshBookmark(url)
    val title = if (bookmark != null) {
        val dimmed = SpanStyle(
            color = disabledContentColor,
        )
        val text = bookmark.toDisplayString()
        val host = bookmark.displayHostRange()
        buildAnnotatedString {
            append(text)
            addStyle(dimmed, 0, host.first)
            addStyle(dimmed, host.last + 1, text.length)
        }
    } else {
        AnnotatedString(url)
    }
    val canConnect = url in connectableUrls
    return VaultViewItem.Uri(
        id = id,
        icon = {
            Icon(
                imageVector = Icons.Outlined.Terminal,
                contentDescription = null,
            )
        },
        title = title,
        warningTitle = translate(Res.string.ssh_bookmark_invalid)
            .takeIf { bookmark == null },
        dropdown = createSshBookmarkActions(
            id = id,
            url = url,
            bookmark = bookmark,
            canConnect = canConnect,
            copy = copy,
        ),
    )
}

private suspend fun RememberStateFlowScope.createSshBookmarkActions(
    id: String,
    url: String,
    bookmark: SshBookmark?,
    canConnect: Boolean,
    copy: CopyText,
): List<ContextItem> = buildContextItems {
    section {
        this += copy.FlatItemAction(
            id = "$id.copy",
            title = Res.string.copy.wrap(),
            value = url,
        )
        if (bookmark != null) {
            this += copy.FlatItemAction(
                id = "$id.copy.command",
                title = Res.string.ssh_bookmark_copy_command.wrap(),
                value = bookmark.toSshCommand(),
            )
        }
    }
    section {
        if (canConnect) {
            this += FlatItemAction(
                id = "$id.connect",
                icon = Icons.Outlined.Terminal,
                title = Res.string.ssh_bookmark_connect.wrap(),
                trailing = {
                    ChevronIcon()
                },
                onClick = {
                    val intent = NavigationIntent.NavigateToBrowser(url)
                    navigate(intent)
                },
            )
        }
    }
    section {
        this += createTextShareActions(url)
    }
}
