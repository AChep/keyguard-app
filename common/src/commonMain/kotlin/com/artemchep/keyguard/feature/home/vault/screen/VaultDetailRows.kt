package com.artemchep.keyguard.feature.home.vault.screen

import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DFolderTree
import com.artemchep.keyguard.common.model.DGpgKeyserverState
import com.artemchep.keyguard.common.model.DOrganization
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.model.ignores
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyInfo
import com.artemchep.keyguard.common.service.environment.EnvironmentMounts
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentFingerprint
import com.artemchep.keyguard.common.service.gpgagent.normalizeGpgFingerprint
import com.artemchep.keyguard.common.usecase.GetFolderTreeById
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.PasskeyTargetCheck
import com.artemchep.keyguard.common.usecase.RetryCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.canRetry
import com.artemchep.keyguard.core.store.bitwarden.expired
import com.artemchep.keyguard.core.store.bitwarden.message
import com.artemchep.keyguard.feature.attachments.util.attachmentOfflineAllFlow
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.detail.DetailDisplay
import com.artemchep.keyguard.feature.detail.detailDateLabel
import com.artemchep.keyguard.feature.detail.detailFooterItems
import com.artemchep.keyguard.feature.environments.mounts.createDisableEnvironmentMount
import com.artemchep.keyguard.feature.home.vault.by
import com.artemchep.keyguard.feature.home.vault.collections.CollectionsRoute
import com.artemchep.keyguard.feature.home.vault.collections.CollectionsRouteFactory
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.transformShapes
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentContext
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentItems
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentServices
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentVaultContext
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherRelatedItems
import com.artemchep.keyguard.feature.home.vault.screen.content.EnvironmentMountsSection
import com.artemchep.keyguard.feature.home.vault.screen.content.cipherContentItems
import com.artemchep.keyguard.feature.home.vault.screen.content.cipherTagItems
import com.artemchep.keyguard.feature.home.vault.screen.content.createSection
import com.artemchep.keyguard.feature.home.vault.screen.content.forContent
import com.artemchep.keyguard.feature.home.vault.screen.content.parseGpgKeyInfo
import com.artemchep.keyguard.feature.home.vault.screen.content.relatedItems
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.passkeys.PasskeysCredentialViewRouteFactory
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.collection
import com.artemchep.keyguard.res.collections
import com.artemchep.keyguard.res.expired
import com.artemchep.keyguard.res.expiring_soon
import com.artemchep.keyguard.res.expiry_tips_card_line1
import com.artemchep.keyguard.res.expiry_tips_card_line2
import com.artemchep.keyguard.res.expiry_tips_card_line3
import com.artemchep.keyguard.res.expiry_tips_card_line4
import com.artemchep.keyguard.res.expiry_tips_item_line1
import com.artemchep.keyguard.res.folder
import com.artemchep.keyguard.res.item_content_missing_text
import com.artemchep.keyguard.res.item_incomplete_text
import com.artemchep.keyguard.res.item_incomplete_title
import com.artemchep.keyguard.res.native_kept_copy_text
import com.artemchep.keyguard.res.native_kept_copy_title
import com.artemchep.keyguard.res.organization
import com.artemchep.keyguard.res.vault_item_sync_failed_text
import com.artemchep.keyguard.res.vault_view_archived_at_label
import com.artemchep.keyguard.res.vault_view_collection_permissions_unavailable_title
import com.artemchep.keyguard.res.vault_view_deleted_at_label
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.markdown.MarkdownParser
import com.artemchep.keyguard.ui.selection.selectionHandle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlin.time.Clock

private data class VaultMetadata(
    val folder: DFolderTree?,
    val organization: DOrganization?,
    val mounts: EnvironmentMountsSection,
    val keyserver: DGpgKeyserverState?,
    val loginAlerts: List<VaultViewItem>,
)

