package com.artemchep.keyguard.feature.send.add

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessTime
import androidx.compose.material.icons.outlined.AccountBox
import androidx.compose.material.icons.outlined.AutoDelete
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.input.KeyboardType
import arrow.core.flatten
import arrow.core.partially1
import arrow.core.partially2
import arrow.optics.Lens
import com.artemchep.keyguard.common.io.effectTap
import com.artemchep.keyguard.common.io.finally
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.create.CreateSendRequest
import com.artemchep.keyguard.common.model.create.authType
import com.artemchep.keyguard.common.model.create.deletionDate
import com.artemchep.keyguard.common.model.create.deletionDateAsDuration
import com.artemchep.keyguard.common.model.create.disabled
import com.artemchep.keyguard.common.model.create.emails
import com.artemchep.keyguard.common.model.create.expirationDate
import com.artemchep.keyguard.common.model.create.expirationDateAsDuration
import com.artemchep.keyguard.common.model.create.hidden
import com.artemchep.keyguard.common.model.create.hideEmail
import com.artemchep.keyguard.common.model.create.maxAccessCount
import com.artemchep.keyguard.common.model.create.note
import com.artemchep.keyguard.common.model.create.password
import com.artemchep.keyguard.common.model.create.text
import com.artemchep.keyguard.common.model.firstOrNull
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.model.requiresPremium
import com.artemchep.keyguard.common.model.titleH
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.usecase.AddSend
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.common.usecase.GetGravatarUrl
import com.artemchep.keyguard.common.usecase.GetMarkdown
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetSends
import com.artemchep.keyguard.common.usecase.GetTotpCode
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.common.util.flow.combineToList
import com.artemchep.keyguard.common.util.flow.foldAsList
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.add.AddStateItem
import com.artemchep.keyguard.feature.add.AddStateOwnership
import com.artemchep.keyguard.feature.add.LocalStateItem
import com.artemchep.keyguard.feature.add.OwnershipState
import com.artemchep.keyguard.feature.add.accountFlow
import com.artemchep.keyguard.feature.add.attachment.AttachmentItemStateConfig
import com.artemchep.keyguard.feature.add.attachment.createAttachmentStateItem
import com.artemchep.keyguard.feature.add.keyboard.editorSaveShortcuts
import com.artemchep.keyguard.feature.add.ownershipHandle
import com.artemchep.keyguard.feature.add.produceItemFlow
import com.artemchep.keyguard.feature.auth.common.SwitchFieldModel
import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.Validated
import com.artemchep.keyguard.feature.auth.common.modelFlow
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.auth.common.util.validatedInteger
import com.artemchep.keyguard.feature.auth.common.util.validatedTitle
import com.artemchep.keyguard.feature.confirmation.organization.OrganizationConfirmationResult
import com.artemchep.keyguard.feature.confirmation.organization.OrganizationConfirmationRoute
import com.artemchep.keyguard.feature.filepicker.DroppedFileCopies
import com.artemchep.keyguard.feature.filepicker.FileDrop
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.filepicker.droppedFileCopies
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountBin
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountSI
import com.artemchep.keyguard.feature.fileupload.BITWARDEN_FILE_UPLOAD_MAX_BYTES
import com.artemchep.keyguard.feature.fileupload.isBitwardenUploadFileSizeAllowed
import com.artemchep.keyguard.feature.fileupload.toAttachmentFileMetadata
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.add.createItem
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.send.canUseAccountForSendType
import com.artemchep.keyguard.feature.send.view.SendViewRouteFactory
import com.artemchep.keyguard.platform.parcelize.LeParcelable
import com.artemchep.keyguard.platform.parcelize.LeParcelize
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.SwitchExpressive
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.format
import com.artemchep.keyguard.ui.icons.icon
import kotlin.time.Clock
import kotlin.time.Duration
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import org.koin.compose.currentKoinScope

@kotlinx.serialization.Serializable
@LeParcelize
data class SendAddOwnershipData(
    override val accountId: String?,
) : LeParcelable, OwnershipState

data class TmpText(
    val text: AddStateItem.Text<CreateSendRequest>,
    val hidden: AddStateItem.Switch<CreateSendRequest>,
    val items: List<AddStateItem>,
)

data class TmpFile(
    val attachment: AddStateItem.Attachment<CreateSendRequest>?,
    val items: List<AddStateItem>,
)

data class TmpOptions(
    val deletionDate: AddStateItem.DateTime<CreateSendRequest>,
    val expirationDate: AddStateItem.DateTime<CreateSendRequest>,
    val password: AddStateItem.Password<CreateSendRequest>,
    val emails: AddStateItem.Text<CreateSendRequest>,
    val items: Flow<List<AddStateItem>>,
)

internal fun canSaveSend(
    output: CreateSendRequest,
    initialValue: DSend?,
): Boolean {
    // Ownership is restricted to eligible Bitwarden profiles. A KDBX-only vault
    // has no destination, even when the text was prefilled from an existing item.
    if (output.ownership?.accountId.isNullOrBlank()) return false
    return when (output.type) {
        DSend.Type.File -> canSaveFileSend(output, initialValue)
        else -> true
    }
}

internal fun canSaveFileSend(
    output: CreateSendRequest,
    initialValue: DSend?,
): Boolean = when {
    initialValue?.file != null -> true
    else -> output.file.uri != null &&
            !output.file.name.isNullOrBlank()
}

