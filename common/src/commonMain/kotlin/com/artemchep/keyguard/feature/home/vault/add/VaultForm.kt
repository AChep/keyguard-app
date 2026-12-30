package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.canEdit
import com.artemchep.keyguard.common.model.create.CipherVersion
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.create.DeletedItem
import com.artemchep.keyguard.common.model.create.MergeVersion
import com.artemchep.keyguard.common.model.create.VaultVersion
import com.artemchep.keyguard.common.usecase.CipherMerge
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.feature.editor.DraftEdits
import com.artemchep.keyguard.feature.editor.DraftFieldScope
import com.artemchep.keyguard.feature.editor.EditorController
import com.artemchep.keyguard.feature.editor.EditorDraft
import com.artemchep.keyguard.feature.editor.EditorRead
import com.artemchep.keyguard.feature.editor.EditorRecovery
import com.artemchep.keyguard.feature.editor.EditorReviewConfig
import com.artemchep.keyguard.feature.editor.FieldBindings
import com.artemchep.keyguard.feature.editor.PreparedOwnership
import com.artemchep.keyguard.feature.editor.reviewPreviews
import com.artemchep.keyguard.feature.editor.validator
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.presentation.editor.EditGroup
import com.artemchep.keyguard.presentation.editor.EditorChange
import com.artemchep.keyguard.presentation.editor.EditorForm
import com.artemchep.keyguard.presentation.editor.ValidationPolicy
import com.artemchep.keyguard.presentation.editor.VersionedInput
import com.artemchep.keyguard.presentation.editor.editGroup
import com.artemchep.keyguard.res.*
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

/** Complex sections are replaced together. Never splice a key, attachment or passkey by index. */
internal data class VaultDetails(
    val stored: DSecret?,
    val edits: DraftEdits = DraftEdits(),
    val suppliedKey: Boolean = false,
    val elementIds: Map<String, List<String>> = stored?.elementIds().orEmpty(),
) {
    override fun toString() = "VaultDetails([redacted])"
}

internal data class VaultInput(
    val title: String,
    val notes: String,
    val favorite: Boolean,
    val reprompt: Boolean,
    val username: String,
    val password: String,
    val totp: String,
    val details: VaultDetails,
    val fields: Map<VaultFieldSpec, String>,
    val icon: EditorIcon,
    val origins: List<MergeOrigin>? = null,
    val postAction: CreateRequest.Merge.PostAction? = null,
    val unmatched: Boolean = false,
) {
    override fun toString() = "VaultInput([redacted])"

    fun request(
        sectionValues: CreateRequest,
        version: VaultVersion?,
        storedIcon: EditorIcon? = null,
        deleted: DeletedItem? = null,
    ) = sectionValues.copy(
        // A null pair preserves the stored image, including a KeePass reference without a preview.
        customIcon = icon.fallback.takeUnless { deleted == null && icon == storedIcon },
        iconImage = icon.image.takeUnless { deleted == null && icon == storedIcon },
        expectedVersion = version as? CipherVersion,
        merge = origins?.let {
            val merge = requireNotNull(version as? MergeVersion)
            CreateRequest.Merge(merge.sources, postAction)
        },
        title = title,
        note = notes,
        favorite = favorite,
        reprompt = reprompt,
        login = if (sectionValues.type == DSecret.Type.Login) {
            CreateRequest.Login(username, password, totp)
        } else {
            sectionValues.login
        },
    ).let { request ->
        // The rendered row models may still contain an earlier value. Use the
        // same synchronous snapshot as the revision and the conflict check.
        val output = fields.entries.fold(request) { acc, (field, text) -> field.write(acc, text) }
        if (deleted == null) output else output.asNew(deleted, details.stored)
    }
}

