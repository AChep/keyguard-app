package com.artemchep.keyguard.provider.bitwarden.usecase.util

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.bitwarden.Folder
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRead
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRowKind
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.nativeAccountIds
import com.artemchep.keyguard.provider.nativeaccount.save.nativeFolderChanges
import com.artemchep.keyguard.provider.nativeaccount.save.requireSaved
import kotlin.time.Clock

/**
 * Changes stored folders with a transform, under the vault's lock.
 *
 * A folder of a native account is an item of the person's private part: it is not written
 * here, its account's save is given the changes at the parts the caller means. It gets no
 * revision date of the modifier's.
 *
 * @author Artem Chepurnyi
 */
class ModifyFolderById(
    private val modifyDatabase: ModifyDatabase,
    private val nativeSave: NativeAccountSave,
) {
    companion object {
        private const val TAG = "ModifyFolderById.bitwarden"
    }

    /**
     * @property native the folders of native accounts the call wrote through their save.
     */
    class Result(
        val native: Set<String>,
    )

    /**
     * @param parts what the call means of a folder of a native account.
     * @param reads the revision each folder had where the caller decided on what a screen
     * read earlier, by folder id; a native folder whose revision is another hands the call
     * back.
     */
    operator fun invoke(
        folderIds: Set<String>,
        parts: FolderParts,
        checkIfStub: Boolean = true,
        checkIfChanged: Boolean = true,
        reads: Map<String, Long> = emptyMap(),
        transform: suspend (Folder) -> Folder,
    ): IO<Result> = modifyDatabase { database ->
        val dao = database.folderQueries
        val now = Clock.System.now()
        val rows = dao
            .get()
            .executeAsList()
            .filter {
                it.folderId in folderIds
            }
        // A native folder is known by its account's token, read under the lock.
        val nativeAccountIds = database.nativeAccountIds(rows.map { it.accountId })
        val nativeModels = mutableListOf<Pair<Folder, Folder>>()
        val models = rows
            .mapNotNull { model ->
                // If the folder was not properly decoded, then
                // prevent it from being pushed to backend.
                val service = model.data_.service
                if (checkIfStub && !service.canEdit()) {
                    return@mapNotNull null
                }
                var new = model
                new = transform(new)
                if (model.accountId in nativeAccountIds) {
                    // A delete changes the folder whatever the transform did.
                    if (parts is FolderParts.Delete || new != model) nativeModels += model to new
                    return@mapNotNull null
                }
                // If the folder was not changed, then we do not need to
                // update it in the database.
                if (checkIfChanged && new == model) {
                    return@mapNotNull null
                }

                new = new.copy(
                    data_ = new.data_.copy(
                        revisionDate = now,
                    ),
                )
                new
            }
        if (models.isEmpty() && nativeModels.isEmpty()) {
            return@modifyDatabase ModifyDatabase.Result(
                changedAccountIds = emptySet(),
                value = Result(native = emptySet()),
            )
        }
        // All of the call, or none: a native save that is not saved
        // throws, which rolls back the rows of every account.
        dao.transaction {
            models.forEach { folder ->
                dao.insert(
                    folderId = folder.folderId,
                    accountId = folder.accountId,
                    data = folder.data_,
                )
            }
            nativeModels
                .groupBy { (model, _) -> model.accountId }
                .forEach { (accountId, pairs) -> saveNative(database, accountId, pairs, parts, reads) }
        }

        val changedAccountIds = (models + nativeModels.map { it.first })
            .map { AccountId(it.accountId) }
            .toSet()
        ModifyDatabase.Result(
            changedAccountIds = changedAccountIds,
            value = Result(native = nativeModels.mapTo(mutableSetOf()) { it.first.folderId }),
        )
    }

    /** The folders of one native account of the call as one save. */
    private fun saveNative(
        database: Database,
        accountId: String,
        pairs: List<Pair<Folder, Folder>>,
        parts: FolderParts,
        reads: Map<String, Long>,
    ) {
        val save = NativeSave(
            changes = pairs.mapNotNull { (model, new) -> nativeChange(model, new, parts) },
            reads = pairs.mapNotNull { (model, _) ->
                val revision = reads[model.folderId] ?: return@mapNotNull null
                NativeRead(NativeRowKind.Folder, model.folderId, revision)
            },
        )
        nativeSave.inTransaction(database, accountId, save).requireSaved()
    }

    /**
     * A name the folder has as well, one another device gave it at the same time, is not in the
     * way of a change: no screen shows it, and the new name, or the deletion, settles both. The
     * row's revision still hands back a change decided on an older name.
     */
    private fun nativeChange(
        model: Folder,
        new: Folder,
        parts: FolderParts,
    ): NativeChange? = when (parts) {
        is FolderParts.Delete -> NativeChange.DeleteFolder(
            folderId = model.folderId,
            withItems = parts.withItems,
            shown = true,
        )

        is FolderParts.Of -> nativeFolderChanges(
            before = model.data_,
            after = new.data_,
            pointers = parts.parts.mapTo(mutableSetOf()) { it.pointer },
        )
            .takeIf { it.isNotEmpty() }
            ?.let { changes -> NativeChange.Folder(model.folderId, changes, shown = true) }
    }
}