internal fun existingSendFileAttachmentConfig(
    file: DSend.File,
): AttachmentItemStateConfig = AttachmentItemStateConfig(
    id = file.id,
    size = file.sizeName ?: file.size?.let(::humanReadableByteCountBin),
    synced = true,
    editable = false,
)

private const val DURATION_INFINITE_MILLISECONDS = Long.MAX_VALUE

internal fun encodeDurationForPersistedState(
    duration: Duration?,
): Long? = when (duration) {
    null -> null
    Duration.INFINITE -> DURATION_INFINITE_MILLISECONDS
    else -> duration.inWholeMilliseconds
}

internal fun decodeDurationFromPersistedState(
    duration: Long?,
): Duration? = when (duration) {
    null -> null
    DURATION_INFINITE_MILLISECONDS -> Duration.INFINITE
    else -> with(Duration) { duration.milliseconds }
}

internal fun applySelectedSendFile(
    result: FilePickerResult,
    uriSink: MutableStateFlow<String?>,
    nameHandle: TextFieldHandle,
    sizeSink: MutableStateFlow<Long?>,
): Boolean {
    if (!isBitwardenUploadFileSizeAllowed(result.size)) {
        return false
    }

    val metadata = result.toAttachmentFileMetadata()
    uriSink.value = metadata.uriString
    nameHandle.setText(metadata.name)
    sizeSink.value = metadata.size
    return true
}

internal fun createSendFileAttachmentConfig(
    uri: String?,
    size: Long?,
): AttachmentItemStateConfig = AttachmentItemStateConfig(
    id = uri ?: "send.file",
    size = size?.let(::humanReadableByteCountBin),
    synced = false,
)

internal fun CreateSendRequest.withSendFile(
    uri: String?,
    size: Long?,
    name: String,
): CreateSendRequest = copy(
    file = file.copy(
        uri = uri,
        name = name.takeIf { it.isNotBlank() },
        size = size,
    ),
)

@Composable
fun produceSendAddScreenState(
    args: SendAddRoute.Args,
) = with(currentKoinScope()) {
    produceSendAddScreenState(
        args = args,
        getAccounts = get(),
        getProfiles = get(),
        getOrganizations = get(),
        getCollections = get(),
        getFolders = get(),
        getCiphers = get(),
        getSends = get(),
        getTotpCode = get(),
        getGravatarUrl = get(),
        getMarkdown = get(),
        clipboardService = get(),
        dateFormatter = get(),
        addSend = get(),
        sendViewRouteFactory = get(),
        fileService = get(),
    )
}

@Composable
fun produceSendAddScreenState(
    args: SendAddRoute.Args,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getOrganizations: GetOrganizations,
    getCollections: GetCollections,
    getFolders: GetFolders,
    getCiphers: GetCiphers,
    getSends: GetSends,
    getTotpCode: GetTotpCode,
    getGravatarUrl: GetGravatarUrl,
    getMarkdown: GetMarkdown,
    clipboardService: ClipboardService,
    dateFormatter: DateFormatter,
    addSend: AddSend,
    sendViewRouteFactory: SendViewRouteFactory,
    fileService: FileService,
): Loadable<SendAddState> = produceScreenState(
    key = "send_add",
    initial = Loadable.Loading,
    args = arrayOf(
        args,
        getAccounts,
        getOrganizations,
        getCollections,
        getFolders,
        getCiphers,
        getTotpCode,
    ),
) {
    val stateFlow = sendAddStateProducer(
        args = args,
        getAccounts = getAccounts,
        getProfiles = getProfiles,
        getOrganizations = getOrganizations,
        getCollections = getCollections,
        getFolders = getFolders,
        getCiphers = getCiphers,
        getSends = getSends,
        getTotpCode = getTotpCode,
        getGravatarUrl = getGravatarUrl,
        getMarkdown = getMarkdown,
        clipboardService = clipboardService,
        dateFormatter = dateFormatter,
        addSend = addSend,
        sendViewRouteFactory = sendViewRouteFactory,
        fileService = fileService,
    ).shareInScreenScope()

    editorSaveShortcuts(
        onSave = stateFlow.map { it.getOrNull()?.onSave },
    )

    stateFlow
}