private fun CreateRequest.asNew(
    deleted: DeletedItem,
    original: DSecret?,
): CreateRequest {
    val oldFiles = original?.attachments.orEmpty().mapTo(mutableSetOf()) { it.id }
    return copy(
        copyOfDeleted = deleted,
        expectedVersion = null,
        deletedDate = null,
        archivedDate = null,
        fido2Credentials = persistentListOf(),
        attachments = attachments
            .filter { it is CreateRequest.Attachment.Local && it.id !in oldFiles }
            .toPersistentList(),
    )
}

private val reviewableNames = setOf(
    "identity.firstName",
    "identity.middleName",
    "identity.lastName",
    "identity.title",
    "identity.username",
    "identity.company",
    "card.cardholderName",
)

private val vaultGroups = listOf(
    editGroup(UNMATCHED, VaultInput::unmatched) { copy(unmatched = it) },
    EditGroup<VaultInput>(
        id = "details",
        same = { a, b -> a.details == b.details },
        take = ::takeLatestDetails,
        reconcile = ::reconcileVaultLists,
        replace = { draft, incoming -> draft.copy(details = incoming.details) },
    ),
)

/** Exclude service acknowledgements, history and analysis results that AddCipher preserves. */
internal fun DSecret.editorInput(original: DSecret) = VaultInput(
    name, notes, favorite, reprompt,
    login?.username.orEmpty(), login?.password.orEmpty(), login?.totpRaw.orEmpty(),
    VaultDetails(
        original.copy(
            folderId = folderId,
            organizationId = organizationId,
            collectionIds = collectionIds,
            tags = tags,
            uris = uris,
            links = links,
            fields = fields,
            attachments = attachments,
            login = (original.login ?: DSecret.Login()).copy(fido2Credentials = login?.fido2Credentials.orEmpty()),
            card = null,
            identity = null,
            sshKey = sshKey,
            bankAccount = null,
            driversLicense = null,
            passport = null,
            gpgKey = gpgKey,
        ),
    ),
    vaultFields(original.type).associateWith { it.read(this).orEmpty() },
    editorIcon(),
)