/** Builds the ordered sections only when the open item or its displayed facts change. */
internal class VaultDetailRows(
    screen: RememberStateFlowScope,
    private val mode: AppMode,
    private val contentServices: CipherContentServices,
    private val keys: VaultDetailKeys,
    private val watchtower: VaultDetailWatchtower,
    private val attachments: VaultDetailAttachments,
    private val retryCipher: RetryCipher,
    private val getFolderTreeById: GetFolderTreeById,
    private val getOrganizations: GetOrganizations,
    private val environmentMounts: EnvironmentMounts,
    private val confirmationRouteFactory: ConfirmationRouteFactory,
    private val passkeyTargetCheck: PasskeyTargetCheck,
    private val passkeysCredentialViewRouteFactory: PasskeysCredentialViewRouteFactory,
    private val collectionsRouteFactory: CollectionsRouteFactory,
) {
    private val markdownParser = MarkdownParser()
    private val selectionHandle = screen.selectionHandle("selection")
    private val offlineAll = screen.attachmentOfflineAllFlow(attachments.attachmentOffline)

    suspend fun observe(
        detail: VaultDetail,
        allCiphers: Flow<List<DSecret>>,
        display: Flow<DetailDisplay>,
    ): Flow<VaultViewState> {
        val access = detail.access
        val cipher = access.cipher
        val gpgKeyInfo = cipher.parseGpgKeyInfo(contentServices.gpgPublicKeyParser)
        val gpgSshKeys = access.gpgSshKeys(gpgKeyInfo)
        val gpgSshKeyActions = gpgSshKeys
            .associate { it.fingerprint to detail.actions.createSshKey(listOf(it)) }
        val related = allCiphers.map {
            cipher.relatedItems(it, vault = true, references = access.references)
        }.distinctUntilChanged()
        // Rebuild the QR code only when the grant affects its contents.
        val wifi = access.granted
            .map { access.wifiItem(it) }
            .distinctUntilChanged()
        val prepared = combine(
            display,
            combine(metadata(access), detail.native, ::Pair),
            related,
            wifi,
            watchtower.getCheckPinPasswords().distinctUntilChanged(),
        ) { settings, (extra, native), items, wifiRow, checkPins ->
            val context = context(access, settings, checkPins, extra, items, gpgKeyInfo, gpgSshKeyActions)
            val rows = access.binding.items(access, context, extra, wifiRow, native)
            val icon = cipher.toVaultItemIcon(
                appIcons = settings.appIcons,
                websiteIcons = settings.websiteIcons,
            )
            detail.actions.header(icon, gpgSshKeys, native.conflict?.menu) to rows
        }
        return combine(prepared, detail.websites) { (header, rows), websites ->
            VaultViewState(header.copy(items = rows.items(websites).transformShapes()))
        }
    }

    private suspend fun metadata(access: VaultDetailAccess): Flow<VaultMetadata> {
        val cipher = access.cipher
        val binding = access.binding
        val folder = cipher.folderId?.let { getFolderTreeById(it) } ?: flowOf(null)
        val organization = cipher.organizationId?.let { id ->
            getOrganizations().map { all -> all.firstOrNull { it.id == id && it.accountId == cipher.accountId } }
        } ?: flowOf(null)
        val fingerprint = cipher.takeIf { it.type == DSecret.Type.GpgKey }
            ?.getGpgAgentFingerprint()?.normalizeGpgFingerprint()?.takeIf { it.isNotEmpty() }
        val keyserver = fingerprint?.let { keys.getGpgKeyserverState(it) } ?: flowOf(null)
        val mounts = if (cipher.type == DSecret.Type.Environment) {
            val confirmations = binding.confirmations(confirmationRouteFactory)
            val disable = binding.createDisableEnvironmentMount(environmentMounts, confirmations)
            environmentMounts.state.map { state ->
                val enabled = state.mounts.filter { it.enabled && it.environmentId == cipher.id }
                val ids = enabled.mapTo(mutableSetOf()) { it.id }
                EnvironmentMountsSection(enabled, state.statuses.filterKeys { it in ids }, disable)
            }
        } else {
            flowOf(EnvironmentMountsSection(emptyList(), emptyMap()) {})
        }
        return combine(
            folder.onStart { emit(null) },
            organization.onStart { emit(null) },
            mounts,
            keyserver.onStart { emit(null) },
            watchtower.alerts(access),
            ::VaultMetadata,
        ).distinctUntilChanged()
    }

    private fun context(
        access: VaultDetailAccess,
        settings: DetailDisplay,
        checkPinPasswords: Boolean,
        extra: VaultMetadata,
        items: CipherRelatedItems,
        gpgKeyInfo: GpgPublicKeyInfo?,
        gpgSshKeyActions: Map<String, FlatItemAction>,
    ) = CipherContentContext(
        services = contentServices,
        copy = access.binding.copier(),
        dragScope = access.binding.screenScope,
        live = access.live,
        now = Clock.System.now(),
        account = access.account,
        related = items,
        gpgKeyInfo = gpgKeyInfo,
        display = settings.forContent(markdownParser, keyShortcuts = true, idPrefix = ""),
        secrecy = access.secrecy,
        vault = CipherContentVaultContext(
            mode = mode,
            checkPasswordLeak = watchtower.checkPasswordLeak,
            checkPinPasswords = checkPinPasswords,
            loginAlerts = extra.loginAlerts,
            passkeyTargetCheck = passkeyTargetCheck,
            passkeysCredentialViewRouteFactory = passkeysCredentialViewRouteFactory,
            authorize = access::authorize,
            canEdit = access.canEdit,
            keyPublicExport = keys.keyPublicExport,
            keyPrivateExport = keys.keyPrivateExport,
            keyCertificateExport = keys.keyCertificateExport,
            gpgPublicKeyExport = keys.gpgPublicKeyExport,
            gpgPrivateKeyExport = keys.gpgPrivateKeyExport,
            gpgKeyserverState = extra.keyserver,
            gpgSshKeyActions = gpgSshKeyActions,
            mountsSection = extra.mounts,
        ),
    )

    private suspend fun RememberStateFlowScope.items(
        access: VaultDetailAccess,
        content: CipherContentContext,
        extra: VaultMetadata,
        wifi: VaultViewItem.Qr?,
        native: VaultNativeItems,
    ): CipherContentItems {
        val cipher = access.cipher
        return cipherContentItems(
            context = content,
            cipher = cipher,
            hasWiFi = wifi != null,
            leading = flow {
                if (access.permissionsUnavailable) {
                    emit(
                        VaultViewItem.Info(
                            id = "info.access",
                            name = translate(Res.string.vault_view_collection_permissions_unavailable_title),
                        ),
                    )
                }
                if (wifi != null) emit(wifi)
                native.conflict?.notice?.let { emit(it) }
                for (notice in native.waiting) emit(notice)
                emitAll(syncItems(content, cipher, retryCipher))
                emitAll(alertItems(content, cipher, watchtower))
            },
            trailing = flow {
                if (cipher.attachments.isNotEmpty()) {
                    emitAll(attachments.items(access, content, selectionHandle, offlineAll))
                }
                emitAll(cipherTagItems(context = content, tags = cipher.tags))
                extra.folder?.let { emitAll(folderItems(content, it)) }
                emitAll(collectionItems(content, access.collections))
                extra.organization?.let { emitAll(organizationItems(it, collectionsRouteFactory)) }
                emitAll(footerItems(content, cipher))
                native.history?.let { emit(it) }
            },
        )
    }
}

