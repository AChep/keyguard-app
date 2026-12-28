package com.artemchep.keyguard.feature.auth.storage

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.GetSends
import com.artemchep.keyguard.feature.auth.AccountItemIds
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountSI
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.VaultRouteFactory
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRoute
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.send.SendRouteFactory
import com.artemchep.keyguard.feature.send.view.SendViewRoute
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.provider.bitwarden.usecase.AccountStorage
import com.artemchep.keyguard.provider.bitwarden.usecase.accountStorageUsage
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.autoclose.launchAutoPopSelfHandler
import com.artemchep.keyguard.ui.icons.ChevronIcon
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.koin.compose.currentKoinScope

@Composable
internal fun produceAccountStorageState(route: AccountStorageRoute): Loadable<AccountStorageState> =
    with(currentKoinScope()) {
        val accountId = route.accountId
        val accounts = get<GetAccounts>()
        val db = get<VaultDatabaseManager>()
        val ciphers = get<GetCiphers>()
        val sends = get<GetSends>()
        val organizations = get<GetOrganizations>()
        val vaultRoutes = get<VaultRouteFactory>()
        val sendRoutes = get<SendRouteFactory>()
        produceScreenState(key = "account_storage", initial = Loadable.Loading, args = arrayOf(route)) {
            launchAutoPopSelfHandler(accounts().map { list ->
                list.firstOrNull { it.accountId() == accountId && it.type == route.type }
            })
            val usage = accountStorageUsage(accountId, route.type, db, ciphers, sends, includeLargest = true)
            storageDetails(route, usage, organizations, vaultRoutes, sendRoutes)
                .map { Loadable.Ok(it) }
        }
    }

internal data class AccountStorageItems(
    val rows: List<VaultViewItem> = emptyList(),
    val databaseSize: String? = null,
)

/** The native Apple and watch renderers consume the shared action rows directly. */
internal suspend fun RememberStateFlowScope.accountStorageItems(
    route: AccountStorageRoute,
    db: VaultDatabaseManager,
    getCiphers: GetCiphers,
    getSends: GetSends,
    getOrganizations: GetOrganizations,
    vaultRoutes: VaultRouteFactory,
    sendRoutes: SendRouteFactory,
): Flow<AccountStorageItems> {
    val accountId = route.accountId
    val inline = CurrentPlatform is Platform.Apple || CurrentPlatform.hasWatch()
    val usage = accountStorageUsage(accountId, route.type, db, getCiphers, getSends, includeLargest = false)
    val title = translate(route.type.storageTitle)
    if (inline) {
        return storageDetails(route, usage, getOrganizations, vaultRoutes, sendRoutes).map { state ->
            AccountStorageItems(inlineStorageItems(title, state), state.database?.size)
        }
    }
    return usage.map { storage ->
        val parts = parts(storage)
        val row = VaultViewItem.Action(
            id = AccountItemIds.STORAGE,
            title = title,
            text = joined(sizeText(storage.total), fileCount(storage.total.count)),
            leading = { Icon(Icons.Outlined.AttachFile, null) },
            trailing = {
                if (parts.any { it.bytes > 0 }) {
                    AccountStorageBar(parts)
                    Spacer(Modifier.width(8.dp))
                }
                ChevronIcon()
            },
            onClick = { navigate(NavigationIntent.NavigateToRoute(route)) },
        )
        AccountStorageItems(
            rows = listOf(row),
            databaseSize = storage.databaseBytes?.let(::storageSize),
        )
    }
}

private fun RememberStateFlowScope.storageDetails(
    route: AccountStorageRoute,
    usage: Flow<AccountStorage>,
    getOrganizations: GetOrganizations,
    vaultRoutes: VaultRouteFactory,
    sendRoutes: SendRouteFactory,
): Flow<AccountStorageState> {
    val names: Flow<Map<String, String>> = when (route.type) {
        AccountType.KEEPASS, AccountType.NATIVE -> flowOf(emptyMap())
        AccountType.BITWARDEN -> getOrganizations().map { list ->
            list.filter { it.accountId == route.accountId }.associate { it.id to it.name }
        }.distinctUntilChanged()
    }
    return combine(usage, names) { storage, organizations ->
        accountStorageState(route.accountId, storage, organizations, vaultRoutes, sendRoutes) { destination ->
            navigate(NavigationIntent.NavigateToRoute(destination))
        }
    }
}

