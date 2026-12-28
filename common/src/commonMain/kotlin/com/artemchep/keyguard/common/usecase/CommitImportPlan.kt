package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.service.imports.ImportAttachmentSource
import com.artemchep.keyguard.common.service.imports.ImportPlan
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo

/**
 * Writes an import plan into an account: its folders, then its items with
 * their attachments, archived or trashed as the source had them.
 */
interface CommitImportPlan : (
    CommitImportPlanRequest,
) -> IO<CommitImportPlanResult> {
    /** Only accounts that require a collection are present. An empty list means no write access. */
    suspend fun destinations(accountIds: Set<String>): Map<String, List<DCollection>> = emptyMap()
}

data class CommitImportPlanRequest(
    val plan: ImportPlan,
    val accountId: AccountId,
    /**
     * The title an item with a blank one is written with: the very string
     * the review showed for it.
     */
    val untitledTitle: String,
    /**
     * Where the attachments of the plan are read from. Required if any of
     * its items has one.
     */
    val attachments: ImportAttachmentSource?,
    /**
     * The folder that the items without a planned folder go into: none, a
     * new one or an existing one of the account.
     */
    val folder: FolderInfo = FolderInfo.None,
    val collectionId: String? = null,
    /** Report the operation before it starts, without passing any vault data. */
    val onStage: (ImportCommitStage) -> Unit = {},
    /** Index in [plan], only when a particular item failed. No title travels with the exception. */
    val onItemFailure: (Int) -> Unit = {},
)

/**
 * Where an import stopped determines what it is safe to retry. No vault rows
 * have been written until [Folders] or [Save] starts. A failed [Save] may
 * have committed before the caller received its result.
 */
enum class ImportCommitStage {
    Destination,
    Attachments,
    Prepare,
    Folders,
    Save,
}

data class CommitImportPlanResult(
    val itemCount: Int,
    val folderCount: Int,
    /**
     * The items of the plan that were left out, and why; null where none
     * were.
     */
    val skipped: Skipped? = null,
) {
    data class Skipped(
        val count: Int,
        val reason: Reason,
    ) {
        enum class Reason {
            /**
             * The account's format holds no item of their kind yet: a native
             * account's format 1.
             */
            KindNotInFormat,
        }
    }
}
