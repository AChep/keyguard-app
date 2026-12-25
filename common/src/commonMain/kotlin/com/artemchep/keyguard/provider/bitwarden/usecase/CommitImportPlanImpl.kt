package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.exception.NativeAttachmentNotSupportedException
import com.artemchep.keyguard.common.exception.NativeSaveRefusedException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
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
 * Creates the planned folders and items in the target account: folders one
 * batch per hierarchy level (parents resolve before children), then every
 * item in a single [createCiphers] transaction. Items the source had archived
 * or trashed are created archived or trashed in that same write.
 *
 * A plan with folders and no items is a legitimate commit — the review offers
 * it — and [createCiphers] answers an empty request list without touching the
 * vault.
 *
 * Into a native account the items are one save of that account, in the
 * selected collection. An import with attachments fails before anything is
 * written. The result counts items the account's format cannot store
 * as skipped. Folders containing only skipped items are left out.
 *
 * @param nativeKinds the kinds, as `/type` writes them, a native account
 * holds: its format's. A test narrows them to stand for a model with a kind
 * the format lacks.
 */
class CommitImportPlanImpl(
    private val resolveFolderHierarchyMode: ResolveFolderHierarchyMode,
    private val addFolder: AddFolder,
    private val addCipher: AddCipher,
    private val cryptoGenerator: CryptoGenerator,
    private val pendingUploadCoordinator: PendingUploadCoordinator,
    private val base64Service: Base64Service,
    private val getAccounts: GetAccounts,
    private val getCollections: GetCollections,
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
        val (plan, skipped, destination) = planFor(request)
        val folderHierarchyMode = resolveFolderHierarchyMode(request.accountId)
            .bind()
        val staging = ImportAttachmentStaging(
            accountId = request.accountId,
            pendingUploadCoordinator = pendingUploadCoordinator,
            cryptoGenerator = cryptoGenerator,
            base64Service = base64Service,
        )
        val (requests, folderCount) = staging.discardOnFailure {
            // Staged before anything is written, so a file that can no longer be
            // read fails the import without leaving folders behind. The files
            // are encrypted as they are read, never written out in plaintext.
            val stagedAttachments = if (plan.items.all { it.attachments.isEmpty() }) {
                plan.items.map { emptyList() }
            } else {
                val source = checkNotNull(request.attachments) {
                    "The source of a plan with attachments is no longer open."
                }
                staging.stage(plan, source)
            }
            val targetFolder = request.folder.toPlannedFolderOrNull(plan)
            val folderIdByKey = createPlannedFolders(
                folders = plan.folders + listOfNotNull(targetFolder),
                accountId = request.accountId,
                addFolder = addFolder,
                hierarchyMode = folderHierarchyMode,
            )
            val targetFolderId = when (val folder = request.folder) {
                FolderInfo.None -> null
                is FolderInfo.New -> folderIdByKey[targetFolder?.key]
                is FolderInfo.Id -> folder.id
            }
            val requests = plan.toCreateRequests(
                accountId = request.accountId,
                folderIdByKey = folderIdByKey,
                untitledTitle = request.untitledTitle,
                folderId = targetFolderId,
                destination = destination,
            ).zip(stagedAttachments) { createRequest, staged ->
                if (staged.isEmpty()) {
                    return@zip createRequest
                }
                createRequest.copy(
                    attachments = staged.toPersistentList(),
                )
            }
            requests to folderIdByKey.size
        }
        // From here on the files are the vault's: it deletes them if writing the
        // items fails, and must keep them if it wrote the items and the call
        // fails after all, e.g. when cancelled. Whatever a failure before the
        // write leaves behind is ciphertext under a key nobody saved, which the
        // sweep of a sync removes once it is a day old.
        addCipher.createCiphers(
            requests = requests,
            cryptoGenerator = cryptoGenerator,
        ).bind()
        CommitImportPlanResult(
            itemCount = requests.size,
            folderCount = folderCount,
            skipped = skipped,
        )
    }

    private data class TargetPlan(
        val plan: ImportPlan,
        val skipped: CommitImportPlanResult.Skipped? = null,
        val destination: DCollection? = null,
    )

    /**
     * The plan to write into the request's account, with the items it leaves out:
     * into a native account, the items of a kind its format holds. Fails before
     * anything is written where a native account would take a file.
     */
    private suspend fun planFor(
        request: CommitImportPlanRequest,
    ): TargetPlan {
        val accountId = request.accountId.id
        val writable = destinations(setOf(accountId))[accountId] ?: return TargetPlan(request.plan)
        // Before the attachment check, so a skipped item's file fails nothing.
        val (plan, skipped) = request.plan.withoutKindsOutside(nativeKinds)
        if (plan.items.any { it.attachments.isNotEmpty() }) {
            // A native account takes no file yet: fail before anything is written.
            throw NativeAttachmentNotSupportedException()
        }
        // Validate the reviewed destination again before writing even the first folder.
        val destination = if (plan.items.isEmpty()) null else writable.destination(request.collectionId)
        return TargetPlan(plan, skipped, destination)
    }

    private fun List<DCollection>.destination(selected: String?): DCollection {
        if (selected == null && size > 1) throw NativeSaveRefusedException(NativeRefusal.CollectionNotNamed)
        return singleOrNull { selected == null || it.id == selected }
            ?: throw NativeSaveRefusedException(NativeRefusal.NoEdit)
    }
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
private fun ImportPlan.withoutKindsOutside(
    kinds: Set<String>,
): Pair<ImportPlan, CommitImportPlanResult.Skipped?> {
    val (keptItems, skippedItems) = items.partition { item ->
        val kind = item.request.type
            ?.toBitwardenTypeOrNull()
            ?.let { BitwardenCipher.Type.serializer().descriptor.getElementName(it.ordinal) }
        kind == null || kind in kinds
    }
    if (skippedItems.isEmpty()) {
        return this to null
    }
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
    val skippedFolderKeys = withAncestors(skippedItems.map { it.folderKey })
    val keptFolderKeys = withAncestors(
        keptItems.map { it.folderKey } +
            folders.map { it.key }.filter { it !in skippedFolderKeys },
    )
    val plan = copy(
        folders = folders.filter { it.key in keptFolderKeys },
        items = keptItems,
    )
    val skipped = CommitImportPlanResult.Skipped(
        count = skippedItems.size,
        reason = CommitImportPlanResult.Skipped.Reason.KindNotInFormat,
    )
    return plan to skipped
}