private fun VaultDetailAccess.wifiItem(granted: Boolean): VaultViewItem.Qr? {
    // The QR payload itself contains the password.
    if (hidePasswords) return null
    val ssid = cipher.login?.username
        ?: cipher.fields.firstNotNullOfOrNull { field ->
            field.value?.takeIf { field.name == "WiFi SSID" || field.name == "SSID" }
        }
    val auth = cipher.fields.firstNotNullOfOrNull { field ->
        field.value?.takeIf { field.name == "WiFi Authentication Type" }
    }
    val hidden = cipher.fields.firstNotNullOfOrNull { field ->
        field.value?.takeIf { field.name == "WiFi Hidden" }
    }
    val content = when {
        ssid.isNullOrBlank() || (auth == null && hidden == null) -> null
        granted -> VaultViewItem.Qr.Content.Revealed(wifiCode(ssid, auth, cipher.login?.password, hidden))
        else -> VaultViewItem.Qr.Content.Concealed { authorize {} }
    }
    return content?.let { VaultViewItem.Qr(id = "qr", content = it) }
}

private fun wifiCode(
    ssid: String,
    auth: String?,
    password: String?,
    hidden: String?,
): String {
    val specialChars = listOf(
        '\\',
        ';',
        ',',
        '"',
        ':',
    )
    val payload = listOf(
        "S" to ssid,
        "T" to auth,
        "P" to password,
        "H" to hidden,
    )
        .mapNotNull { (key, value) -> value?.let { key to it } }
        .joinToString(separator = ";") { (key, value) ->
            val escapedValue = specialChars
                .fold(value) { v, char ->
                    v.replace("$char", "\\$char")
                }
            "$key:$escapedValue"
        }
    return "WIFI:$payload;;"
}

