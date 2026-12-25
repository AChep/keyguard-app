package com.artemchep.keyguard.feature.duplicates.list

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Merge
import androidx.compose.runtime.Composable
import arrow.core.partially1
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AccentColors
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.CipherFilterContext
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSecretDuplicateGroup
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.canDelete
import com.artemchep.keyguard.common.model.canEdit
import com.artemchep.keyguard.common.model.getShapeState
import com.artemchep.keyguard.common.model.isWatchtowerEligible
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.usecase.CipherDuplicatesCheck
import com.artemchep.keyguard.common.usecase.CipherMerge
import com.artemchep.keyguard.common.usecase.CipherToolbox
import com.artemchep.keyguard.common.usecase.GetAppIcons
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetConcealFields
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetTotpCode
import com.artemchep.keyguard.common.usecase.GetWebsiteIcons
import com.artemchep.keyguard.common.usecase.filterHiddenProfiles
import com.artemchep.keyguard.common.util.StringComparatorIgnoreCase
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.attachments.SelectableItemState
import com.artemchep.keyguard.feature.attachments.SelectableItemStateRaw
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.createElevatedAccessVerify
import com.artemchep.keyguard.feature.duplicates.DuplicatesRoute
import com.artemchep.keyguard.feature.generator.history.mapLatestScoped
import com.artemchep.keyguard.feature.home.vault.add.hasGenericEditor
import com.artemchep.keyguard.feature.home.vault.model.VaultItem2
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRoute
import com.artemchep.keyguard.feature.home.vault.screen.toVaultItemPresentation
import com.artemchep.keyguard.feature.home.vault.screen.toVaultListItem
import com.artemchep.keyguard.feature.home.vault.screen.verify
import com.artemchep.keyguard.feature.home.vault.search.sort.AlphabeticalSort
import com.artemchep.keyguard.feature.home.vault.util.cipherArchiveAction
import com.artemchep.keyguard.feature.home.vault.util.cipherChangeNameAction
import com.artemchep.keyguard.feature.home.vault.util.cipherChangePasswordAction
import com.artemchep.keyguard.feature.home.vault.util.cipherChangeTagsAction
import com.artemchep.keyguard.feature.home.vault.util.cipherCopyToAction
import com.artemchep.keyguard.feature.home.vault.util.cipherDeleteAction
import com.artemchep.keyguard.feature.home.vault.util.cipherDisableConfirmAccessAction
import com.artemchep.keyguard.feature.home.vault.util.cipherEditAction
import com.artemchep.keyguard.feature.home.vault.util.cipherEnableConfirmAccessAction
import com.artemchep.keyguard.feature.home.vault.util.cipherExportAction
import com.artemchep.keyguard.feature.home.vault.util.cipherMergeInto
import com.artemchep.keyguard.feature.home.vault.util.cipherMergeIntoAction
import com.artemchep.keyguard.feature.home.vault.util.cipherMoveToFolderAction
import com.artemchep.keyguard.feature.home.vault.util.cipherRestoreAction
import com.artemchep.keyguard.feature.home.vault.util.cipherSendAction
import com.artemchep.keyguard.feature.home.vault.util.cipherTrashAction
import com.artemchep.keyguard.feature.home.vault.util.cipherUnarchiveAction
import com.artemchep.keyguard.feature.home.vault.util.cipherViewPasswordHistoryAction
import com.artemchep.keyguard.feature.home.vault.util.cipherWatchtowerAlerts
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.Selection
import com.artemchep.keyguard.ui.icons.KeyguardFavourite
import com.artemchep.keyguard.ui.icons.KeyguardFavouriteOutline
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.selection.SelectionHandle
import com.artemchep.keyguard.ui.selection.SelectionItem
import com.artemchep.keyguard.ui.selection.deselect
import com.artemchep.keyguard.ui.selection.selectionHandle
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.koin.compose.currentKoinScope

private data class ConfigMapper(
    val concealFields: Boolean,
    val appIcons: Boolean,
    val websiteIcons: Boolean,
    val canWrite: Boolean,
)

private data class SelectionData(
    val ids: Set<String>,
    val group: String,
)

@Composable
fun produceDuplicatesListState(
    args: DuplicatesRoute.Args,
) = with(currentKoinScope()) {
    produceDuplicatesListState(
        filterContext = get(),
        args = args,
        clipboardService = get(),
        getTotpCode = get(),
        getConcealFields = get(),
        getAppIcons = get(),
        getWebsiteIcons = get(),
        getOrganizations = get(),
        getCollections = get(),
        getCiphers = get(),
        getProfiles = get(),
        getCanWrite = get(),
        cipherToolbox = get(),
        cipherDuplicatesCheck = get(),
        confirmationRouteFactory = get(),
    )
}

