package com.artemchep.keyguard.feature.attachments

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.FileDownloadOff
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.runtime.Composable
import arrow.core.identity
import arrow.core.partially1
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.CipherFilterContext
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DownloadAttachmentRequest
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.RemoveAttachmentRequest
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentStatus
import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import com.artemchep.keyguard.common.service.download.DownloadManager
import com.artemchep.keyguard.common.service.download.DownloadRepository
import com.artemchep.keyguard.common.service.filter.AddCipherFilter
import com.artemchep.keyguard.common.service.filter.GetCipherFilters
import com.artemchep.keyguard.common.usecase.CanPreviewAttachment
import com.artemchep.keyguard.common.usecase.DownloadAttachment
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetTags
import com.artemchep.keyguard.common.usecase.RemoveAttachment
import com.artemchep.keyguard.common.util.StringComparatorIgnoreCase
import com.artemchep.keyguard.common.util.flow.foldAsList
import com.artemchep.keyguard.feature.attachmentpreview.AttachmentPreviewRouteFactory
import com.artemchep.keyguard.feature.attachments.model.AttachmentItem
import com.artemchep.keyguard.feature.attachments.model.AttachmentOffline
import com.artemchep.keyguard.feature.attachments.model.AttachmentOfflineActions
import com.artemchep.keyguard.feature.attachments.util.attachmentOfflineAllFlow
import com.artemchep.keyguard.feature.attachments.util.createAttachmentItem
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.createElevatedAccessVerify
import com.artemchep.keyguard.feature.decorator.ItemDecorator
import com.artemchep.keyguard.feature.decorator.ItemDecoratorNone
import com.artemchep.keyguard.feature.decorator.ItemDecoratorTitle
import com.artemchep.keyguard.feature.home.vault.screen.FilterParams
import com.artemchep.keyguard.feature.home.vault.screen.OurFilterResult
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRoute
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRouteFactory
import com.artemchep.keyguard.feature.home.vault.screen.createFilter
import com.artemchep.keyguard.feature.home.vault.screen.createFilterItemsFlow
import com.artemchep.keyguard.feature.home.vault.search.filter.FilterHolder
import com.artemchep.keyguard.feature.home.vault.util.AlphabeticalSortMinItemsSize
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.search.search.mapListShape
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.platform.recordException
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.Selection
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.icons.iconSmall
import com.artemchep.keyguard.ui.selection.SelectionItem
import com.artemchep.keyguard.ui.selection.deselect
import com.artemchep.keyguard.ui.selection.removeMissingSelection
import com.artemchep.keyguard.ui.selection.selectionHandle
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.koin.compose.currentKoinScope

@Composable
fun produceAttachmentsScreenState() = with(currentKoinScope()) {
    produceAttachmentsScreenState(
        filterContext = get(),
        addCipherFilter = get(),
        confirmationRouteFactory = get(),
        getCipherFilters = get(),
        getAccounts = get(),
        getProfiles = get(),
        getCiphers = get(),
        getFolders = get(),
        getTags = get(),
        getCollections = get(),
        getOrganizations = get(),
        downloadRepository = get(),
        downloadManager = get(),
        downloadAttachment = get(),
        removeAttachment = get(),
        attachmentOffline = AttachmentOffline(get(), get(), get(), get(), get()),
        canPreviewAttachment = get(),
        attachmentPreviewRouteFactory = get(),
        vaultViewRouteFactory = get(),
    )
}

private data class CipherWithAttachment(
    val cipher: DSecret,
    val attachment: DSecret.Attachment.Remote,
)

private data class ItemCipher(
    val item: AttachmentItem,
    val cipher: DSecret,
    val attachment: DSecret.Attachment.Remote,
)