internal suspend fun TranslatorScope.accountStorageState(
    accountId: String,
    storage: AccountStorage,
    organizations: Map<String, String>,
    vaultRoutes: VaultRouteFactory,
    sendRoutes: SendRouteFactory,
    onOpen: (Route) -> Unit,
): AccountStorageState {
    val parts = parts(storage).map { part ->
        val route = when (part.kind) {
            AccountStorage.Kind.Send -> sendRoutes.create(fileSendArgs(accountId, part.title))
            else -> vaultRoutes.create(
                attachmentArgs(accountId, part.title, trash = part.kind == AccountStorage.Kind.Trash),
            )
        }
        part.copy(onClick = { onOpen(route) })
    }
    val shared = storage.organizations.entries.sortedByDescending { it.value.bytes }.map { (id, files) ->
        val name = organizations[id] ?: translate(Res.string.organization)
        val route = vaultRoutes.create(attachmentArgs(accountId, name, trash = null, organizationId = id))
        AccountStorageState.Row(
            id = "storage.org.$id",
            title = name,
            subtitle = fileCount(files.count, visibleOnly = true),
            size = sizeText(files),
            onClick = { onOpen(route) },
        )
    }
    val offline = storage.offline.takeIf { it.count > 0 }?.let { files ->
        AccountStorageState.Row(
            id = "storage.offline",
            title = translate(Res.string.file_status_available_offline),
            subtitle = fileCount(files.count),
            size = sizeText(files),
        )
    }
    return AccountStorageState(
        type = storage.type,
        database = storage.databaseBytes?.let { bytes ->
            AccountStorageState.Row(
                id = "storage.database",
                title = translate(Res.string.account_storage_kdbx),
                subtitle = translate(Res.string.account_storage_at_sync),
                size = storageSize(bytes),
            )
        },
        total = joined(sizeText(storage.total), fileCount(storage.total.count)),
        parts = parts,
        organizations = shared,
        offline = offline,
        largest = largestFiles(storage.largest, parts, accountId, onOpen),
    )
}

private fun largestFiles(
    files: List<AccountStorage.File>,
    parts: List<AccountStorageState.Part>,
    accountId: String,
    onOpen: (Route) -> Unit,
): List<AccountStorageState.LargestFile> {
    // A shared byte scale keeps files comparable even when the displayed units differ.
    val maxBytes = files.maxOfOrNull { it.bytes } ?: return emptyList()
    return files.map { file ->
        val route = when (file.kind) {
            AccountStorage.Kind.Send -> SendViewRoute(file.ownerId, accountId)
            else -> VaultViewRoute(file.ownerId, accountId)
        }
        AccountStorageState.LargestFile(
            title = file.name,
            kind = file.kind,
            category = parts.first { it.kind == file.kind }.title,
            size = storageSize(file.bytes),
            fraction = if (maxBytes > 0) file.bytes.toFloat() / maxBytes else 0f,
            onClick = { onOpen(route) },
        )
    }
}

internal suspend fun TranslatorScope.inlineStorageItems(
    title: String,
    state: AccountStorageState,
): List<VaultViewItem> = buildList {
    add(VaultViewItem.Action(id = AccountItemIds.STORAGE, title = title, text = state.total))
    for (part in state.parts) {
        add(
            VaultViewItem.Action(
                id = "storage.${part.kind}",
                title = part.title,
                text = joined(part.size, fileCount(part.count)),
                onClick = part.onClick,
            ),
        )
    }
    for (row in listOfNotNull(state.database, state.offline)) {
        add(VaultViewItem.Action(row.id, title = row.title, text = joined(row.size, row.subtitle)))
    }
    if (state.organizations.isNotEmpty()) {
        add(VaultViewItem.Section("storage.shared", translate(Res.string.account_storage_organization)))
        for (row in state.organizations) {
            add(
                VaultViewItem.Action(
                    id = row.id,
                    title = row.title,
                    text = joined(row.size, row.subtitle),
                    onClick = row.onClick,
                ),
            )
        }
    }
}

private suspend fun TranslatorScope.parts(storage: AccountStorage): List<AccountStorageState.Part> =
    buildList {
        suspend fun part(kind: AccountStorage.Kind, title: String, files: AccountStorage.Files) {
            if (files.count > 0) add(AccountStorageState.Part(kind, title, files.count, sizeText(files), files.bytes))
        }
        part(AccountStorage.Kind.Attachment, translate(Res.string.attachments), storage.attachments)
        part(AccountStorage.Kind.Trash, translate(Res.string.trash), storage.trash)
        part(AccountStorage.Kind.Send, translate(Res.string.account_storage_sends), storage.sends)
    }

private suspend fun TranslatorScope.fileCount(count: Int, visibleOnly: Boolean = false): String {
    val resource = if (visibleOnly) {
        Res.plurals.account_storage_visible_files_plural
    } else {
        Res.plurals.storage_files_plural
    }
    val text = translate(resource, count, count)
    // Let the translated phrase determine its own direction, including English fallbacks in RTL layouts.
    return "\u2068$text\u2069"
}

private suspend fun TranslatorScope.joined(first: String, second: String) =
    translate(Res.string.account_storage_detail, first, second)

private suspend fun TranslatorScope.sizeText(files: AccountStorage.Files): String {
    val bytes = storageSize(files.bytes)
    return when {
        files.unknown == 0 -> bytes
        files.unknown == files.count -> translate(Res.string.account_storage_unknown_size)
        else -> translate(Res.string.account_storage_minimum, bytes)
    }
}

private fun storageSize(bytes: Long): String {
    // Keep the number and its Latin unit together inside right-to-left labels.
    val size = humanReadableByteCountSI(bytes).replace(".0 ", " ")
    return "\u2066$size\u2069"
}