@Composable
fun produceDuplicatesListState(
    filterContext: CipherFilterContext,
    args: DuplicatesRoute.Args,
    clipboardService: ClipboardService,
    getTotpCode: GetTotpCode,
    getConcealFields: GetConcealFields,
    getAppIcons: GetAppIcons,
    getWebsiteIcons: GetWebsiteIcons,
    getOrganizations: GetOrganizations,
    getCollections: GetCollections,
    getCiphers: GetCiphers,
    getProfiles: GetProfiles,
    getCanWrite: GetCanWrite,
    cipherToolbox: CipherToolbox,
    cipherDuplicatesCheck: CipherDuplicatesCheck,
    confirmationRouteFactory: ConfirmationRouteFactory,
): Loadable<DuplicatesListState> = produceScreenState(
    key = "duplicates_list",
    initial = Loadable.Loading,
    args = arrayOf(
        getOrganizations,
        getCiphers,
        cipherDuplicatesCheck,
    ),
) {
    duplicatesListStateProducer(
        filterContext = filterContext,
        args = args,
        clipboardService = clipboardService,
        getTotpCode = getTotpCode,
        getConcealFields = getConcealFields,
        getAppIcons = getAppIcons,
        getWebsiteIcons = getWebsiteIcons,
        getOrganizations = getOrganizations,
        getCollections = getCollections,
        getCiphers = getCiphers,
        getProfiles = getProfiles,
        getCanWrite = getCanWrite,
        cipherToolbox = cipherToolbox,
        cipherDuplicatesCheck = cipherDuplicatesCheck,
        confirmationRouteFactory = confirmationRouteFactory,
    )
}