private fun RememberStateFlowScope.syncItems(
    content: CipherContentContext,
    cipher: DSecret,
    retryCipher: RetryCipher,
) = flow<VaultViewItem> {
    if (cipher.isKeptCopy) {
        emit(
            VaultViewItem.Info(
                id = "info.kept_copy",
                name = translate(Res.string.native_kept_copy_title),
                message = translate(Res.string.native_kept_copy_text),
            ),
        )
    }

    val cipherError = cipher.service.error
    if (cipherError != null && !cipherError.expired(cipher.revisionDate)) {
        val time = content.services.dateFormatter.formatDateTime(cipherError.revisionDate)
        val model = VaultViewItem.Error(
            id = "error",
            name = translate(Res.string.vault_item_sync_failed_text),
            message = if (cipherError.code == BitwardenService.Error.CODE_CONTENT_MISSING) {
                translate(Res.string.item_content_missing_text)
            } else {
                cipherError.message()
            },
            blob = cipherError.blob,
            timestamp = time,
            onRetry = if (cipherError.canRetry(cipher.revisionDate)) {
                // lambda
                {
                    content.live.runIfCurrent {
                        retryCipher(setOf(cipher.id)).launchIn(appScope)
                    }
                }
            } else {
                null
            },
            onCopyBlob = if (cipherError.blob != null) {
                // lambda
                {
                    content.copy.copy(
                        text = cipherError.blob,
                        hidden = false,
                    )
                }
            } else {
                null
            },
        )
        emit(model)
    }
}

private fun RememberStateFlowScope.alertItems(
    content: CipherContentContext,
    cipher: DSecret,
    watchtower: VaultDetailWatchtower,
) = flow<VaultViewItem> {
    if (
        !cipher.ignores(DWatchtowerAlertType.INCOMPLETE) &&
        watchtower.cipherIncompleteCheck(cipher)
    ) {
        val model = VaultViewItem.Info(
            id = "info.incomplete",
            name = translate(Res.string.item_incomplete_title),
            message = translate(Res.string.item_incomplete_text),
        )
        emit(model)
    }

    val now = content.now
    val expiring = watchtower.cipherExpiringCheck(cipher, now)
    if (
        !cipher.ignores(DWatchtowerAlertType.EXPIRING) &&
        expiring != null
    ) {
        val expired = expiring <= now
        val expiringTitle = if (expired) {
            translate(Res.string.expired)
        } else {
            translate(Res.string.expiring_soon)
        }

        val expiringDate = content.services.dateFormatter.formatDate(expiring)
        val expiringMessage = when (cipher.type) {
            DSecret.Type.Card -> listOf(
                translate(Res.string.expiry_tips_card_line1, expiringDate),
                translate(Res.string.expiry_tips_card_line2, expiringDate),
                translate(Res.string.expiry_tips_card_line3, expiringDate),
                translate(Res.string.expiry_tips_card_line4, expiringDate),
            ).joinToString(separator = "\n")

            else -> translate(Res.string.expiry_tips_item_line1, expiringDate)
        }
        val model = VaultViewItem.Info(
            id = "info.expiring",
            name = expiringTitle,
            message = expiringMessage,
        )
        emit(model)
    }
}

