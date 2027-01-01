package com.artemchep.keyguard.feature.home.vault.add

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.create.DeletedItem
import com.artemchep.keyguard.common.model.create.VaultVersion
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.feature.auth.common.SwitchFieldModel
import com.artemchep.keyguard.feature.editor.DraftFieldScope
import com.artemchep.keyguard.feature.editor.EditorController
import com.artemchep.keyguard.feature.editor.keyboard.editorSaveShortcuts
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.editor.model.EditorOwnership
import com.artemchep.keyguard.feature.editor.saveAction
import com.artemchep.keyguard.feature.filepicker.DroppedFileCopies
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.droppedFileCopies
import com.artemchep.keyguard.feature.home.vault.add.attachment.SkeletonAttachment
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRoute
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.res.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import org.koin.compose.currentKoinScope

@Composable
fun produceAddScreenState(
    args: AddRoute.Args,
): Loadable<AddState> {
    val scope = currentKoinScope()
    return produceScreenState(
        key = "cipher_add",
        initial = Loadable.Loading,
        args = arrayOf(args, scope),
    ) {
        val states = addCipherStateProducer(args, scope.vaultEditorDependencies()).shareInScreenScope()
        editorSaveShortcuts(onSave = states.map { it.getOrNull()?.onSave })
        states
    }
}