suspend fun RememberStateFlowScope.duplicatesListStateProducer(
    filterContext: CipherFilterContext,
    args: DuplicatesRoute.Args,
    clipboardService: ClipboardService,
    getTotpCode: GetTotpCode,
    getConcealFields: GetConcealFields,
    getAppIcons: GetAppIcons,
    getWebsiteIcons: GetWebsiteIcons,
    getOrganizations: GetOrganizations,
    getCollections: GetCollections,
    getCiphers: GetCiphers,
    getProfiles: GetProfiles,
    getCanWrite: GetCanWrite,
    cipherToolbox: CipherToolbox,
    cipherDuplicatesCheck: CipherDuplicatesCheck,
    confirmationRouteFactory: ConfirmationRouteFactory,
): Flow<Loadable<DuplicatesListState>> {
    val copy = copier()
    val sensitivitySink = mutablePersistedFlow("sensitivity") {
        CipherDuplicatesCheck.Sensitivity.NORMAL
    }
    val itemSink = mutablePersistedFlow("item") { "" }
    val selectionHandle = selectionHandle("selection")
    val selectionGroupSink = mutablePersistedFlow("selection_group_id") {
        ""
    }
    val selectionFlow = combine(
        selectionGroupSink,
        selectionHandle.idsFlow,
    ) { group, ids ->
        SelectionData(
            group = group,
            ids = ids,
        )
    }

    fun onClickCipher(
        cipher: DSecret,
    ) {
        val route = VaultViewRoute(
            itemId = cipher.id,
            accountId = cipher.accountId,
        )
        val intent = NavigationIntent.Composite(
            listOf(
                NavigationIntent.PopById(DuplicatesRoute.ROUTER_NAME),
                NavigationIntent.NavigateToRoute(route),
            ),
        )
        navigate(intent)
    }

    fun onLongClickCipher(
        group: DSecretDuplicateGroup,
        cipher: DSecret,
    ) {
        val canToggle = selectionGroupSink.value == group.id ||
                selectionHandle.idsFlow.value.isEmpty()
        if (canToggle) {
            selectionGroupSink.value = group.id
            selectionHandle.toggleSelection(cipher.id)
        }
    }

    val configFlow = combine(
        getConcealFields(),
        getAppIcons(),
        getWebsiteIcons(),
        getCanWrite(),
    ) { concealFields, appIcons, websiteIcons, canWrite ->
        ConfigMapper(
            concealFields = concealFields,
            appIcons = appIcons,
            websiteIcons = websiteIcons,
            canWrite = canWrite,
        )
    }.distinctUntilChanged()

    val organizationsByIdFlow = getOrganizations()
        .map { organizations ->
            organizations
                .associateBy { it.id }
        }

    val ciphersComparator = Comparator<DSecret> { a, b ->
        var r = AlphabeticalSort.compareStr(a.name, b.name)
        if (r == 0) r = a.id.compareTo(b.id)
        r
    }
    val ciphersRawFlow = filterHiddenProfiles(
        getProfiles = getProfiles,
        getCiphers = getCiphers,
        filter = args.filter,
    )
    val ciphersFlow = ciphersRawFlow
        .map { ciphers ->
            ciphers
                .filter { it.isWatchtowerEligible }
                .run {
                    val filter = args.filter
                    if (filter != null) {
                        val predicate = filter.prepare(filterContext, ciphers)
                        filter(predicate)
                    } else {
                        this
                    }
                }
        }
        .shareInScreenScope()
    val groupsFlow = ciphersFlow
        .combine(sensitivitySink) { ciphers, sensitivity ->
            val groups =
                cipherDuplicatesCheck.invoke(ciphers, sensitivity)
            groups
                .map { group ->
                    val groupedCiphers = group.ciphers
                        .sortedWith(ciphersComparator)
                    group.copy(ciphers = groupedCiphers)
                }
                .sortedByDescending { it.accuracy }
        }
    val itemsFlow = combine(
        groupsFlow,
        organizationsByIdFlow,
        configFlow,
    ) { groups, organizationsById, cfg -> Triple(groups, organizationsById, cfg) }
        .mapLatestScoped { (groups, organizationsById, cfg) ->
            val totalItemsCount = groups.sumOf { it.ciphers.size }
            groups
                .flatMapIndexed { index: Int, group ->
                    val groupedItems = group
                        .ciphers
                        .map { cipher ->
                            val selectableFlow = selectionFlow
                                .map { data ->
                                    val matchesGroupId = data.group == group.id
                                    SelectableItemStateRaw(
                                        selecting = matchesGroupId && data.ids.isNotEmpty(),
                                        selected = matchesGroupId && cipher.id in data.ids,
                                        canSelect = matchesGroupId || data.ids.isEmpty(),
                                    )
                                }
                                .distinctUntilChanged()
                                .map { raw ->
                                    val toggle = ::onLongClickCipher
                                        .partially1(group)
                                        .partially1(cipher)
                                    val onClick = toggle.takeIf { raw.selecting }
                                    val onLongClick = toggle
                                        .takeIf { !raw.selecting && raw.canSelect }
                                    SelectableItemState(
                                        selecting = raw.selecting,
                                        selected = raw.selected,
                                        can = raw.canSelect,
                                        onClick = onClick,
                                        onLongClick = onLongClick,
                                    )
                                }
                            val openedStateFlow = itemSink
                                .map {
                                    val isOpened = it == cipher.id
                                    VaultItem2.Item.OpenedState(isOpened)
                                }
                            val sharing = SharingStarted.WhileSubscribed(1000L)
                            val localStateFlow = combine(
                                selectableFlow,
                                openedStateFlow,
                            ) { selectableState, openedState ->
                                VaultItem2.Item.LocalState(
                                    openedState,
                                    selectableState,
                                )
                            }.persistingStateIn(this, sharing)
                            val item = cipher.toVaultListItem(
                                groupId = group.id,
                                copy = copy,
                                translator = this@duplicatesListStateProducer,
                                getTotpCode = getTotpCode,
                                concealFields = cfg.concealFields,
                                appIcons = cfg.appIcons,
                                websiteIcons = cfg.websiteIcons,
                                organizationsById = organizationsById,
                                localStateFlow = localStateFlow,
                                onClick = {
                                    VaultItem2.Item.Action.Go(
                                        onClick = ::onClickCipher
                                            .partially1(cipher),
                                    )
                                },
                                onClickAttachment = {
                                    null
                                },
                                onClickPasskey = {
                                    null
                                },
                                onClickPassword = {
                                    null
                                },
                            )
                            item
                        }
                    val allItems = mutableListOf<VaultItem2>()
                    if (index > 0) {
                        allItems += VaultItem2.Section(
                            id = group.id,
                        )
                    }
                    val mergeButton = createMergeButtonOrNull(
                        group = group,
                        ciphers = groupedItems
                            .map { it.source },
                        cipherMerge = cipherToolbox.cipherMerge,
                        canWrite = cfg.canWrite,
                    )
                    // The merge button closes the group.
                    val shapeMask = if (mergeButton != null) ShapeState.START else ShapeState.ALL
                    allItems += groupedItems
                        .mapIndexed { index, item ->
                            val shapeState = getShapeState(
                                list = groupedItems,
                                index = index,
                                predicate = { _, _ -> true },
                            ) and shapeMask
                            item.withShape(shapeState)
                        }
                    allItems += listOfNotNull(mergeButton)
                    allItems
                }
        }

    val selectionStateFlow = createCipherSelectionFlow(
        selectionHandle = selectionHandle,
        ciphersFlow = ciphersFlow,
        collectionsFlow = getCollections(),
        canWriteFlow = getCanWrite(),
        confirmationRouteFactory = confirmationRouteFactory,
        toolbox = cipherToolbox,
        appIconsFlow = getAppIcons(),
        websiteIconsFlow = getWebsiteIcons(),
    )
        .persistingStateIn(this, SharingStarted.WhileSubscribed())

    return itemsFlow
        .combine(sensitivitySink) { items, sensitivity ->
            val state = DuplicatesListState(
                onSelected = { key ->
                    itemSink.value = key.orEmpty()
                },
                items = items,
                sensitivity = sensitivity,
                sensitivities = CipherDuplicatesCheck.Sensitivity
                    .entries
                    .map { s ->
                        FlatItemAction(
                            id = "duplicates.sensitivity.${s.name}",
                            title = s.title.wrap(),
                            onClick = {
                                sensitivitySink.value = s
                            },
                        )
                    },
                selectionStateFlow = selectionStateFlow,
            )
            Loadable.Ok(state)
        }
}

