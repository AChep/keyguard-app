package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.exception.NativeFileUnreadableException
import com.artemchep.keyguard.common.exception.NativeSaveRefusedException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.FolderHierarchyMode
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.imports.ImportAttachmentSource
import com.artemchep.keyguard.common.service.imports.ImportPlan
import com.artemchep.keyguard.common.service.imports.mapping.IMPORT_DEFAULT_FOLDER_TITLE
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.usecase.AddCipher
import com.artemchep.keyguard.common.usecase.AddFolder
import com.artemchep.keyguard.common.usecase.CommitImportPlan
import com.artemchep.keyguard.common.usecase.CommitImportPlanRequest
import com.artemchep.keyguard.common.usecase.CommitImportPlanResult
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.ImportCommitStage
import com.artemchep.keyguard.common.usecase.ResolveFolderHierarchyMode
import com.artemchep.keyguard.common.usecase.createCiphers
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.provider.bitwarden.mapper.toBitwardenTypeOrNull
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadCoordinator
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.first

/**
 * Writes the selected items, including their archive and trash state. A native
 * account skips unsupported kinds and folders used only by those items. With
 * files, it commits folders and items in the same save. Other imports create
 * the folders by level and then write all the items with [createCiphers].
 *
 * @param nativeKinds the kinds, as `/type` writes them, a native account
 * holds: its format's. A test narrows them to stand for a model with a kind
 * the format lacks.
 */
internal class CommitImportPlanImpl(
    private val resolveFolderHierarchyMode: ResolveFolderHierarchyMode,
    private val addFolder: AddFolder,
    private val addCipher: AddCipher,
    private val cryptoGenerator: CryptoGenerator,
    private val pendingUploadCoordinator: PendingUploadCoordinator,
    private val base64Service: Base64Service,
    private val getAccounts: GetAccounts,
    private val getCollections: GetCollections,
    private val nativeImportWriter: NativeImportWriter,
    private val nativeKinds: Set<String> = FormatNames.V1.item.kinds.keys,
) : CommitImportPlan {
    override suspend fun destinations(accountIds: Set<String>): Map<String, List<DCollection>> {
        val native = getAccounts().first()
            .filter { it.type == AccountType.NATIVE && it.id.id in accountIds }
            .map { it.id.id }
        if (native.isEmpty()) return emptyMap()
        val writable = getCollections().first().filterNot { it.readOnly }.groupBy { it.accountId }
        return native.associateWith { writable[it].orEmpty() }
    }

    override fun invoke(
        request: CommitImportPlanRequest,
    ): IO<CommitImportPlanResult> = ioEffect {
        request.onStage(ImportCommitStage.Destination)
        val (target, skipped, destination) = planFor(request)
        val batch = ImportBatch(
            request = target,
            hierarchyMode = resolveFolderHierarchyMode(request.accountId).bind(),
            destination = destination,
        )
        if (destination != null && batch.hasAttachments) {
            nativeImportWriter.write(batch, request.attachments ?: throw NativeFileUnreadableException())
        } else {
            writeWithAddCipher(batch, request.attachments)
        }
        CommitImportPlanResult(
            itemCount = batch.plan.items.size,
            folderCount = batch.folders.size,
            skipped = skipped,
        )
    }

    private suspend fun writeWithAddCipher(
        batch: ImportBatch,
        source: ImportAttachmentSource?,
    ) {
        val staging = ImportAttachmentStaging(
            accountId = batch.accountId,
            pendingUploadCoordinator = pendingUploadCoordinator,
            cryptoGenerator = cryptoGenerator,
            base64Service = base64Service,
        )
        val requests = staging.discardOnFailure {
            // Stage before creating any folders so a failed read leaves none behind.
            val stagedAttachments = if (batch.hasAttachments) {
                batch.onStage(ImportCommitStage.Attachments)
                checkNotNull(source) { "The source of a plan with attachments is no longer open." }
                staging.stage(batch.plan, source, batch.onItemFailure)
            } else {
                null
            }
            if (batch.folders.isNotEmpty()) batch.onStage(ImportCommitStage.Folders)
            val folderIdByKey = createPlannedFolders(
                folders = batch.folders,
                accountId = batch.accountId,
                addFolder = addFolder,
                hierarchyMode = batch.hierarchyMode,
            )
            batch.onStage(ImportCommitStage.Save)
            val requests = batch.createRequests(folderIdByKey)
            if (stagedAttachments == null) return@discardOnFailure requests
            requests.zip(stagedAttachments) { request, staged ->
                if (staged.isEmpty()) request else request.copy(attachments = staged.toPersistentList())
            }
        }
        // From here on the files are the vault's: it deletes them if writing the
        // items fails, and must keep them if it wrote the items and the call
        // fails after all, e.g. when cancelled. Whatever a failure before the
        // write leaves behind is ciphertext under a key nobody saved, which the
        // sweep of a sync removes once it is a day old.
        addCipher.createCiphers(
            requests = requests,
            cryptoGenerator = cryptoGenerator,
            onItemFailure = batch.onItemFailure,
        ).bind()
    }

    private data class TargetPlan(
        val request: CommitImportPlanRequest,
        val skipped: CommitImportPlanResult.Skipped? = null,
        val destination: DCollection? = null,
    )

    /**
     * The plan to write into the request's account, with the items it leaves out:
     * into a native account, the items of a kind its format holds.
     */
    private suspend fun planFor(
        request: CommitImportPlanRequest,
    ): TargetPlan {
        val accountId = request.accountId.id
        val writable = destinations(setOf(accountId))[accountId] ?: return TargetPlan(request)
        // A skipped item's files must never be requested from the source.
        val (target, skipped) = request.withoutKindsOutside(nativeKinds)
        // Validate the reviewed destination again before writing even the first folder.
        val destination = if (target.plan.items.isEmpty()) null else writable.destination(request.collectionId)
        return TargetPlan(target, skipped, destination)
    }

    private fun List<DCollection>.destination(selected: String?): DCollection {
        if (selected == null && size > 1) throw NativeSaveRefusedException(NativeRefusal.CollectionNotNamed)
        return singleOrNull { selected == null || it.id == selected }
            ?: throw NativeSaveRefusedException(NativeRefusal.NoEdit)
    }
}