suspend fun RememberStateFlowScope.addCipherStateProducer(
    args: AddRoute.Args,
    dependencies: VaultEditorDependencies,
): Flow<Loadable<AddState>> {
    val review = args.received ?: return buildVaultEditor(args, dependencies)
    return ReceivedItemEditor(this, review).start(args, dependencies)
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal suspend fun RememberStateFlowScope.buildVaultEditor(
    args: AddRoute.Args,
    dependencies: VaultEditorDependencies,
    received: ReceivedVaultItem? = null,
    parent: RememberStateFlowScope = this,
): Flow<Loadable<AddState>> {
    // Pickers and file leases belong to the editor, including across a section refresh.
    val filePickerEvents = EventFlow<FilePickerIntent<*>>()
    val attachmentCopies = parent.droppedFileCopies(dependencies.fileService)
    // A new item's draft belongs to its initial account, so resolve it first.
    val ownership = if (args.isNewItem) parent.prepareVaultOwnership(args, dependencies) else null
    val draft = openVaultDraft(args, dependencies.drafts, ownership?.initial?.accountId)
    val form = VaultForm(this, args, draft, ownership, received)
    val editor = form.editor(
        dependencies.getCiphers, dependencies.cipherMerge,
        access = combine(
            dependencies.getCanWrite(),
            dependencies.getCollections(),
            dependencies.getAccounts(),
        ) { write, collections, accounts ->
            VaultEditAccess(write, collections, accounts.mapTo(mutableSetOf()) { it.id.id })
        },
    )
    return form.pages.flatMapLatest { page ->
        kotlinx.coroutines.flow.flow {
            kotlinx.coroutines.coroutineScope {
                val fields = form.fields(this)
                fields.buildVaultPage(page.args, dependencies, form, editor, filePickerEvents, attachmentCopies)
                    .collect { emit(it) }
            }
        }
    }
}

internal class VaultPage(
    val fields: DraftFieldScope,
    val args: AddRoute.Args,
    val dependencies: VaultEditorDependencies,
    val form: VaultForm,
    val owner: StateFlow<VaultOwnershipData>,
    val accounts: StateFlow<List<DAccount>>,
    val filePickerEvents: EventFlow<FilePickerIntent<*>>,
    val attachmentCopies: DroppedFileCopies,
) {
    val keepIds = args.ownershipRo && args.merge == null
    val fileDrag = MutableStateFlow<AddState.FileDrag?>(null)
}

private fun AddRoute.Args.editorTitle() = when {
    merge != null -> Res.string.additem_header_merge_title
    ownershipRo -> Res.string.additem_header_edit_title
    else -> Res.string.additem_header_new_title
}

private suspend fun DraftFieldScope.buildVaultPage(
    args: AddRoute.Args,
    dependencies: VaultEditorDependencies,
    form: VaultForm,
    editor: EditorController<VaultInput, VaultVersion>,
    filePickerEvents: EventFlow<FilePickerIntent<*>>,
    attachmentCopies: DroppedFileCopies,
): Flow<Loadable<AddState>> = with(dependencies) {
    val (ownership, ownershipFlow) = produceOwnershipFlow(args, form.ownership, dependencies)
    val page = VaultPage(
        this@buildVaultPage, args, dependencies, form, ownership, getAccounts().stateIn(screenScope),
        filePickerEvents, attachmentCopies,
    )
    val content = page.content()
    val title = translate(args.editorTitle())
    val sideEffects = AddState.SideEffects(filePickerIntentFlow = filePickerEvents)
    val favorite = form.favorite.map { SwitchFieldModel(checked = it, onChange = form.favorite::value::set) }
    val result = combine(
        page.actions(),
        favorite,
        ownershipFlow,
        page.mergeFlow(),
        content.items,
    ) { actions, favourite, owner, merge, items ->
        form.loaded(page.fields)
        AddState(
            title = title,
            favourite = favourite,
            ownership = owner,
            merge = merge,
            actions = actions,
            items = items,
            sideEffects = sideEffects,
        )
    }
    val picker = page.iconPicker()
    combine(result, page.fileDrag, content.ready, editor.state, picker) { state, drag, ready, status, icons ->
        val canSubmit = ready && args.initialValue?.type?.hasGenericEditor() != false &&
            args.type?.hasGenericEditor() != false
        if (status.checking || status.unavailable || status.retry != null) {
            // Retire both renderers' controls while the target is protected or cannot be verified.
            return@combine Loadable.Ok(
                state.copy(
                    editor = status, favourite = SwitchFieldModel(), merge = null,
                    actions = emptyList(), items = emptyList(),
                    ownership = state.ownership.copy(ui = EditorOwnership()),
                ),
            )
        }
        Loadable.Ok(
            state.copy(
                fileDrag = drag,
                iconPicker = icons,
                editor = status,
                onSave = saveAction(status, canSubmit, confirmationRouteFactory, Res.string.editor_copy_item) {
                    page.submit(editor, content.bindings, status.deleted)
                },
            ),
        )
    }
}

private class VaultContent(
    val items: Flow<List<EditorItem>>,
    val ready: Flow<Boolean>,
    val bindings: VaultSectionBindings,
)

private suspend fun VaultPage.content(): VaultContent {
    val markdown = dependencies.getMarkdown().first()
    val note = noteItems(markdown)
    val title = titleItems()
    val section = typeSection(note)
    val custom = customFields()
    val tags = tags()
    val files = attachments()
    val links = links()
    val misc = if (args.noteId == VaultScalars.notes.id) emptyList() else note
    val fileItems = files.items.onEach {
        val attachments = files.capture() ?: return@onEach
        attachmentCopies.sync(attachments.mapNotNullTo(mutableSetOf()) {
            (it.identity as? SkeletonAttachment.Local.Identity)?.uri?.toString()
        })
    }
    val items = combine(section.items, custom.items, fileItems, links.items) { typeItems, rows, files, links ->
        title + typeItems + rows + tags.items + files + links + misc
    }
    val ready = combine(section.ready, custom.ready, files.ready, links.ready) { type, fields, files, links ->
        type && fields && files && links
    }.distinctUntilChanged()
    return VaultContent(
        items = items,
        ready = ready,
        bindings = VaultSectionBindings(
            section = section,
            owner = owner,
            tags = tags.capture,
            fields = custom.capture,
            links = links.capture,
            attachments = files.capture,
        ),
    )
}

private fun VaultPage.submit(
    editor: EditorController<VaultInput, VaultVersion>,
    bindings: VaultSectionBindings,
    copy: DeletedItem?,
) {
    val storedIcon = form.storedIcon
    editor.submit(
        lease = attachmentCopies::lease,
        copy = copy,
        capture = {
            val allowed = args.received?.let { it.live && it.canSave.value } ?: true
            if (form.isCurrent(fields) && !form.iconBusy.value && allowed) {
                bindings.capture()
            } else null
        },
        validatePage = { canStoreIcon(it) && canStoreAttachments(it) },
        write = { input, version, request ->
            val target = args.initialValue?.id?.takeIf { args.ownershipRo && args.merge == null && copy == null }
            val output = input.request(request, version, storedIcon, copy).copy(draftLease = form.draftLease)
            val prepared = form.received?.let {
                val account = accounts.value.first { account -> account.id.id == output.ownership2?.accountId }
                it.prepareSave(checkNotNull(args.received), output, account.type)
            } ?: output
            dependencies.addCipher(mapOf(target to prepared))()
        },
        onSaved = { ids, request ->
            val popId = args.received?.receiverScreenId ?: fields.screenId
            args.received?.saved()
            val intents = mutableListOf<NavigationIntent>(NavigationIntent.PopById(popId, false))
            if (args.behavior.launchEditedCipher) {
                val route = VaultViewRoute(
                    itemId = ids.first(),
                    accountId = requireNotNull(request.ownership2?.accountId),
                )
                intents += NavigationIntent.NavigateToRoute(route)
            }
            fields.navigate(NavigationIntent.Composite(intents))
        },
    )
}