suspend fun RememberStateFlowScope.sendAddStateProducer(
    args: SendAddRoute.Args,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getOrganizations: GetOrganizations,
    getCollections: GetCollections,
    getFolders: GetFolders,
    getCiphers: GetCiphers,
    getSends: GetSends,
    getTotpCode: GetTotpCode,
    getGravatarUrl: GetGravatarUrl,
    getMarkdown: GetMarkdown,
    clipboardService: ClipboardService,
    dateFormatter: DateFormatter,
    addSend: AddSend,
    sendViewRouteFactory: SendViewRouteFactory,
    fileService: FileService,
): Flow<Loadable<SendAddState>> {
    val markdown = getMarkdown().first()
    val filePickerEvents = EventFlow<FilePickerIntent<*>>()

    val sideEffects = SendAddState.SideEffects(
        filePickerIntentFlow = filePickerEvents,
    )

    val title = if (args.ownershipRo) {
        translate(Res.string.addsend_header_edit_title)
    } else {
        translate(Res.string.addsend_header_new_title)
    }

    val ownershipFlow = produceOwnershipFlow(
        args = args,
        getAccounts = getAccounts,
        getProfiles = getProfiles,
        getSends = getSends,
        getCiphers = getCiphers,
    )
    val premiumFlow = ownershipFlow
        .flatMapLatest { ownership ->
            val accountId = ownership.data.accountId
                ?: return@flatMapLatest flowOf(false)
            getProfiles()
                .map { profiles ->
                    profiles
                        .firstOrNull(accountId.let(::AccountId))
                        ?.premium == true
                }
        }
        .shareInScreenScope()

    val textHolder = produceTextState(
        args = args,
    )
    // A dropped copy goes once the send no longer holds it or the screen
    // closes; a save stages the file it uploads and deletes it.
    val droppedFiles = droppedFileCopies(fileService)
    val fileHolder = produceFileState(
        args = args,
        filePickerIntentSink = filePickerEvents,
        droppedFiles = droppedFiles,
    )
    val optionsHolder = produceOptionsState(
        args = args,
        markdown = markdown,
        dateFormatter = dateFormatter,
        premiumFlow = premiumFlow,
    )

    val typeFlow = kotlin.run {
        val initialValue = args.type
        flowOf(initialValue)
    }
    val typeItemsFlow = typeFlow
        .flatMapLatest { type ->
            when (type) {
                DSend.Type.Text -> flowOf(textHolder.items)
                DSend.Type.File -> flowOf(fileHolder.items)
                DSend.Type.Item,
                DSend.Type.None,
                -> flowOf(emptyList())
            }
        }
    val optionsFlow = optionsHolder.items

    val titleItem = AddStateItem.Title<CreateSendRequest>(
        id = "title",
        state = LocalStateItem(
            flow = kotlin.run {
                val key = "title"
                val handle = textFieldHandle(
                    key = key,
                    initial = args.initialValue?.name
                        ?: args.name
                        ?: "",
                )
                combine(
                    handle.sink
                        .map { cell -> cell to validatedTitle(cell.text) },
                    typeFlow,
                ) { (cell, validatedTitle), type ->
                    TextFieldModel.of(
                        cell = cell,
                        handle = handle,
                        hint = translate(type.titleH()),
                        validated = validatedTitle,
                    )
                }
                    .persistingStateIn(
                        scope = screenScope,
                        started = SharingStarted.WhileSubscribed(1000L),
                        initialValue = TextFieldModel.empty,
                    )
            },
            populator = { field ->
                copy(
                    title = field.text,
                )
            },
        ),
    )
    val items1 = listOfNotNull(
        titleItem,
    )

    val deactivate =
        AddStateItem.Switch(
            id = "deactivate",
            title = translate(Res.string.sends_action_disable_title),
            text = translate(Res.string.sends_action_disable_text),
            state = LocalStateItem<SwitchFieldModel, CreateSendRequest>(
                flow = kotlin.run {
                    val sink = mutablePersistedFlow("deactivate") {
                        args.initialValue?.disabled
                            ?: false
                    }
                    sink.map {
                        SwitchFieldModel(
                            checked = it,
                            onChange = sink::value::set,
                        )
                    }
                        .persistingStateIn(
                            scope = screenScope,
                            started = SharingStarted.WhileSubscribed(),
                            initialValue = SwitchFieldModel(),
                        )
                },
                populator = { state ->
                    CreateSendRequest.disabled.set(this, state.checked)
                },
            ),
        )
    val actionsFlow = listOf(deactivate)
        .map { item ->
            when (item) {
                is AddStateItem.Switch ->
                    item
                        .state.flow
                        .map { model ->
                            FlatItemAction(
                                id = item.id,
                                title = TextHolder.Value(item.title),
                                text = item.text?.let(TextHolder::Value),
                                trailing = {
                                    SwitchExpressive(
                                        checked = model.checked,
                                        onCheckedChange = model.onChange,
                                    )
                                },
                                onClick = model.onChange?.partially1(!model.checked),
                            )
                        }

                else -> {
                    TODO()
                }
            }
        }
        .foldAsList()

    fun stetify(flow: Flow<List<AddStateItem>>) = flow
        .map { items ->
            items
                .mapNotNull { item ->
                    val stateHolder = item as? AddStateItem.HasState<Any?, CreateSendRequest>
                        ?: return@mapNotNull null

                    val state = stateHolder.state
                    val flow = state.flow
                        .map { v ->
                            state.populator
                                .partially2(v)
                        }
                    item.id to flow
                }
        }

    val itemFlows = combine(
        typeItemsFlow,
        optionsFlow,
    ) { arr ->
        arr.toList().flatten()
    }

    val outputFlow = combine(
        stetify(itemFlows),
        stetify(flowOf(items1 + deactivate)),
    ) { arr ->
        arr
            .flatMap {
                it
            }
    }
        .flatMapLatest { populatorFlows ->
            val typePopulator =
                typeFlow
                    .map { type ->
                        val f = fun(r: CreateSendRequest): CreateSendRequest {
                            return r.copy(type = type)
                        }
                        f
                    }
            val ownershipPopulator =
                ownershipFlow
                    .map { ownership ->
                        val f = fun(r: CreateSendRequest): CreateSendRequest {
                            val requestOwnership = CreateSendRequest.Ownership(
                                accountId = ownership.data.accountId,
                            )
                            return r.copy(ownership = requestOwnership)
                        }
                        f
                    }
            (populatorFlows.map { it.second } + ownershipPopulator + typePopulator)
                .combineToList()
        }
        .map { populators ->
            populators.fold(
                initial = CreateSendRequest(
                    now = Clock.System.now(),
                ),
            ) { y, x -> x(y) }
        }
        .distinctUntilChanged()

    return combine(
        actionsFlow,
        ownershipFlow,
        outputFlow,
        itemFlows,
    ) { actions, ownership, output, ddd ->
        val canSave = canSaveSend(
            output = output,
            initialValue = args.initialValue,
        )
        val state = SendAddState(
            title = title,
            ownership = ownership,
            sideEffects = sideEffects,
            actions = actions,
            items = items1 + ddd,
            onSave = if (canSave) {
                {
                    val request = output
                    val sendIdToRequestMap = mapOf(
                        args.initialValue?.id?.takeIf { args.ownershipRo } to request,
                    )
                    // The save reads the file after the screen may have closed.
                    val releaseFiles = droppedFiles.lease()
                    addSend(sendIdToRequestMap)
                        .effectTap {
                            val intent = kotlin.run {
                                val list = mutableListOf<NavigationIntent>()
                                list += NavigationIntent.PopById(screenId, exclusive = false)
                                if (args.behavior.launchEditedCipher) {
                                    val sendId = it.first()
                                    val accountId = ownership.data.accountId!!
                                    val route = sendViewRouteFactory.create(
                                        sendId = sendId,
                                        accountId = accountId,
                                    )
                                    list += NavigationIntent.NavigateToRoute(route)
                                }
                                NavigationIntent.Composite(
                                    list = list,
                                )
                            }
                            navigate(intent)
                        }
                        .finally {
                            releaseFiles()
                        }
                        .launchIn(appScope)
                }
            } else {
                null
            },
        )
        Loadable.Ok(state)
    }
}