private data class FilteredList<T>(
    val count: Int,
    val list: List<T>,
    val filterConfig: FilterHolder? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
fun produceAttachmentsScreenState(
    filterContext: CipherFilterContext,
    addCipherFilter: AddCipherFilter,
    confirmationRouteFactory: ConfirmationRouteFactory,
    getCipherFilters: GetCipherFilters,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getCiphers: GetCiphers,
    getFolders: GetFolders,
    getTags: GetTags,
    getCollections: GetCollections,
    getOrganizations: GetOrganizations,
    downloadRepository: DownloadRepository,
    downloadManager: DownloadManager,
    downloadAttachment: DownloadAttachment,
    removeAttachment: RemoveAttachment,
    attachmentOffline: AttachmentOffline,
    canPreviewAttachment: CanPreviewAttachment,
    attachmentPreviewRouteFactory: AttachmentPreviewRouteFactory,
    vaultViewRouteFactory: VaultViewRouteFactory,
): Loadable<AttachmentsState> = produceScreenState(
    key = "attachments",
    args = arrayOf(
        getCiphers,
    ),
    initial = Loadable.Loading,
) {
    attachmentsScreenStateProducer(
        filterContext = filterContext,
        addCipherFilter = addCipherFilter,
        confirmationRouteFactory = confirmationRouteFactory,
        getCipherFilters = getCipherFilters,
        getAccounts = getAccounts,
        getProfiles = getProfiles,
        getCiphers = getCiphers,
        getFolders = getFolders,
        getTags = getTags,
        getCollections = getCollections,
        getOrganizations = getOrganizations,
        downloadRepository = downloadRepository,
        downloadManager = downloadManager,
        downloadAttachment = downloadAttachment,
        removeAttachment = removeAttachment,
        attachmentOffline = attachmentOffline,
        canPreviewAttachment = canPreviewAttachment,
        attachmentPreviewRouteFactory = attachmentPreviewRouteFactory,
        vaultViewRouteFactory = vaultViewRouteFactory,
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
suspend fun RememberStateFlowScope.attachmentsScreenStateProducer(
    filterContext: CipherFilterContext,
    addCipherFilter: AddCipherFilter,
    confirmationRouteFactory: ConfirmationRouteFactory,
    getCipherFilters: GetCipherFilters,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getCiphers: GetCiphers,
    getFolders: GetFolders,
    getTags: GetTags,
    getCollections: GetCollections,
    getOrganizations: GetOrganizations,
    downloadRepository: DownloadRepository,
    downloadManager: DownloadManager,
    downloadAttachment: DownloadAttachment,
    removeAttachment: RemoveAttachment,
    attachmentOffline: AttachmentOffline,
    canPreviewAttachment: CanPreviewAttachment,
    attachmentPreviewRouteFactory: AttachmentPreviewRouteFactory,
    vaultViewRouteFactory: VaultViewRouteFactory,
): Flow<Loadable<AttachmentsState>> {
    val selectionHandle = selectionHandle("selection")

    val filterResult = createFilter(addCipherFilter, confirmationRouteFactory)

    val ciphersFlow = getCiphers()
    val offlineAllFlow = attachmentOfflineAllFlow(attachmentOffline)

    val ciphersByAttachmentRefFlow = ciphersFlow
        .map { ciphers ->
            ciphers
                .asSequence()
                .flatMap { cipher ->
                    cipher
                        .attachments
                        .asSequence()
                        .mapNotNull { it as? DSecret.Attachment.Remote }
                        .map { attachment ->
                            val model = CipherWithAttachment(
                                cipher = cipher,
                                attachment = attachment,
                            )
                            val tag = DownloadInfoEntity.AttachmentDownloadTag(
                                localCipherId = cipher.id,
                                remoteCipherId = cipher.service.remote?.id,
                                attachmentId = attachment.id,
                            )
                            tag to model
                        }
                }
                .associate { it }
        }
        .shareInScreenScope()

    val itemsRawFlow = downloadRepository
        // get a list of all known tags
        .get()
        .map {
            it
                .asSequence()
                .map {
                    DownloadInfoEntity.AttachmentDownloadTag(
                        localCipherId = it.localCipherId,
                        remoteCipherId = it.remoteCipherId,
                        attachmentId = it.attachmentId,
                    )
                }
                .toSet()
        }
        .distinctUntilChanged()
        // filter it by being available offline
        .flatMapLatest { refs ->
            refs
                .map { ref ->
                    ciphersByAttachmentRefFlow
                        .map { state -> state[ref] }
                        .distinctUntilChanged()
                        .flatMapLatest { cipherWithAttachment ->
                            cipherWithAttachment
                                ?: return@flatMapLatest flowOf(null)

                            val attachment = cipherWithAttachment.attachment
                            val cipher = cipherWithAttachment.cipher

                            val downloadIo = kotlin.run {
                                val request = DownloadAttachmentRequest.ByLocalCipherAttachment(
                                    cipher = cipher,
                                    attachment = attachment,
                                )
                                downloadAttachment(listOf(request))
                            }
                            val removeIo = kotlin.run {
                                val request = RemoveAttachmentRequest.ByLocalCipherAttachment(
                                    cipher = cipher,
                                    attachment = attachment,
                                )
                                removeAttachment(listOf(request))
                            }
                            val verify = createElevatedAccessVerify(
                                required = cipher.reprompt,
                            )
                            flow<ItemCipher> {
                                coroutineScope {
                                    val actualItem = createAttachmentItem(
                                        selectionHandle = selectionHandle,
                                        vaultViewRouteFactory = vaultViewRouteFactory,
                                        tag = ref,
                                        sharingScope = this,
                                        attachment = attachment,
                                        launchViewCipherData = LaunchViewCipherData(
                                            accountId = cipher.accountId,
                                            cipherId = cipher.id,
                                        ),
                                        downloadManager = downloadManager,
                                        canPreviewAttachment = canPreviewAttachment,
                                        attachmentPreviewRouteFactory = attachmentPreviewRouteFactory,
                                        downloadIo = downloadIo,
                                        removeIo = removeIo,
                                        verify = verify,
                                        offline = attachmentOffline,
                                        offlineAll = offlineAllFlow,
                                    )
                                    val wrapperItem = ItemCipher(
                                        item = actualItem,
                                        cipher = cipher,
                                        attachment = attachment,
                                    )
                                    emit(wrapperItem)
                                    awaitCancellation()
                                }
                            }
                        }
                }
                .foldAsList()
                .map { list ->
                    list
                        .filterNotNull()
                        .sortedWith(StringComparatorIgnoreCase { it.item.name })
                }
        }
        .shareInScreenScope()

    selectionHandle.removeMissingSelection(
        scope = screenScope,
        itemsFlow = itemsRawFlow,
    ) { it.attachment.id }

    val itemsFilteredFlow = itemsRawFlow
        .map { attachments ->
            FilteredList(
                count = attachments.size,
                list = attachments,
            )
        }
        .combine(
            flow = filterResult.filterFlow,
        ) { state, filterConfig ->
            // Fast path: if the there are no filters, then
            // just return original list of items.
            if (filterConfig.state.isEmpty()) {
                return@combine state.copy(
                    filterConfig = filterConfig,
                )
            }

            val filteredAllItems = state
                .list
                .run {
                    val ciphers = map { it.cipher }
                    val predicate = filterConfig.filter.prepare(filterContext, ciphers)
                    filter { predicate(it.cipher) }
                }
            state.copy(
                list = filteredAllItems,
                filterConfig = filterConfig,
            )
        }
        .shareInScreenScope()

    val selectionFlow = combine(
        itemsRawFlow,
        itemsFilteredFlow,
        selectionHandle.idsFlow,
    ) { items, visibleItems, selectedCipherIds ->
        val selectedItems = items
            .filter { it.attachment.id in selectedCipherIds }
        // Select all must only add the items that pass
        // the active filter, the ones a user can see.
        val visibleIds = visibleItems.list
            .asSequence()
            .map { it.attachment.id }
            .toSet()
        visibleIds to selectedItems
    }
        .flatMapLatest { (visibleIds, selectedItems) ->
            selectedItems
                .map { item ->
                    item.item.statusState
                        .map { attachmentStatus ->
                            item to FooStatus.of(
                                attachmentStatus = attachmentStatus,
                            )
                        }
                        .distinctUntilChanged()
                }
                .foldAsList()
                .map { visibleIds to it }
        }
        .map { (visibleIds, selectedPairs) ->
            if (selectedPairs.isEmpty()) {
                return@map null
            }

            val selectedItemsAllDownloaded = selectedPairs
                .all { it.second is FooStatus.Downloaded }
            val selectedItemsAllCancelable = selectedPairs
                .all {
                    val status = it.second
                    status is FooStatus.Loading ||
                            status is FooStatus.Failed
                }
            val selectedItemsAllDownloadable = selectedPairs
                .all {
                    val status = it.second
                    status is FooStatus.None ||
                            status is FooStatus.Failed
                }

            val downloadIo by lazy {
                val requests = selectedPairs
                    .map { (i, _) ->
                        DownloadAttachmentRequest.ByLocalCipherAttachment(
                            cipher = i.cipher,
                            attachment = i.attachment,
                        )
                    }
                downloadAttachment(requests)
            }
            val removeIo by lazy {
                val requests = selectedPairs
                    .map { (i, _) ->
                        RemoveAttachmentRequest.ByLocalCipherAttachment(
                            cipher = i.cipher,
                            attachment = i.attachment,
                        )
                    }
                removeAttachment(requests)
            }

            val actions = mutableListOf<FlatItemAction>()
            if (selectedItemsAllCancelable) {
                actions += FlatItemAction(
                    id = "attachments.selection.cancel",
                    leading = icon(Icons.Outlined.Cancel),
                    title = Res.string.cancel.wrap(),
                    onClick = {
                        removeIo.launchIn(appScope)
                    },
                )
            }
            if (selectedItemsAllDownloadable) {
                actions += FlatItemAction(
                    id = "attachments.selection.download",
                    leading = icon(Icons.Outlined.Download),
                    title = Res.string.download.wrap(),
                    onClick = {
                        downloadIo.launchIn(appScope)
                    },
                )
            }
            if (selectedItemsAllDownloaded) {
                val title = if (selectedPairs.size > 1) {
                    Res.string.file_action_delete_local_many_title.wrap()
                } else {
                    Res.string.file_action_delete_local_title.wrap()
                }
                actions += FlatItemAction(
                    id = "attachments.selection.deleteLocal",
                    leading = icon(Icons.Outlined.Delete),
                    title = title,
                    danger = true,
                    onClick = {
                        removeIo.launchIn(appScope)
                    },
                )
            }

            val selectedIds = selectedPairs
                .asSequence()
                .map { (i, _) -> i.attachment.id }
                .toSet()
            Selection(
                count = selectedPairs.size,
                actions = actions.toPersistentList(),
                onSelectAll = if (!selectedIds.containsAll(visibleIds)) {
                    selectionHandle::setSelection
                        .partially1(selectedIds + visibleIds)
                } else {
                    null
                },
                onClear = selectionHandle::clearSelection,
                items = {
                    selectedPairs
                        .map { (i, _) ->
                            SelectionItem(
                                key = i.attachment.id,
                                title = i.item.name,
                                text = i.item.size,
                            )
                        }
                        .toPersistentList()
                },
                onDeselect = selectionHandle::deselect,
            )
        }

    val filterListFlow = createFilterItemsFlow(
        getCipherFilters = getCipherFilters,
        outputGetter = { it.cipher },
        outputFlow = itemsFilteredFlow
            .map { it.list },
        accountGetter = ::identity,
        accountFlow = getAccounts(),
        profileFlow = getProfiles(),
        cipherGetter = ::identity,
        cipherFlow = ciphersFlow,
        folderGetter = ::identity,
        folderFlow = getFolders(),
        tagGetter = ::identity,
        tagFlow = getTags(),
        collectionGetter = ::identity,
        collectionFlow = getCollections(),
        organizationGetter = ::identity,
        organizationFlow = getOrganizations(),
        input = filterResult,
        params = FilterParams(
            section = FilterParams.Section(
                type = false,
                misc = false,
            ),
        ),
    )
        .stateIn(screenScope, SharingStarted.WhileSubscribed(), OurFilterResult())

    val itemsFlow = itemsFilteredFlow
        .map { state ->
            val decorator: ItemDecorator<AttachmentsState.Item, AttachmentItem> =
                when {
                    state.list.size >= AlphabeticalSortMinItemsSize ->
                        ItemDecoratorTitle(
                            selector = { it.name },
                            factory = { id, text ->
                                AttachmentsState.Item.Section(
                                    key = id,
                                    name = text,
                                )
                            },
                        )

                    else ->
                        ItemDecoratorNone
                                as ItemDecorator<AttachmentsState.Item, AttachmentItem>
                }

            val sectionIds = mutableSetOf<String>()
            val out = mutableListOf<AttachmentsState.Item>()
            state.list.forEach { item ->
                val section = decorator.getOrNull(item.item)
                // Some weird combinations of items might lead to
                // duplicate # being used.
                if (section != null) {
                    if (section.key !in sectionIds) {
                        sectionIds += section.key
                        out += section
                    } else {
                        val sections = sectionIds
                            .joinToString()

                        val msg =
                            "Duplicate sections prevented @ AttachmentList: $sections, [${section.key}]"
                        val exception = RuntimeException(msg)
                        recordException(exception)
                    }
                }

                val wrappedItem = AttachmentsState.Item.Attachment(
                    key = item.item.key,
                    item = item.item,
                )
                out += wrappedItem
            }
            FilteredList(
                count = state.list.size,
                list = out,
                filterConfig = state.filterConfig,
            )
        }
        .map {
            it.list
        }
        .mapListShape()

    val state = combine(
        itemsFlow,
        selectionFlow,
        filterListFlow,
    ) { items, selection, filterState ->
        val state = AttachmentsState(
            filter = AttachmentsState.Filter(
                items = filterState.items,
                onClear = filterState.onClear,
                onSave = filterState.onSave,
            ),
            stats = AttachmentsState.Stats(
                totalAttachments = 0,
                totalSize = "12",
            ),
            selection = selection,
            items = items,
        )
        Loadable.Ok(state)
    }
    return state
}

private fun itemKeyForAttachment(key: String) = "attachment.$key"

sealed interface FooStatus {
    companion object {
        fun of(attachmentStatus: AttachmentItem.Status) = when (attachmentStatus) {
            is AttachmentItem.Status.None -> None
            is AttachmentItem.Status.Loading -> Loading
            is AttachmentItem.Status.Failed -> Failed
            is AttachmentItem.Status.PendingUpload -> PendingUpload
            is AttachmentItem.Status.Downloaded ->
                Downloaded(
                    localUrl = attachmentStatus.localUrl,
                )
        }
    }

    data object None : FooStatus

    data object Loading : FooStatus

    data object Failed : FooStatus

    data object PendingUpload : FooStatus

    data class Downloaded(
        val localUrl: String,
    ) : FooStatus
}

private fun offlineActions(
    offline: AttachmentOfflineActions,
    perform: (IO<Unit>) -> Unit,
): List<ContextItem> = buildContextItems {
    // The setting keeps this attachment offline, so
    // the user cannot pin or unpin it by hand.
    if (!offline.byAll) {
        this += when (offline.status) {
            is OfflineAttachmentStatus.None -> FlatItemAction(
                id = "attachment.makeAvailableOffline",
                leading = icon(Icons.Outlined.DownloadForOffline),
                title = Res.string.file_action_make_available_offline_title.wrap(),
                onClick = {
                    perform(offline.pin)
                },
            )

            else -> FlatItemAction(
                id = "attachment.removeOfflineCopy",
                leading = icon(Icons.Outlined.FileDownloadOff),
                title = Res.string.file_action_remove_offline_copy_title.wrap(),
                onClick = {
                    perform(offline.unpin)
                },
            )
        }
    }
    // Keyguard stops trying by itself after a few
    // attempts, the user can always try again.
    if (offline.status is OfflineAttachmentStatus.Failed) {
        this += FlatItemAction(
            id = "attachment.retryOffline",
            leading = icon(Icons.Outlined.Refresh),
            title = Res.string.retry.wrap(),
            onClick = {
                perform(offline.retry)
            },
        )
    }
}

data class LaunchViewCipherData(
    val accountId: String,
    val cipherId: String,
)

fun foo(
    translatorScope: TranslatorScope,
    vaultViewRouteFactory: VaultViewRouteFactory,
    fileName: String,
    status: FooStatus,
    launchViewCipherData: LaunchViewCipherData?,
    previewRoute: Route? = null,
    downloadIo: IO<Unit>,
    removeIo: IO<Unit>,
    // The offline copy of a synced attachment, `null` if
    // the attachment can not have one.
    offline: AttachmentOfflineActions? = null,
    navigate: (NavigationIntent) -> Unit,
): List<ContextItem> {
    fun perform(io: IO<Unit>) {
        io
            .attempt()
            .launchIn(GlobalScope)
    }

    fun performDownload() = perform(downloadIo)

    fun performRemove() = perform(removeIo)

    return buildContextItems {
        section {
            if (previewRoute != null) {
                this += FlatItemAction(
                    id = "attachment.preview",
                    leading = icon(Icons.Outlined.Visibility),
                    trailing = {
                        ChevronIcon()
                    },
                    title = Res.string.file_action_preview_title.wrap(),
                    onClick = {
                        val intent = NavigationIntent.NavigateToRoute(
                            route = previewRoute,
                        )
                        navigate(intent)
                    },
                    type = FlatItemAction.Type.VIEW,
                )
            }

            when (status) {
                is FooStatus.None -> {
                    this += FlatItemAction(
                        id = "attachment.download",
                        icon = Icons.Outlined.Download,
                        title = Res.string.download.wrap(),
                        onClick = ::performDownload,
                        type = FlatItemAction.Type.DOWNLOAD,
                    )
                }

                is FooStatus.Loading -> {
                    this += FlatItemAction(
                        id = "attachment.cancelDownload",
                        leading = icon(Icons.Outlined.Cancel),
                        title = Res.string.cancel.wrap(),
                        onClick = ::performRemove,
                    )
                }

                is FooStatus.Failed -> {
                    this += FlatItemAction(
                        id = "attachment.cancelFailedDownload",
                        leading = icon(Icons.Outlined.Cancel),
                        title = Res.string.cancel.wrap(),
                        onClick = ::performRemove,
                    )
                    this += FlatItemAction(
                        id = "attachment.retryDownload",
                        leading = icon(Icons.Outlined.Refresh),
                        title = Res.string.download.wrap(),
                        onClick = ::performDownload,
                        type = FlatItemAction.Type.DOWNLOAD,
                    )
                }

                is FooStatus.PendingUpload -> {
                    // No actions
                }

                is FooStatus.Downloaded -> {
                    val fileUrl = status.localUrl
                    this += FlatItemAction(
                        id = "attachment.openWith",
                        leading = icon(Icons.Outlined.FileOpen),
                        trailing = {
                            ChevronIcon()
                        },
                        title = Res.string.file_action_open_with_title.wrap(),
                        onClick = {
                            val intent = NavigationIntent.NavigateToPreview(
                                uri = fileUrl,
                                fileName = fileName,
                            )
                            navigate(intent)
                        },
                        type = FlatItemAction.Type.VIEW,
                    )
                    if (CurrentPlatform is Platform.Desktop) {
                        this += FlatItemAction(
                            id = "attachment.openInFileManager",
                            leading = iconSmall(Icons.Outlined.FileOpen, Icons.Outlined.FolderOpen),
                            trailing = {
                                ChevronIcon()
                            },
                            title = Res.string.file_action_open_in_file_manager_title.wrap(),
                            onClick = {
                                val intent = NavigationIntent.NavigateToPreviewInFileManager(
                                    uri = fileUrl,
                                    fileName = fileName,
                                )
                                navigate(intent)
                            },
                        )
                    }
                    if (CurrentPlatform is Platform.Mobile) {
                        this += FlatItemAction(
                            id = "attachment.sendWith",
                            leading = icon(Icons.AutoMirrored.Outlined.Send),
                            trailing = {
                                ChevronIcon()
                            },
                            title = Res.string.file_action_send_with_title.wrap(),
                            onClick = {
                                val intent = NavigationIntent.NavigateToSend(
                                    uri = fileUrl,
                                    fileName = fileName,
                                )
                                navigate(intent)
                            },
                        )
                    }
                    this += FlatItemAction(
                        id = "attachment.deleteLocal",
                        leading = icon(Icons.Outlined.Delete),
                        title = Res.string.file_action_delete_local_title.wrap(),
                        danger = true,
                        onClick = ::performRemove,
                    )
                }
            }
        }
        if (offline != null) {
            section {
                this += offlineActions(
                    offline = offline,
                    perform = ::perform,
                )
            }
        }
        if (launchViewCipherData != null) {
            section {
                this += FlatItemAction(
                    id = "attachment.viewCipher",
                    leading = icon(Icons.AutoMirrored.Outlined.OpenInNew),
                    trailing = {
                        ChevronIcon()
                    },
                    title = Res.string.file_action_view_cipher_title.wrap(),
                    onClick = {
                        val route = VaultViewRoute(
                            itemId = launchViewCipherData.cipherId,
                            accountId = launchViewCipherData.accountId,
                        )
                        val intent = NavigationIntent.NavigateToRoute(
                            route = route,
                        )
                        navigate(intent)
                    },
                )
            }
        }
    }
}
