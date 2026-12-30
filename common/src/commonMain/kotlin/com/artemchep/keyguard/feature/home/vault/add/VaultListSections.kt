package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.cipherlink.canonicalizeCipherLinkIds
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.feature.editor.RepeatableRows
import com.artemchep.keyguard.feature.editor.RowType
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.provider.bitwarden.usecase.autofill
import com.artemchep.keyguard.res.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

internal suspend fun VaultPage.passkeys(): RepeatableRows<EditorItem, DSecret.Login.Fido2Credentials> {
    return fields.vaultRows(
        section = VaultSectionRegistry.passkeys.rows,
        initial = args.initialValue?.login?.fido2Credentials.orEmpty()
            .map { if (keepIds) it else it.copy(elementId = ElementId.Empty) },
        initialType = { "passkey" },
        confirmationRouteFactory = dependencies.confirmationRouteFactory,
        factories = listOf(PasskeyRowFactory()),
        afterList = {
            if (isEmpty()) {
                return@vaultRows
            }

            val header = EditorItem.Section(
                id = "passkey.section",
                text = fields.translate(Res.string.passkeys),
            )
            add(0, header)
        },
    )
}

internal suspend fun VaultPage.uris(): RepeatableRows<EditorItem, DSecret.Uri> {
    val uriFactory = UriRowFactory(
        confirmationRouteFactory = dependencies.confirmationRouteFactory,
        getAutofillDefaultMatchDetection = dependencies.getAutofillDefaultMatchDetection,
        cipherUnsecureUrlCheck = dependencies.cipherUnsecureUrlCheck,
    )
    return fields.vaultRows(
        section = VaultSectionRegistry.uris.rows,
        initial = kotlin.run {
            val existingUris = form.received?.uris ?: args.initialValue?.uris.orEmpty()
                .map { if (keepIds) it else it.copy(elementId = ElementId.Empty) }
            existingUris.autofill(
                applicationId = args.autofill?.applicationId,
                webDomain = args.autofill?.webDomain,
                webScheme = args.autofill?.webScheme,
            )
        },
        initialType = { "uri" },
        baselineSize = args.initialValue
            ?.takeIf { args.ownershipRo && it.type == DSecret.Type.Login }
            ?.uris?.size,
        confirmationRouteFactory = dependencies.confirmationRouteFactory,
        factories = listOf(uriFactory),
        afterList = {
            val header = EditorItem.Section(
                id = "uri.section",
                text = fields.translate(Res.string.uris),
            )
            add(0, header)
        },
        extra = {
            addRowItem(
                translator = fields,
                scope = "uri",
                typesFlow = flowOf(listOf(RowType("uri", fields.translate(Res.string.uri)))),
            )
        },
    )
}

internal suspend fun VaultPage.bookmarks(): RepeatableRows<EditorItem, DSecret.SshKey.Bookmark> = fields.vaultRows(
    section = VaultSectionRegistry.bookmarks.rows,
    initial = args.initialValue?.sshKey?.bookmarks.orEmpty(),
    initialType = { "ssh_bookmark" },
    confirmationRouteFactory = dependencies.confirmationRouteFactory,
    factories = listOf(
        SshBookmarkRowFactory(),
    ),
    afterList = {
        val header = EditorItem.Section(
            id = "ssh_bookmark.section",
            text = fields.translate(Res.string.ssh_bookmarks),
        )
        add(0, header)
    },
    extra = {
        addRowItem(
            translator = fields,
            scope = "ssh_bookmark",
            typesFlow = flowOf(listOf(RowType("ssh_bookmark", fields.translate(Res.string.ssh_bookmark)))),
        )
    },
)

internal suspend fun VaultPage.links(): RepeatableRows<EditorItem, DSecret.Link> {
    val linkAccountIdFlow = owner
        .map { it.accountId }
        .distinctUntilChanged()
    val linkPresentationContextFlow = createCipherLinkPresentationContextFlow(
        ciphersFlow = dependencies.getCiphers(),
        accountIdFlow = linkAccountIdFlow,
        appIconsFlow = dependencies.getAppIcons(),
        websiteIconsFlow = dependencies.getWebsiteIcons(),
        excludedCipherId = args.initialValue?.id,
        sharingScope = fields.screenScope,
    )
    return fields.vaultRows(
        section = VaultSectionRegistry.links.rows,
        initial = canonicalizeCipherLinkIds(
            args.initialValue
                ?.links
                .orEmpty()
                .map(DSecret.Link::remoteCipherId),
        ).map(DSecret::Link),
        initialType = { "link" },
        confirmationRouteFactory = dependencies.confirmationRouteFactory,
        factories = listOf(
            CipherLinkRowFactory(
                presentationContextFlow = linkPresentationContextFlow,
            ),
        ),
        afterList = {
            // The add item is hidden until an account is picked, so
            // without this the header could end up on its own.
            if (isEmpty()) {
                return@vaultRows
            }

            val header = EditorItem.Section(
                id = "link.section",
                text = fields.translate(Res.string.cipher_links_outgoing_title),
            )
            add(0, header)
        },
        extra = {
            cipherLinkAddItem(
                scope = fields,
                accountIdFlow = linkAccountIdFlow,
                excludedCipherId = args.initialValue?.id,
            )
        },
    )
}

internal suspend fun VaultPage.customFields(): RepeatableRows<EditorItem, DSecret.Field> = fields.vaultRows(
    section = VaultSectionRegistry.fields.rows,
    initial = form.received?.fields ?: args.initialValue?.fields.orEmpty()
        .map { if (keepIds) it else it.copy(elementId = ElementId.Empty) },
    initialType = { field ->
        when (field.type) {
            DSecret.Field.Type.Text,
            DSecret.Field.Type.Hidden,
            -> "field.text"

            DSecret.Field.Type.Boolean -> "field.boolean"

            DSecret.Field.Type.Linked -> "field.linked_id"
        }
    },
    confirmationRouteFactory = dependencies.confirmationRouteFactory,
    factories = listOf(
        TextCustomFieldRowFactory(false),
        TextCustomFieldRowFactory(true),
        BooleanCustomFieldRowFactory(),
        LinkedCustomFieldRowFactory(args.editorType),
    ),
    afterList = {
        val header = EditorItem.Section(
            id = "field.section",
            text = fields.translate(Res.string.custom_fields),
        )
        add(0, header)
    },
    extra = {
        addRowItem(
            translator = fields,
            scope = "field",
            typesFlow = flowOf(fieldTypes()),
        )
    },
)

private suspend fun VaultPage.fieldTypes(): List<RowType> = with(fields) {
    val type = args.editorType
    if (type == DSecret.Type.None || type == DSecret.Type.Environment) return emptyList()
    buildList {
        add(RowType("field.text", translate(Res.string.field_type_text)))
        add(RowType("field.text_concealed", translate(Res.string.field_type_text_concealed)))
        add(RowType("field.boolean", translate(Res.string.field_type_boolean)))
        if (type == DSecret.Type.Login || type == DSecret.Type.Card || type == DSecret.Type.Identity) {
            add(RowType("field.linked_id", translate(Res.string.field_type_linked)))
        }
    }
}