private suspend fun RememberStateFlowScope.produceOwnershipFlow(
    args: SendAddRoute.Args,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getSends: GetSends,
    getCiphers: GetCiphers,
): Flow<SendAddState.Ownership> {
    val readOnly = args.ownershipRo
    val requiresPremium = DSend.requiresPremium(args.type)
    val ownershipHandle = ownershipHandle(
        key = "new_send",
        profilesFlow = combine(
            getAccounts(),
            getProfiles(),
        ) { accounts, profiles ->
            profiles
                .filter { profile ->
                    val account = accounts.firstOrNull(AccountId(profile.accountId))
                        ?: return@filter false
                    canUseAccountForSendType(
                        account = account,
                        profile = profile,
                        type = args.type,
                    )
                }
        },
        ciphersFlow = getCiphers(),
        initialValue = args.initialValue
            ?.let { value ->
                SendAddOwnershipData(
                    accountId = value.accountId,
                )
            },
        factory = { accountId ->
            SendAddOwnershipData(
                accountId = accountId,
            )
        },
    )

    val accountFlow = ownershipHandle.accountFlow(readOnly = readOnly)
    return combine(
        accountFlow,
    ) { (account) ->
        val flagsPremium =
            OrganizationConfirmationRoute.Args.PREMIUM_ACCOUNT.takeIf { requiresPremium } ?: 0
        val flags = if (readOnly) {
            OrganizationConfirmationRoute.Args.RO_ACCOUNT
        } else {
            0
        } or
                OrganizationConfirmationRoute.Args.HIDE_ORGANIZATION or
                OrganizationConfirmationRoute.Args.HIDE_COLLECTION or
                OrganizationConfirmationRoute.Args.HIDE_FOLDER or
                flagsPremium
        val data = SendAddState.Ownership.Data(
            accountId = account.value,
        )
        val ui = AddStateOwnership(
            account = account.element,
            onClick = if (!readOnly) {
                // lambda
                onClick {
                    val route = registerRouteResultReceiver(
                        route = OrganizationConfirmationRoute(
                            args = OrganizationConfirmationRoute.Args(
                                decor = OrganizationConfirmationRoute.Args.Decor(
                                    title = translate(Res.string.save_to),
                                    icon = Icons.Outlined.AccountBox,
                                    note = if (requiresPremium) {
                                        SimpleNote(
                                            text = translate(Res.string.bitwarden_premium_required),
                                            type = SimpleNote.Type.INFO,
                                        )
                                    } else {
                                        null
                                    },
                                ),
                                flags = flags,
                                accountId = account.value,
                                accountType = AccountType.BITWARDEN,
                            ),
                        ),
                    ) { result ->
                        if (result is OrganizationConfirmationResult.Confirm) {
                            val newState = SendAddOwnershipData(
                                accountId = result.accountId,
                            )
                            ownershipHandle.stateSink.value = newState
                        }
                    }
                    val intent = NavigationIntent.NavigateToRoute(route)
                    navigate(intent)
                }
            } else {
                null
            },
        )
        SendAddState.Ownership(
            data = data,
            ui = ui,
        )
    }
}