/** The same folder, title and collection choices apply to both writers. */
internal class ImportBatch(
    private val request: CommitImportPlanRequest,
    val hierarchyMode: FolderHierarchyMode,
    private val destination: DCollection?,
) {
    val accountId = request.accountId
    val onStage = request.onStage
    val onItemFailure = request.onItemFailure
    val plan = request.plan
    private val targetFolder = request.folder.toPlannedFolderOrNull(plan)
    val folders = plan.folders + listOfNotNull(targetFolder)
    val hasAttachments = plan.items.any { it.attachments.isNotEmpty() }

    fun createRequests(folderIdByKey: Map<String, String>) = plan.toCreateRequests(
        accountId = accountId,
        folderIdByKey = folderIdByKey,
        untitledTitle = request.untitledTitle,
        folderId = when (val folder = request.folder) {
            FolderInfo.None -> null
            is FolderInfo.New -> folderIdByKey[targetFolder?.key]
            is FolderInfo.Id -> folder.id
        },
        destination = destination,
    )
}

/**
 * The root folder to create for a [FolderInfo.New] target, under a key
 * that no folder of the [plan] has.
 */
private fun FolderInfo.toPlannedFolderOrNull(
    plan: ImportPlan,
): ImportPlan.Folder? {
    if (this !is FolderInfo.New) return null
    val keys = plan.folders.mapTo(mutableSetOf()) { it.key }
    val key = generateSequence(0) { it + 1 }
        .map { "$TARGET_FOLDER_KEY-$it" }
        .first { it !in keys }
    return ImportPlan.Folder(
        key = key,
        parentKey = null,
        title = name.takeIf { it.isNotBlank() }
            ?: IMPORT_DEFAULT_FOLDER_TITLE,
    )
}

private const val TARGET_FOLDER_KEY = "target"

/**
 * This plan without its items of a kind outside [kinds], and without the
 * folders only they were filed in, with how many items it left out; null where
 * it left out none. An item with no kind stays, for the write to refuse.
 *
 * A folder stays where a kept item is filed in it or below it, or where no
 * skipped item is: an empty folder of the source is still imported.
 */
private fun CommitImportPlanRequest.withoutKindsOutside(
    kinds: Set<String>,
): Pair<CommitImportPlanRequest, CommitImportPlanResult.Skipped?> {
    val (kept, skippedItems) = plan.items.indices.partition { index ->
        val kind = plan.items[index].request.type
            ?.toBitwardenTypeOrNull()
            ?.let { BitwardenCipher.Type.serializer().descriptor.getElementName(it.ordinal) }
        kind == null || kind in kinds
    }
    if (skippedItems.isEmpty()) {
        return this to null
    }
    val folders = plan.folders
    val parentKeyByKey = folders.associate { it.key to it.parentKey }
    fun withAncestors(keys: List<String?>): Set<String> = buildSet {
        keys.forEach { start ->
            var key = start
            // A key seen before has its ancestors in already.
            while (key != null && add(key)) {
                key = parentKeyByKey[key]
            }
        }
    }
    val keptItems = kept.map(plan.items::get)
    val skippedFolderKeys = withAncestors(skippedItems.map { plan.items[it].folderKey })
    val keptFolderKeys = withAncestors(
        keptItems.map { it.folderKey } +
            folders.map { it.key }.filter { it !in skippedFolderKeys },
    )
    val target = copy(
        plan = plan.copy(
            folders = folders.filter { it.key in keptFolderKeys },
            items = keptItems,
        ),
        onItemFailure = { index -> onItemFailure(kept[index]) },
    )
    val skipped = CommitImportPlanResult.Skipped(
        count = skippedItems.size,
        reason = CommitImportPlanResult.Skipped.Reason.KindNotInFormat,
    )
    return target to skipped
}
