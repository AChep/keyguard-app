package com.artemchep.keyguard.feature.auth

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.Icon
import androidx.compose.ui.text.AnnotatedString
import com.artemchep.keyguard.common.model.AccountTask
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.DMeta
import com.artemchep.keyguard.common.model.DProfile
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.common.model.firstOrNull
import com.artemchep.keyguard.common.model.icon.AccountIcons
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetMetas
import com.artemchep.keyguard.common.usecase.SupervisorRead
import com.artemchep.keyguard.feature.auth.storage.AccountStorageItems
import com.artemchep.keyguard.feature.detail.DetailRowShapes
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.sync.messageResource
import com.artemchep.keyguard.feature.watchtower.WatchtowerRoute
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.account_kdbx_version
import com.artemchep.keyguard.res.account_last_synced_at
import com.artemchep.keyguard.res.account_storage_detail
import com.artemchep.keyguard.res.info
import com.artemchep.keyguard.res.native_devices_title
import com.artemchep.keyguard.res.native_kept_title
import com.artemchep.keyguard.res.native_sharing_title
import com.artemchep.keyguard.res.security
import com.artemchep.keyguard.res.storage_title
import com.artemchep.keyguard.res.syncstatus_issue_retry_text
import com.artemchep.keyguard.res.syncstatus_status_failed
import com.artemchep.keyguard.res.watchtower_header_title
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.icons.ChevronIcon
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.StringResource

internal class AccountSyncRows(
    val meta: DMeta?,
    val syncing: Boolean,
    val repair: AccountViewState.Content.Data.PrimaryAction?,
    val timestamp: VaultViewItem.Label?,
    val error: VaultViewItem.Error?,
)

internal fun AccountDetail.syncRows(
    getMetas: GetMetas,
    supervisor: SupervisorRead,
    dateFormatter: DateFormatter,
    actions: AccountDetailActions,
): Flow<AccountSyncRows> = with(binding) {
    val meta = getMetas().map { it.firstOrNull(account.id)?.forProvider(account.type) }.distinctUntilChanged()
        .map { meta ->
            val timestamp = shownLastSync(account.type, meta)?.let {
                val text = translate(Res.string.account_last_synced_at, dateFormatter.formatDateTime(it))
                VaultViewItem.Label(id = AccountItemIds.SYNC_TIMESTAMP, text = AnnotatedString(text))
            }
            val failure = meta?.lastSyncResult as? DMeta.LastSyncResult.Failure
            val error = failure?.let {
                VaultViewItem.Error(
                    id = AccountItemIds.ERROR,
                    name = translate(Res.string.syncstatus_status_failed),
                    message = it.recovery.messageResource(it.cause)?.let { message -> translate(message) }
                        ?: it.reason ?: translate(Res.string.syncstatus_issue_retry_text),
                    timestamp = dateFormatter.formatDateTime(it.timestamp),
                    onRetry = if (it.recovery == SyncRecovery.RETRY) actions::retry else null,
                )
            }
            AccountSyncRows(meta, false, actions.primaryAction(meta), timestamp, error)
        }
    val syncing = supervisor.get(AccountTask.SYNC).map { account.id in it }.distinctUntilChanged()
    combine(meta, syncing) { rows, busy ->
        if (!busy) {
            rows
        } else {
            AccountSyncRows(
                rows.meta,
                true,
                rows.repair,
                rows.timestamp,
                rows.error?.copy(onRetry = null),
            )
        }
    }
}

internal class AccountHeader(
    val profile: AccountProfileRows,
    val sync: AccountSyncRows,
    val native: AccountNativeRows,
    val menu: List<ContextItem>,
)