internal class VaultForm(
    private val scope: RememberStateFlowScope,
    private val args: AddRoute.Args,
    private val draft: EditorDraft? = null,
    val ownership: PreparedOwnership<VaultOwnershipData>? = null,
    val received: ReceivedVaultItem? = null,
) : EditorForm<VaultInput> {
    val draftLease get() = draft?.lease?.token
    private val newItem = args.isNewItem
    private val existing = args.initialValue
    private val target = existing?.takeIf { args.ownershipRo && args.merge == null }
    private val baseline = existing?.takeIf { target != null || args.merge != null }
    private var origins = args.merge?.origins()
    val postAction: MutableStateFlow<CreateRequest.Merge.PostAction?> = if (args.merge != null) {
        scope.mutablePersistedFlow<CreateRequest.Merge.PostAction?>("merge.post_action") { null }
    } else {
        MutableStateFlow(null)
    }
    private val mergeGroups = if (args.merge == null) {
        emptyList()
    } else {
        listOf(
            editGroup(MERGE_SOURCES, VaultInput::origins) { copy(origins = it) },
            editGroup("merge.post_action", VaultInput::postAction) { copy(postAction = it) },
        )
    }
    private val loginPrefill = args.autofill?.takeIf { args.editorType == DSecret.Type.Login }
    private val receivedValues = received?.values.orEmpty()
    private val seed = VaultInput(
        received?.title ?: args.name ?: existing?.name ?: args.autofill?.webDomain.orEmpty(),
        receivedValues["notes"] ?: args.note ?: existing?.notes.orEmpty(),
        existing?.favorite == true, existing?.reprompt == true,
        receivedValues["login.username"] ?: args.username ?: loginPrefill?.username
            ?: existing?.login?.username.orEmpty(),
        receivedValues["login.password"] ?: existing?.login?.password.orEmpty(),
        existing?.login?.totpRaw.orEmpty(),
        baseline?.editorInput(baseline)?.details ?: VaultDetails(null),
        vaultFields(args.editorType).associateWith { receivedValues[it.id] ?: it.initial(args) },
        existing.editorIcon(),
    )
    val icon = scope.mutablePersistedFlow<EditorIcon, String>(
        key = VaultScalars.icon.id,
        serialize = { json, icon -> json.encodeToString(icon) },
        deserialize = { json, value -> json.decodeFromString(value) },
    ) { seed.icon }
    val iconBusy = MutableStateFlow(false)
    val storedIcon get() = target?.let { latest.initialValue.editorIcon() }
    val favorite = scope.mutablePersistedFlow(VaultScalars.favorite.id) { seed.favorite }
    val reprompt = scope.mutablePersistedFlow(VaultScalars.reprompt.id) { seed.reprompt }
    val controls = with(VaultScalars) {
        FieldBindings(
            scope,
            seed.copy(password = args.password ?: loginPrefill?.password ?: seed.password),
            listOf(title, notes, username, password, totp) + seed.fields.keys.map { it.input },
            favorite.bind(this@VaultForm.favorite),
            icon.bind(this@VaultForm.icon),
            reprompt.bind(this@VaultForm.reprompt),
        )
    }
    val title get() = controls[VaultScalars.title]
    private val groups = vaultGroups + controls.groups + mergeGroups
    private val sections = MutableStateFlow<DraftFieldScope?>(null)
    private val ready = MutableStateFlow(false)
    private var details = seed.details
    private val suppliedKey = args.keyPair != null || args.gpgKey != null || args.gpgKeyValue != null
    private var latest = args
    private val generation = scope.mutablePersistedFlow("editor.generation") { 0L }

    // A page is a lifetime, including when the new arguments differ only by element IDs.
    class Page(var args: AddRoute.Args)
    val pages = MutableStateFlow(Page(args))
    private val prefix get() = generation.value.let { if (it == 0L) "" else "editor.$it." }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val changes = combine(
        controls.changes,
        ready,
        postAction,
        iconBusy,
        sections.flatMapLatest { it?.changes ?: flowOf(Unit) },
    ) { Unit }

    private val restoration = VaultDraftRestoration()
    private var textRevision = 0
    private var restoredGeneration = generation.value

    fun fields(child: CoroutineScope): DraftFieldScope = DraftFieldScope(
        scope,
        child,
        groups.map { it.id }.toSet(),
        prefix = prefix,
        textRevision = textRevision,
        // A received selection is the initial state of this editor. It has no recoverable draft.
        newItem = newItem && received == null,
        restored = draft?.takeUnless { it.warm }?.restored?.takeIf { generation.value == restoredGeneration }
            ?.let { restoration.controls() }.orEmpty(),
    ).also {
        // Never replace a complete snapshot with a partially rebound page.
        if (newItem) ready.value = false
        sections.value = it
    }

    fun isCurrent(page: DraftFieldScope) = ready.value && sections.value === page

    fun selectPostAction(
        page: DraftFieldScope,
        action: CreateRequest.Merge.PostAction?,
    ) {
        if (sections.value === page) postAction.value = action
    }

    fun loaded(fields: DraftFieldScope) {
        if (sections.value === fields) ready.value = true
    }

    override fun capture() = controls.capture(seed).copy(
        details = details.copy(
            edits = if (ready.value) (sections.value?.edits() ?: DraftEdits()) else details.edits,
            suppliedKey = suppliedKey && generation.value == 0L,
        ),
        origins = origins,
        postAction = postAction.value,
        unmatched = restoration.unmatched,
    )

    override val readyToSave get() = ready.value && !iconBusy.value

    override fun changes(
        id: String,
        before: VaultInput,
        after: VaultInput,
    ): List<EditorChange> = when (id) {
        MERGE_SOURCES -> args.merge?.ciphers.orEmpty().mapIndexedNotNull { index, item ->
            if (before.origins?.get(index) == after.origins?.get(index)) {
                null
            } else {
                EditorChange(id, elementId = item.id)
            }
        }

        "details" -> {
            val was = before.details.stored
            val now = after.details.stored
            val changed = was != now || before.details.elementIds != after.details.elementIds
            if (was != null && now != null && changed) {
                was.detailChanges(now).ifEmpty { listOf(EditorChange(id)) }
            } else {
                buildList {
                    sections.value?.let { addAll(it.describe(after.details.edits)) }
                    if (after.details.suppliedKey) {
                        add(EditorChange(if (args.keyPair != null) "sshKey.sshKey" else "gpgKey.gpgKey"))
                    }
                }.distinct()
            }
        }

        else -> super.changes(id, before, after)
    }

    override fun applyChanges(
        before: VaultInput,
        after: VaultInput,
    ) {
        restoration.unmatched = after.unmatched
        controls.apply(after)
        val refreshed = before.origins != after.origins
        if (refreshed) {
            origins = after.origins
            // Never extend consent to trash or archive to a new revision of an original.
            postAction.value = null
        }
        if (before.details != after.details || refreshed) {
            if (target != null && ready.value && !refreshed) {
                val orders = before.details.reorderedLists(after.details)
                if (orders != null && sections.value?.reorder(orders) == true) {
                    details = after.details
                    // A new collector of this same page must seed the accepted order.
                    val page = pages.value
                    page.args = page.args.copy(initialValue = latest.initialValue)
                    return
                }
            }
            ready.value = false
            generation.value++
            sections.value?.let { textRevision = it.replacePage(prefix, after.details.edits) }
            sections.value = null
            details = after.details
            // An unresolved details conflict still owns the old initial values.
            val unresolved = refreshed && before.details == after.details && !after.details.edits.isEmpty()
            val seed = if (unresolved) pages.value.args.initialValue else latest.initialValue
            // A proposed autofill URI belongs to the draft. Rebuilding after a reset
            // must not append it again to the saved list.
            val autofill = latest.autofill?.takeIf { "uri.keys" in after.details.edits }
            pages.value = Page(
                latest.copy(
                    initialValue = seed,
                    autofill = autofill,
                    keyPair = null,
                    gpgKey = null,
                    gpgKeyValue = null,
                ),
            )
        }
    }

    private val recovery = draft?.let {
        EditorRecovery<VaultInput, VaultVersion>(
            it,
            { version -> (version as? CipherVersion)?.counter },
            restoration::verified,
            create = { input, edited ->
                sections.value?.takeIf { newItem && ready.value }
                    ?.let { input.newItemDraft(edited, it, controls.fields) }
            },
        ) { input, edited ->
            if (!ready.value) {
                null
            } else {
                val patch = sections.value?.checkpoint(input.details.edits).orEmpty()
                input.draftValues(edited, patch, controls.fields) + restoration.checkpoint()
            }
        }
    }

    private fun observeTarget(
        getCiphers: GetCiphers,
        cipherMerge: CipherMerge?,
        access: Flow<VaultEditAccess>,
    ): Flow<EditorRead<VaultInput, VaultVersion>?>? = when {
        args.merge != null -> args.merge.observe(
            requireNotNull(existing),
            getCiphers,
            requireNotNull(cipherMerge),
        ) { combined, selection ->
            ready.first { it }
            latest = args.copy(initialValue = combined, merge = selection)
        }.combine(access) { snapshot, permissions ->
            snapshot?.takeIf { permissions.allows(it) }?.let { EditorRead(it) }
        }

        target != null -> getCiphers.observeForEdit(target.accountId, target.id).combine(access) { item, permissions ->
            ready.first { it }
            val value = item?.value
            when {
                value == null || value.deleted || value.service.deleted ->
                    deletedRead(target, value, item?.version, permissions)

                !value.isEditableFrom(target) || !permissions.allows(value) -> null

                else -> {
                    latest = args.copy(initialValue = value)
                    EditorRead(VersionedInput(value.editorInput(target), item.version))
                }
            }
        }

        else -> null
    }

    private fun deletedRead(
        original: DSecret,
        tombstone: DSecret?,
        version: CipherVersion?,
        access: VaultEditAccess,
    ): EditorRead<VaultInput, VaultVersion>? {
        val last = requireNotNull(latest.initialValue)
        // Removal of a shared item can mean revoked access. Require the actual
        // tombstone and current write access before offering a copy in that case.
        val shared = last.organizationId != null || last.collectionIds.isNotEmpty()
        val permitted = when {
            !access.allows(last) || restoration.unmatched -> false

            tombstone == null -> !shared

            !tombstone.canEdit() || tombstone.type != original.type -> false

            tombstone.reprompt && !original.reprompt -> false

            else ->
                tombstone.organizationId == last.organizationId &&
                    tombstone.collectionIds == last.collectionIds && access.allows(tombstone)
        }
        return if (permitted) {
            EditorRead(DeletedItem(original.accountId, original.id, version?.counter))
        } else {
            null
        }
    }

    private fun proposalIds() = buildSet {
        if (args.name != null) add(VaultScalars.title.id)
        if (args.note != null) add(VaultScalars.notes.id)
        if (args.username != null || loginPrefill?.username != null) add(VaultScalars.username.id)
        if (args.password != null || loginPrefill?.password != null) add(VaultScalars.password.id)
        seed.fields.forEach { (field, text) ->
            if (target != null && field.read(target).orEmpty() != text) add(field.id)
        }
    }

    suspend fun editor(
        getCiphers: GetCiphers,
        cipherMerge: CipherMerge? = null,
        access: Flow<VaultEditAccess> = flowOf(VaultEditAccess(true, emptyList())),
    ): EditorController<VaultInput, VaultVersion> {
        val proposals = proposalIds()
        draft?.restored?.let { restored ->
            if (newItem) {
                restoration.prepareNewItem(restored)
            } else {
                restoration.prepare(restored, requireNotNull(target), getCiphers)
            }
            if (restoration.unmatched && draft.warm) {
                // Retire all persisted positional controls before constructing the page.
                generation.value++
                restoredGeneration = generation.value
            }
            if (!draft.warm) {
                val before = capture()
                applyChanges(before, before.withDraft(restored.values - proposals, controls.fields))
            }
        }
        val source = observeTarget(getCiphers, cipherMerge, access)
        val initial = baseline?.editorInput(baseline)?.copy(origins = origins) ?: seed
        return EditorController(
            scope, this, initial, groups, changes, source,
            validate = controls.validator(scope),
            policy = ValidationPolicy.ShowErrorsOnSubmit,
            review = EditorReviewConfig(
                labels = with(scope) {
                    mapOf(
                        "details" to translate(Res.string.editor_item_details),
                        UNMATCHED to translate(Res.string.editor_unmatched_draft),
                        "merge.post_action" to translate(Res.string.editor_merge_sources_changed),
                        MERGE_SOURCES to translate(Res.string.editor_merge_sources_changed),
                    ) + controls.labels(scope)
                },
                preview = scope.reviewPreviews(
                    text = mapOf(
                        VaultScalars.title.id to VaultInput::title,
                        VaultScalars.notes.id to VaultInput::notes,
                        VaultScalars.username.id to VaultInput::username,
                    ) + seed.fields.keys.filter { it.id in reviewableNames }.associate { it.id to it.input.read },
                    flags = mapOf(
                        VaultScalars.favorite.id to VaultInput::favorite,
                        VaultScalars.reprompt.id to VaultInput::reprompt,
                    ),
                ),
                explanations = mapOf("details" to scope.translate(Res.string.editor_review_details)),
                prerequisite = args.merge?.let { MERGE_SOURCES },
                allowKeep = { it != "details" && it != UNMATCHED },
                controlIds = controls.controlIds + mapOf(
                    VaultScalars.notes.id to args.noteId,
                    VaultSectionRegistry.tags.changeId to VaultSectionRegistry.tags.id,
                ),
            ),
            recovery = recovery,
            proposals = proposals,
        )
    }
}