private fun RememberStateFlowScope.folderItems(
    content: CipherContentContext,
    folder: DFolderTree,
) = flow<VaultViewItem> {
    val section = VaultViewItem.Section(
        id = "folder",
        text = translate(Res.string.folder),
    )
    emit(section)

    val f = VaultViewItem.Folder(
        id = "folder.0",
        nodes = folder.hierarchy
            .map {
                VaultViewItem.Folder.FolderNode(
                    name = it.name,
                    onClick = onClick {
                        val route = content.services.vaultRouteFactory.by(
                            folder = it.folder,
                        )
                        val intent = NavigationIntent.NavigateToRoute(route)
                        navigate(intent)
                    },
                )
            },
        onClick = onClick {
            val route = content.services.vaultRouteFactory.by(
                folder = folder.folder,
            )
            val intent = NavigationIntent.NavigateToRoute(route)
            navigate(intent)
        },
    )
    emit(f)
}

private fun RememberStateFlowScope.collectionItems(
    content: CipherContentContext,
    collections: List<DCollection>,
) = flow<VaultViewItem> {
    // A private vault's item is in its hidden collection,
    // which only holds the item's permissions.
    val shownCollections = collections.filterNot { it.hidden }
    if (shownCollections.isNotEmpty()) {
        val section = createSection(
            id = "collection",
            count = shownCollections.size,
            one = Res.string.collection,
            many = Res.string.collections,
        )
        emit(section)
        shownCollections.forEach { collection ->
            val f = VaultViewItem.Collection(
                id = "collection.${collection.id}",
                title = collection.name,
                onClick = onClick {
                    val route = content.services.vaultRouteFactory.by(
                        collection = collection,
                    )
                    val intent = NavigationIntent.NavigateToRoute(route)
                    navigate(intent)
                },
            )
            emit(f)
        }
    }
}

private fun RememberStateFlowScope.organizationItems(
    organization: DOrganization,
    collectionsRouteFactory: CollectionsRouteFactory,
) = flow<VaultViewItem> {
    val section = VaultViewItem.Section(
        id = "organization",
        text = translate(Res.string.organization),
    )
    emit(section)
    val f = VaultViewItem.Organization(
        id = "organization.0",
        title = organization.name,
        onClick = {
            val route = collectionsRouteFactory.create(
                args = CollectionsRoute.Args(
                    accountId = organization.accountId.let(::AccountId),
                    organizationId = organization.id,
                ),
            )
            val intent = NavigationIntent.NavigateToRoute(route)
            navigate(intent)
        },
    )
    emit(f)
}

private fun RememberStateFlowScope.footerItems(
    content: CipherContentContext,
    cipher: DSecret,
) = flow<VaultViewItem> {
    val formatter = content.services.dateFormatter
    emitAll(
        detailFooterItems(
            account = content.account,
            accountViewRouteFactory = content.services.accountViewRouteFactory,
            formatter = formatter,
            created = cipher.createdDate,
            revision = cipher.revisionDate,
        ),
    )
    cipher.archivedDate?.let {
        emit(detailDateLabel("archived", Res.string.vault_view_archived_at_label, it, formatter))
    }
    cipher.deletedDate?.let {
        emit(detailDateLabel("deleted", Res.string.vault_view_deleted_at_label, it, formatter))
    }
}