private suspend fun RememberStateFlowScope.produceTextState(
    args: SendAddRoute.Args,
): TmpText {
    val prefix = "text"

    suspend fun createItem(
        key: String,
        label: String? = null,
        initialValue: String? = null,
        singleLine: Boolean = false,
        autocompleteOptions: ImmutableList<String> = persistentListOf(),
        keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
        lens: Lens<CreateSendRequest, String?>,
    ) = createItem<CreateSendRequest>(
        prefix = prefix,
        key = key,
        label = label,
        initialValue = initialValue,
        singleLine = singleLine,
        autocompleteOptions = autocompleteOptions,
        keyboardOptions = keyboardOptions,
        populator = {
            lens.set(this, it.value.text)
        },
    )

    val txt = args.initialValue?.text
    val text = createItem(
        key = "text",
        label = translate(Res.string.text),
        initialValue = args.text ?: txt?.text,
        lens = CreateSendRequest.text.text,
    )
    val hidden = kotlin.run {
        val key = "$prefix.hidden_by_default"
        val initialValue = args.initialValue?.text?.hidden == true
        AddStateItem.Switch.produceItemFlow<CreateSendRequest>(
            key = key,
            initialValue = initialValue,
            populator = { state ->
                CreateSendRequest.text.hidden.set(this, state.checked)
            },
            factory = { id, state ->
                AddStateItem.Switch(
                    id = id,
                    title = translate(Res.string.addsend_text_hide_by_default_title),
                    state = state,
                )
            },
        )
    }
    return TmpText(
        text = text,
        hidden = hidden,
        items = listOfNotNull<AddStateItem>(
            text,
            hidden,
        ),
    )
}

private suspend fun RememberStateFlowScope.produceFileState(
    args: SendAddRoute.Args,
    filePickerIntentSink: EventFlow<FilePickerIntent<*>>,
    droppedFiles: DroppedFileCopies,
): TmpFile {
    val prefix = "file"
    val attachmentKey = "$prefix.attachment"
    val existingFile = args.initialValue?.file
    if (existingFile != null) {
        val attachment = AddStateItem.Attachment<CreateSendRequest>(
            id = attachmentKey,
            state = createAttachmentStateItem<CreateSendRequest>(
                key = attachmentKey,
                initialName = existingFile.fileName,
                initialConfig = existingSendFileAttachmentConfig(existingFile),
                configFlow = flowOf(
                    existingSendFileAttachmentConfig(existingFile),
                ),
                populator = { this },
            ),
        )
        return TmpFile(
            attachment = attachment,
            items = listOf(attachment),
        )
    }
    if (args.initialValue != null) {
        return TmpFile(
            attachment = null,
            items = emptyList(),
        )
    }

    val selectedFile = selectedFileToCreateSendFile(
        selectedFile = args.selectedFile,
    )
    if (args.selectedFile != null && !isBitwardenUploadFileSizeAllowed(args.selectedFile.size)) {
        message(
            ToastMessage(
                type = ToastMessage.Type.ERROR,
                title = translate(
                    Res.string.error_file_must_be_n_or_smaller,
                    humanReadableByteCountSI(BITWARDEN_FILE_UPLOAD_MAX_BYTES),
                ),
            ),
        )
    }
    val uriSink = mutablePersistedFlow<String?>("$prefix.uri") {
        selectedFile.uri
    }

    val nameHandle = textFieldHandle(
        key = "$prefix.name",
        initial = selectedFile.name.orEmpty(),
    )
    val sizeSink = mutablePersistedFlow<Long?>("$prefix.size") {
        selectedFile.size
    }
    fun syncDroppedFile() {
        droppedFiles.sync(setOfNotNull(uriSink.value))
    }
    syncDroppedFile()
    // A file that was too large never made it into the send.
    args.selectedFile?.let { droppedFiles.discard(it.uri.toString()) }
    val upperSizeLimitError = translate(
        Res.string.error_file_must_be_n_or_smaller,
        humanReadableByteCountSI(BITWARDEN_FILE_UPLOAD_MAX_BYTES),
    )

    fun clearFile() {
        uriSink.value = null
        nameHandle.setText("")
        sizeSink.value = null
        syncDroppedFile()
    }

    fun applySelectedFile(
        result: FilePickerResult,
    ) {
        val applied = applySelectedSendFile(
            result = result,
            uriSink = uriSink,
            nameHandle = nameHandle,
            sizeSink = sizeSink,
        )
        if (applied) {
            syncDroppedFile()
        } else {
            droppedFiles.discard(result.uri.toString())
            message(
                ToastMessage(
                    type = ToastMessage.Type.ERROR,
                    title = upperSizeLimitError,
                ),
            )
        }
    }

    fun selectFile() {
        val intent = FilePickerIntent.OpenDocument(
            mimeTypes = FilePickerIntent.mimeTypesAll,
        ) { result ->
            if (result == null) {
                return@OpenDocument
            }

            applySelectedFile(result)
        }
        filePickerIntentSink.emit(intent)
    }

    val initialConfig = createSendFileAttachmentConfig(
        uri = selectedFile.uri,
        size = selectedFile.size,
    )
    val state = createAttachmentStateItem<CreateSendRequest>(
        key = attachmentKey,
        initialName = selectedFile.name.orEmpty(),
        nameHandle = nameHandle,
        initialConfig = initialConfig,
        configFlow = combine(
            uriSink,
            sizeSink,
        ) { uri, size ->
            createSendFileAttachmentConfig(
                uri = uri,
                size = size,
            )
        },
        populator = { state ->
            withSendFile(
                uri = uriSink.value,
                size = sizeSink.value,
                name = state.name.text,
            )
        },
    )
    val attachment = AddStateItem.Attachment<CreateSendRequest>(
        id = attachmentKey,
        options = buildContextItems {
            section {
                this += FlatItemAction(
                    id = "sendAdd.attachment.selectFile",
                    title = TextHolder.Res(Res.string.select_file),
                    onClick = ::selectFile,
                )
                this += FlatItemAction(
                    id = "sendAdd.attachment.clearFile",
                    title = TextHolder.Res(Res.string.clear_file),
                    onClick = ::clearFile,
                )
            }
        },
        fileDrop = FileDrop(
            text = translate(Res.string.addsend_drop_file_to_replace),
            onFileDrop = ::applySelectedFile,
        ),
        state = state,
    )
    return TmpFile(
        attachment = attachment,
        items = listOf(attachment),
    )
}