private suspend fun RememberStateFlowScope.createMergeButtonOrNull(
    group: DSecretDuplicateGroup,
    ciphers: List<DSecret>,
    cipherMerge: CipherMerge,
    canWrite: Boolean,
): VaultItem2.Button? {
    if (!canWrite || ciphers.any { !it.type.hasGenericEditor() }) {
        return null
    }

    val verify = createElevatedAccessVerify(
        required = ciphers.any { it.reprompt },
    )
    return VaultItem2.Button(
        id = "merge." + group.id,
        title = translate(Res.string.ciphers_action_merge_title),
        shapeState = ShapeState.END,
        leading = icon(Icons.Outlined.Merge, Icons.Outlined.Add),
        onClick = {
            val block = {
                cipherMergeInto(
                    cipherMerge = cipherMerge,
                    ciphers = ciphers,
                )
            }
            if (verify != null) {
                verify(block)
            } else {
                block()
            }
        },
    )
}

fun RememberStateFlowScope.createCipherSelectionFlow(
    selectionHandle: SelectionHandle,
    ciphersFlow: Flow<List<DSecret>>,
    collectionsFlow: Flow<List<DCollection>>,
    canWriteFlow: Flow<Boolean>,
    confirmationRouteFactory: ConfirmationRouteFactory,
    //
    toolbox: CipherToolbox,
    appIconsFlow: Flow<Boolean>,
    websiteIconsFlow: Flow<Boolean>,
) = selectionHandle.idsFlow.flatMapLatest { selectedCipherIds ->
    if (selectedCipherIds.isEmpty()) {
        return@flatMapLatest flowOf<Selection?>(null)
    }

    createCipherSelectionFlow(
        selectionHandle = selectionHandle,
        ciphersFlow = ciphersFlow,
        collectionsFlow = collectionsFlow,
        canWriteFlow = canWriteFlow,
        confirmationRouteFactory = confirmationRouteFactory,
        toolbox = toolbox,
        appIconsFlow = appIconsFlow,
        websiteIconsFlow = websiteIconsFlow,
        selectedCipherIds = selectedCipherIds,
    )
}