/** The same ordered rows feed the adaptive overview, the flat watch list and Apple snapshots. */
internal class AccountDetailRows(
    private val detail: AccountDetail,
    private val actions: AccountDetailActions,
) {
    private val binding = detail.binding
    private val account = detail.account
    private val shapes = DetailRowShapes()

    private val sections = mutableMapOf<String, VaultViewItem.Section>()

    private suspend fun MutableList<VaultViewItem>.section(
        id: String,
        title: StringResource?,
        rows: List<VaultViewItem>,
    ) {
        if (rows.isEmpty()) return
        add(sections.getOrPut(id) { VaultViewItem.Section(id, title?.let { binding.translate(it) }) })
        addAll(rows)
    }

    private suspend fun watchtowerRow(): VaultViewItem.Action {
        val title = binding.translate(Res.string.watchtower_header_title)
        return VaultViewItem.Action(
            id = "watchtower",
            title = title,
            leading = { Icon(Icons.Outlined.Security, null) },
            trailing = { ChevronIcon() },
            onClick = {
                val filter = DFilter.ById(account.id.id, DFilter.ById.What.ACCOUNT)
                val route = WatchtowerRoute(WatchtowerRoute.Args(filter = filter))
                binding.navigate(NavigationIntent.NavigateToRoute(route))
            },
        )
    }

    private suspend fun subtitle(
        profile: DProfile?,
        storage: AccountStorageItems,
    ): String? = when (account.type) {
        AccountType.KEEPASS -> {
            val version = profile?.serverVersion?.takeIf { it.isNotBlank() }
                ?.let { binding.translate(Res.string.account_kdbx_version, it) }
            val size = storage.databaseSize
            if (version != null && size != null) {
                binding.translate(Res.string.account_storage_detail, version, size)
            } else {
                version ?: size
            }
        }

        AccountType.BITWARDEN -> profile?.email?.takeIf { it.isNotBlank() } ?: account.username

        AccountType.NATIVE -> null
    }

    private suspend fun rows(
        top: AccountHeader,
        totals: AccountCountRows,
        usage: AccountStorageItems,
        cert: VaultViewItem.Action?,
        fingerprint: VaultViewItem.Value?,
        watchtower: List<VaultViewItem>,
    ): List<VaultViewItem> {
        val fields = top.profile
        val native = top.native
        val items = native.items
        val sync = top.sync
        val security = buildList {
            cert?.let { add(it) }
            addAll(items.security)
            fingerprint?.let { add(it) }
            fields.hint?.let { add(it) }
            if (fields.profile != null) totals.requests?.let { add(it) }
        }
        return buildList {
            if (native.hero == null) items.notice?.let { add(it) }
            addAll(items.pairingWarnings)
            if (sync.error != null && sync.meta != null &&
                showsSyncFailure(sync.meta, native.hero != null, items.notice != null)
            ) {
                add(sync.error)
            }
            addAll(fields.identity)
            sync.timestamp?.let { add(it) }
            fields.description?.let { add(it) }
            addAll(totals.destinations)
            addAll(watchtower)
            section(AccountItemIds.SECTION_NATIVE_SHARING, Res.string.native_sharing_title, native.sharing)
            section(AccountItemIds.SECTION_NATIVE_DEVICES, Res.string.native_devices_title, items.devices)
            section("section.native.kept", Res.string.native_kept_title, items.kept)
            totals.exports?.let { add(it) }
            section("section.security", Res.string.security, security)
            section(AccountItemIds.SECTION_STORAGE, Res.string.storage_title, usage.rows)
            section(AccountItemIds.SECTION_NATIVE_STORAGE, Res.string.storage_title, items.storage)
            section("section.info", Res.string.info, fields.info)
            section("section.misc", null, listOfNotNull(totals.domains))
            addAll(fields.version)
        }
    }

    suspend fun observe(
        header: Flow<AccountHeader>,
        counts: Flow<AccountCountRows>,
        storage: Flow<AccountStorageItems>,
        certificate: Flow<VaultViewItem.Action?>,
    ): Flow<AccountViewState> {
        val watchtower = if (CurrentPlatform.hasWatch()) {
            emptyList()
        } else {
            listOf(VaultViewItem.Section(AccountItemIds.WATCHTOWER_SECTION), watchtowerRow())
        }
        return combine(header, counts, storage, certificate, detail.fingerprint) {
                top,
                totals,
                usage,
                cert,
                fingerprint,
            ->
            val fields = top.profile
            val native = top.native
            val sync = top.sync
            val rows = rows(top, totals, usage, cert, fingerprint, watchtower)
            val status = accountSyncState(
                type = account.type,
                meta = sync.meta,
                syncing = sync.syncing,
                subtitle = subtitle(fields.profile, usage),
                repair = sync.repair,
                onSync = actions::sync,
            )
            AccountViewState(
                AccountViewState.Content.Data(
                    data = account,
                    actions = top.menu,
                    items = shapes.apply(rows),
                    accountName = fields.name,
                    accountIcons = fields.profile?.accountIcons ?: AccountIcons(),
                    primaryAction = sync.repair,
                    sync = status,
                    onOpenWebVault = actions.openWebVault,
                    onOpenLocalVault = actions.openLocalVault,
                    nativeHero = native.hero,
                    nativeCollections = native.collections,
                    version = binding.version,
                ),
            )
        }
    }
}