private suspend fun RememberStateFlowScope.produceOptionsState(
    args: SendAddRoute.Args,
    markdown: Boolean,
    dateFormatter: DateFormatter,
    premiumFlow: Flow<Boolean>,
): TmpOptions {
    val prefix = "options"

    val opts = with(Duration) {
        listOf<Duration>(
            1.hours,
            1.days,
            2.days,
            3.days,
            7.days,
            30.days,
        )
    }

    val maxAccessCountItem = kotlin.run {
        val id = "$prefix.max_access_count"
        val state = LocalStateItem<AddStateItem.Text.State, CreateSendRequest>(
            flow = kotlin.run {
                val handle = textFieldHandle(
                    key = id,
                    initial = args.initialValue?.maxAccessCount?.toString().orEmpty(),
                )
                combine(
                    handle.sink,
                    handle.sink
                        .map { it.text }
                        .validatedInteger(this),
                ) { cell, validatedNumber ->
                    val textField = TextFieldModel.of(
                        cell = cell,
                        handle = handle,
                        validated = validatedNumber,
                    )
                    AddStateItem.Text.State(
                        label = translate(Res.string.max_access_count),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                        ),
                        value = textField,
                    )
                }
                    .persistingStateIn(
                        scope = screenScope,
                        started = SharingStarted.WhileSubscribed(1000L),
                        initialValue = AddStateItem.Text.State(TextFieldModel.empty),
                    )
            },
            populator = { state ->
                CreateSendRequest.maxAccessCount.set(this, state.value.text)
            },
        )
        AddStateItem.Text(
            id = id,
            leading = icon<RowScope>(Icons.Outlined.Visibility),
            note = translate(Res.string.addsend_max_access_count_note),
            state = state,
        )
    }

    val accessItem = kotlin.run {
        val id = "$prefix.access"
        val label = kotlin.run {
            translate(Res.string.send_auth_title)
        }
        val sink = mutablePersistedFlow(id) {
            val value = args.initialValue?.authType
                ?: DSend.AuthType.None
            value.name
        }

        fun buildDropdown(
            premium: Boolean,
        ) = buildContextItems {
            val items = DSend.AuthType.entries
                .filter { entry ->
                    val requiresPremium = entry == DSend.AuthType.Email
                    !requiresPremium || premium
                }
                .map { entry ->
                    val titleRes = entry.titleH()
                    FlatItemAction(
                        id = "sendAdd.authType.${entry.name}",
                        title = TextHolder.Res(titleRes),
                        onClick = sink::value::set
                            .partially1(entry.name),
                    )
                }
            section {
                this += items
            }
        }

        val dropdownFlow = premiumFlow
            .map { premium ->
                buildDropdown(
                    premium = premium,
                )
            }
        val state = LocalStateItem<AddStateItem.Enum.State, CreateSendRequest>(
            flow = combine(
                sink,
                dropdownFlow,
            ) { name, dropdown ->
                val data = runCatching {
                    DSend.AuthType.valueOf(name)
                }.getOrElse { DSend.AuthType.None }
                val value = translate(data.titleH())
                AddStateItem.Enum.State(
                    data = data,
                    value = value,
                    dropdown = dropdown,
                )
            }
                .stateIn(screenScope),
            populator = { state ->
                val authType = state.data as DSend.AuthType?
                CreateSendRequest.authType.set(this, authType)
            },
        )
        AddStateItem.Enum(
            id = id,
            label = label,
            state = state,
        )
    }
    val accessPasswordItem = kotlin.run {
        val id = "$prefix.access.password"
        val label = kotlin.run {
            val hasPassword = args.initialValue?.hasPassword == true
            if (hasPassword) {
                translate(Res.string.new_password)
            } else null
        }
        val state = LocalStateItem<TextFieldModel, CreateSendRequest>(
            flow = kotlin.run {
                val handle = textFieldHandle(id)
                handle
                    .modelFlow(
                        validatedFlow = handle.sink
                            .map { it.text }
                            .validatedTitle(this),
                    )
                    .persistingStateIn(
                        scope = screenScope,
                        started = SharingStarted.WhileSubscribed(1000L),
                        initialValue = TextFieldModel.empty,
                    )
            },
            populator = { state ->
                CreateSendRequest.password.set(this, state.text)
            },
        )
        AddStateItem.Password(
            id = id,
            label = label,
            state = state,
        )
    }
    val accessEmailsItem = kotlin.run {
        val id = "$prefix.access.emails"
        val label = translate(Res.string.addsend_auth_emails_label)
        val placeholder = translate(Res.string.addsend_auth_emails_placeholder)
        val note = translate(Res.string.addsend_auth_emails_note)

        val state = LocalStateItem<AddStateItem.Text.State, CreateSendRequest>(
            flow = kotlin.run {
                val handle = textFieldHandle(
                    key = id,
                    initial = args.initialValue?.emails?.joinToString()
                        .orEmpty(),
                )
                handle.sink
                    .map { cell ->
                        val textField = TextFieldModel.of(
                            cell = cell,
                            handle = handle,
                            hint = placeholder,
                            validated = Validated.Success(
                                model = cell.text,
                            ),
                        )
                        AddStateItem.Text.State(
                            label = label,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Email,
                            ),
                            value = textField,
                        )
                    }
                    .persistingStateIn(
                        scope = screenScope,
                        started = SharingStarted.WhileSubscribed(1000L),
                        initialValue = AddStateItem.Text.State(TextFieldModel.empty),
                    )
            },
            populator = { state ->
                val emails = state.value.text
                    .split(',')
                    .map { email -> email.trim() }
                    .filter { email -> email.isNotEmpty() }
                CreateSendRequest.emails.set(this, emails)
            },
        )
        AddStateItem.Text(
            id = id,
            note = note,
            state = state,
        )
    }
    val deletionDateAsDurationItem = kotlin.run {
        val id = "$prefix.deletion_date_as_duration"

        val sink = mutablePersistedFlow<Duration?, Long?>(
            key = id,
            serialize = { _, value -> encodeDurationForPersistedState(value) },
            deserialize = { _, value -> decodeDurationFromPersistedState(value) },
        ) {
            val defaultValue = with(Duration) { 7.days }
            defaultValue
                .takeIf { args.initialValue?.deletedDate == null }
        }
        val dropdown = buildContextItems {
            val durationItems = opts.map { duration ->
                val durationFormatted = duration.format(context)
                FlatItemAction(
                    id = "sendAdd.deletionDate.duration.${duration.inWholeSeconds}",
                    title = TextHolder.Value(durationFormatted),
                    onClick = sink::value::set.partially1(duration),
                )
            }
            section {
                this += durationItems
            }
            section {
                this += FlatItemAction(
                    id = "sendAdd.deletionDate.custom",
                    title = Res.string.deletion_date_custom.wrap(),
                    onClick = sink::value::set.partially1(null),
                )
            }
        }
        val state = LocalStateItem<AddStateItem.Enum.State, CreateSendRequest>(
            flow = sink
                .map { duration ->
                    val value = duration?.format(context)
                        ?: translate(Res.string.deletion_date_custom)
                    AddStateItem.Enum.State(
                        data = duration,
                        value = value,
                        dropdown = dropdown,
                    )
                }
                .stateIn(screenScope),
            populator = { state ->
                val duration = state.data as Duration?
                CreateSendRequest.deletionDateAsDuration.set(this, duration)
            },
        )
        AddStateItem.Enum(
            id = id,
            leading = icon<RowScope>(Icons.Outlined.AutoDelete),
            label = translate(Res.string.deletion_date),
            state = state,
        )
    }
    val deletionDateItem = kotlin.run {
        val id = "$prefix.deletion_date"
        val now = Clock.System.now()
            .toLocalDateTime(TimeZone.currentSystemDefault())

        val deletionDateUpperLimitDays = 31
        val deletionDateUpperLimit = LocalDateTime(
            date = now.date.plus(deletionDateUpperLimitDays, DateTimeUnit.DAY),
            time = now.time,
        )
        val deletionDateWarning = run {
            TextFieldModel.Vl(
                type = TextFieldModel.Vl.Type.ERROR,
                text = translate(
                    res = Res.string.error_must_be_less_than_days,
                    deletionDateUpperLimitDays,
                ),
            )
        }

        AddStateItem.DateTime.produceItemFlow<CreateSendRequest>(
            key = id,
            initialValue = args.initialValue?.deletedDate
                ?.toLocalDateTime(TimeZone.currentSystemDefault()),
            selectableDates = now.date..deletionDateUpperLimit.date,
            dateFormatter = dateFormatter,
            badge = { dateTime ->
                if (dateTime > deletionDateUpperLimit) {
                    return@produceItemFlow deletionDateWarning
                }

                null
            },
            populator = { state ->
                CreateSendRequest.deletionDate.set(this, state.value)
            },
            factory = { id, state ->
                AddStateItem.DateTime(
                    id = id,
                    state = state,
                )
            },
        )
    }
    val expirationDateAsDurationItem = kotlin.run {
        val id = "$prefix.expiration_date_as_duration"

        val sink = mutablePersistedFlow<Duration?, Long?>(
            key = id,
            serialize = { _, value -> encodeDurationForPersistedState(value) },
            deserialize = { _, value -> decodeDurationFromPersistedState(value) },
        ) {
            val defaultValue = with(Duration) { INFINITE }
            defaultValue
                .takeIf { args.initialValue?.expirationDate == null }
        }
        val dropdown = buildContextItems {
            val durationItems = opts.map { duration ->
                val durationFormatted = duration.format(context)
                FlatItemAction(
                    id = "sendAdd.expirationDate.duration.${duration.inWholeSeconds}",
                    title = TextHolder.Value(durationFormatted),
                    onClick = sink::value::set.partially1(duration),
                )
            }
            val durationInfinite = run {
                val duration = with(Duration) { INFINITE }
                FlatItemAction(
                    id = "sendAdd.expirationDate.infinite",
                    title = TextHolder.Value(duration.format(context)),
                    onClick = sink::value::set.partially1(duration),
                )
            }
            section {
                this += durationItems
                this += durationInfinite
            }
            section {
                this += FlatItemAction(
                    id = "sendAdd.expirationDate.custom",
                    title = Res.string.expiration_date_custom.wrap(),
                    onClick = sink::value::set.partially1(null),
                )
            }
        }
        val state = LocalStateItem<AddStateItem.Enum.State, CreateSendRequest>(
            flow = sink
                .map { duration ->
                    val value = duration?.format(context)
                        ?: translate(Res.string.expiration_date_custom)
                    AddStateItem.Enum.State(
                        data = duration,
                        value = value,
                        dropdown = dropdown,
                    )
                }
                .stateIn(screenScope),
            populator = { state ->
                val duration = state.data as Duration?
                CreateSendRequest.expirationDateAsDuration.set(this, duration)
            },
        )
        AddStateItem.Enum(
            id = id,
            leading = icon<RowScope>(Icons.Outlined.AccessTime),
            label = translate(Res.string.expiration_date),
            state = state,
        )
    }
    val expirationDateItem = kotlin.run {
        val id = "$prefix.expiration_date"
        AddStateItem.DateTime.produceItemFlow<CreateSendRequest>(
            key = id,
            initialValue = args.initialValue?.expirationDate
                ?.toLocalDateTime(TimeZone.currentSystemDefault()),
            selectableDates = null,
            dateFormatter = dateFormatter,
            populator = { state ->
                CreateSendRequest.expirationDate.set(this, state.value)
            },
            factory = { id, state ->
                AddStateItem.DateTime(
                    id = id,
                    state = state,
                )
            },
        )
    }
    val hideEmailItem = kotlin.run {
        val key = "$prefix.hide_email"
        val initialValue = args.initialValue?.hideEmail == true
        AddStateItem.Switch.produceItemFlow<CreateSendRequest>(
            key = key,
            initialValue = initialValue,
            populator = { state ->
                CreateSendRequest.hideEmail.set(this, state.checked)
            },
            factory = { id, state ->
                AddStateItem.Switch(
                    id = id,
                    title = translate(Res.string.addsend_hide_email_title),
                    state = state,
                )
            },
        )
    }
    val noteItem = kotlin.run {
        val id = "$prefix.note"

        val initialValue = args.initialValue?.notes

        val handle = textFieldHandle(
            key = id,
            initial = initialValue.orEmpty(),
        )
        val stateItem = LocalStateItem<TextFieldModel, CreateSendRequest>(
            flow = handle.sink
                .map { cell ->
                    val model = TextFieldModel(
                        text = cell.text,
                        textRevision = cell.revision,
                        hint = translate(Res.string.additem_note_placeholder),
                        onChange = handle::onChange,
                        onSetText = handle::setText,
                    )
                    model
                }
                .persistingStateIn(
                    scope = screenScope,
                    started = SharingStarted.WhileSubscribed(),
                    initialValue = TextFieldModel.empty,
                ),
            populator = { state ->
                CreateSendRequest.note.set(this, state.text)
            },
        )
        AddStateItem.Note(
            id = id,
            state = stateItem,
            markdown = markdown,
        )
    }

    val itemsFlow = combine(
        deletionDateAsDurationItem
            .state.flow
            .map { state -> state.data != null }
            .distinctUntilChanged(),
        expirationDateAsDurationItem
            .state.flow
            .map { state -> state.data != null }
            .distinctUntilChanged(),
        accessItem
            .state.flow
            .map { state -> state.data as? DSend.AuthType }
            .distinctUntilChanged(),
    ) { hasDeletionDateDuration, hasExpirationDateDuration, access ->
        listOfNotNull<AddStateItem>(
            AddStateItem.Section(
                id = "${prefix}.section.1",
            ),
            maxAccessCountItem,
            AddStateItem.Section(
                id = "${prefix}.section.2",
            ),
            accessItem,
            accessPasswordItem.takeIf { access == DSend.AuthType.Password },
            accessEmailsItem.takeIf { access == DSend.AuthType.Email },
            deletionDateAsDurationItem,
            deletionDateItem.takeIf { !hasDeletionDateDuration },
            expirationDateAsDurationItem,
            expirationDateItem.takeIf { !hasExpirationDateDuration },
            AddStateItem.Section(
                id = "${prefix}.section.3",
            ),
            hideEmailItem,
            AddStateItem.Section(
                id = "${prefix}.section.4",
            ),
            noteItem,
        )
    }

    return TmpOptions(
        deletionDate = deletionDateItem,
        expirationDate = expirationDateItem,
        password = accessPasswordItem,
        emails = accessEmailsItem,
        items = itemsFlow,
    )
}