private fun RememberStateFlowScope.createCipherSelectionFlow(
    selectionHandle: SelectionHandle,
    ciphersFlow: Flow<List<DSecret>>,
    collectionsFlow: Flow<List<DCollection>>,
    canWriteFlow: Flow<Boolean>,
    confirmationRouteFactory: ConfirmationRouteFactory,
    toolbox: CipherToolbox,
    appIconsFlow: Flow<Boolean>,
    websiteIconsFlow: Flow<Boolean>,
    selectedCipherIds: Set<String>,
) = combine(
    ciphersFlow,
    collectionsFlow,
    canWriteFlow,
    appIconsFlow,
    websiteIconsFlow,
) { ciphers, collections, canWrite, appIcons, websiteIcons ->
    val selectedCiphers = ciphers
        .filter { it.id in selectedCipherIds }
    val existingSelectedCipherIds = selectedCiphers
        .mapTo(mutableSetOf()) { it.id }
    selectionHandle.deselect(selectedCipherIds - existingSelectedCipherIds)
    if (selectedCiphers.isEmpty()) {
        return@combine null
    }
    val selectedCiphersByAccount = selectedCiphers
        .groupBy { it.accountId }

    val selectedCiphersAllLogins = selectedCiphers.all { it.type == DSecret.Type.Login }
    val selectedCiphersAllSameType = kotlin.run {
        if (selectedCiphersAllLogins) {
            return@run true
        }

        val type = selectedCiphers.firstOrNull()?.type
        selectedCiphers.all { it.type == type }
    }

    val selectedCollections = selectedCiphers
        .asSequence()
        .flatMap { it.collectionIds }
        .distinct()
        .mapNotNull { collectionId ->
            collections
                .firstOrNull { it.id == collectionId }
        }
    // Find ciphers that have some limitations
    val hasCanNotEditCiphers = selectedCiphers.any { !it.canEdit() }
    val hasCanNotDeleteCiphers = selectedCiphers.any { !it.canDelete() }
    val hasCanNotWriteCiphers = selectedCollections.any { it.readOnly }
    val hasRepromptCiphers = selectedCiphers.any { it.reprompt }

    val canEdit = canWrite && !hasCanNotEditCiphers && !hasCanNotWriteCiphers
    val canDelete = canWrite && !hasCanNotDeleteCiphers && !hasCanNotWriteCiphers

    val verify = createElevatedAccessVerify(
        required = hasRepromptCiphers,
    )

    val actions = mutableListOf<FlatItemAction>()
    // If any of the ciphers can be favourite-d, then we
    // show an action to do it!
    if (canEdit && selectedCiphers.any { !it.favorite }) {
        actions += FlatItemAction(
            id = "duplicates.selection.addToFavorites",
            icon = Icons.Outlined.KeyguardFavourite,
            title = Res.string.ciphers_action_add_to_favorites_title.wrap(),
            onClick = {
                val filteredCipherIds = selectedCiphers
                    .asSequence()
                    .filter { !it.favorite }
                    .map { it.id }
                    .toSet()
                toolbox
                    .favouriteCipherById(
                        filteredCipherIds,
                        true,
                    )
                    .launchIn(appScope)
            },
        )
    }
    // If any of the ciphers can be un-favourited, then we
    // show an action to do it!
    if (canEdit && selectedCiphers.any { it.favorite }) {
        actions += FlatItemAction(
            id = "duplicates.selection.removeFromFavorites",
            icon = Icons.Outlined.KeyguardFavouriteOutline,
            title = Res.string.ciphers_action_remove_from_favorites_title.wrap(),
            onClick = {
                val filteredCipherIds = selectedCiphers
                    .asSequence()
                    .filter { it.favorite }
                    .map { it.id }
                    .toSet()
                toolbox
                    .favouriteCipherById(
                        filteredCipherIds,
                        false,
                    )
                    .launchIn(appScope)
            },
        )
    }

    if (canEdit && selectedCiphers.any { !it.reprompt }) {
        actions += cipherEnableConfirmAccessAction(
            rePromptCipherById = toolbox.rePromptCipherById,
            ciphers = selectedCiphers,
        )
    }
    if (canEdit && selectedCiphers.any { it.reprompt }) {
        actions += cipherDisableConfirmAccessAction(
            rePromptCipherById = toolbox.rePromptCipherById,
            ciphers = selectedCiphers,
        ).verify(verify)
    }

    if (canEdit && selectedCiphers.size == 1) {
        val cipher = selectedCiphers.first()
        actions += cipherEditAction(
            cipher = cipher,
        ).verify(verify)
    }

    if (selectedCiphers.size == 1 && selectedCiphersAllLogins) {
        val cipher = selectedCiphers.first()
        if (cipher.passwordHistory.isNotEmpty()) {
            actions += cipherViewPasswordHistoryAction(
                cipher = cipher,
            ).verify(verify)
        }
    }

    if (canEdit) {
        actions += cipherChangeNameAction(
            confirmationRouteFactory = confirmationRouteFactory,
            changeCipherNameById = toolbox.changeCipherNameById,
            ciphers = selectedCiphers,
        )
        actions += cipherChangeTagsAction(
            changeCipherTagsById = toolbox.changeCipherTagsById,
            ciphers = selectedCiphers,
        )
    }

    if (canEdit && selectedCiphersAllLogins) {
        actions += cipherChangePasswordAction(
            confirmationRouteFactory = confirmationRouteFactory,
            changeCipherPasswordById = toolbox.changeCipherPasswordById,
            ciphers = selectedCiphers,
        ).verify(verify)
    }

    val supportsMerge = selectedCiphersAllSameType && selectedCiphers.size > 1 &&
        selectedCiphers.all { it.type.hasGenericEditor() }
    if (canWrite && supportsMerge) {
        actions += cipherMergeIntoAction(
            cipherMerge = toolbox.cipherMerge,
            ciphers = selectedCiphers,
        ).verify(verify)
    }

    if (canWrite) {
        actions += cipherSendAction(
            confirmationRouteFactory = confirmationRouteFactory,
            ciphers = selectedCiphers,
        ).verify(verify)
    }

    if (canWrite) {
        actions += cipherCopyToAction(
            copyCipherById = toolbox.copyCipherById,
            ciphers = selectedCiphers,
        )
    }

    if (canEdit && selectedCiphersByAccount.size == 1) {
        val selectedAccount = selectedCiphersByAccount.entries.first()
        actions += cipherMoveToFolderAction(
            moveCipherToFolderById = toolbox.moveCipherToFolderById,
            accountId = AccountId(selectedAccount.key),
            ciphers = selectedAccount.value,
        )
    }

    actions += cipherWatchtowerAlerts(
        confirmationRouteFactory = confirmationRouteFactory,
        patchWatchtowerAlertCipher = toolbox.patchWatchtowerAlertCipher,
        ciphers = selectedCiphers,
    )

    actions += cipherExportAction(
        ciphers = selectedCiphers,
    )

    if (canEdit && selectedCiphers.any { it.archivedDate != null }) {
        actions += cipherUnarchiveAction(
            confirmationRouteFactory = confirmationRouteFactory,
            unarchiveCipherById = toolbox.unarchiveCipherById,
            ciphers = selectedCiphers,
        )
    }
    if (canEdit && selectedCiphers.any { it.archivedDate == null }) {
        actions += cipherArchiveAction(
            confirmationRouteFactory = confirmationRouteFactory,
            archiveCipherById = toolbox.archiveCipherById,
            ciphers = selectedCiphers,
        )
    }

    if (canDelete && selectedCiphers.any { it.deletedDate != null }) {
        actions += cipherRestoreAction(
            confirmationRouteFactory = confirmationRouteFactory,
            restoreCipherById = toolbox.restoreCipherById,
            ciphers = selectedCiphers,
        )
    }
    if (canDelete && selectedCiphers.any { it.deletedDate == null && it.service.remote != null }) {
        actions += cipherTrashAction(
            confirmationRouteFactory = confirmationRouteFactory,
            trashCipherById = toolbox.trashCipherById,
            ciphers = selectedCiphers,
        )
    }

    if (
        canDelete &&
        selectedCiphers
            .all {
                it.deletedDate != null ||
                        it.service.remote == null ||
                        it.hasError
            }
    ) {
        actions += cipherDeleteAction(
            confirmationRouteFactory = confirmationRouteFactory,
            removeCipherById = toolbox.removeCipherById,
            confirmAccessByPassword = toolbox.confirmAccessByPassword,
            ciphers = selectedCiphers,
        )
    }

    Selection(
        count = selectedCiphers.size,
        actions = actions.toPersistentList(),
        onClear = selectionHandle::clearSelection,
        selectedIds = existingSelectedCipherIds.toPersistentSet(),
        items = {
            selectedCiphers
                .map { cipher ->
                    cipher.toSelectionItem(
                        appIcons = appIcons,
                        websiteIcons = websiteIcons,
                    )
                }
                .sortedWith(StringComparatorIgnoreCase { it.title })
                .toPersistentList()
        },
        onDeselect = selectionHandle::deselect,
    )
}

private fun DSecret.toSelectionItem(
    appIcons: Boolean,
    websiteIcons: Boolean,
): SelectionItem {
    val presentation = toVaultItemPresentation(
        appIcons = appIcons,
        websiteIcons = websiteIcons,
    )
    return SelectionItem(
        key = id,
        title = presentation.title.text,
        text = presentation.text,
        icon = presentation.icon,
        accent = AccentColors(
            light = accentLight,
            dark = accentDark,
        ),
    )
}
