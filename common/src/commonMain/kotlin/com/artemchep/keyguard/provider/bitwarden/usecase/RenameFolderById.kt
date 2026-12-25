package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.map
import com.artemchep.keyguard.common.usecase.RenameFolderById
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.name
import com.artemchep.keyguard.provider.bitwarden.usecase.util.FolderPart
import com.artemchep.keyguard.provider.bitwarden.usecase.util.FolderParts
import com.artemchep.keyguard.provider.bitwarden.usecase.util.ModifyFolderById

/**
 * @author Artem Chepurnyi
 */
class RenameFolderByIdImpl(
    private val modifyFolderById: ModifyFolderById,
) : RenameFolderById {
    companion object {
        private const val TAG = "RenameFolderById.bitwarden"
    }

    override fun invoke(
        folderIdsToNames: Map<String, String>,
    ): IO<Unit> = performRenameFolder(
        folderIdsToNames = folderIdsToNames,
        reads = emptyMap(),
    )

    // The dialog showed the folders' names: it gives the revisions it read.
    override fun withReads(
        folderIdsToNames: Map<String, String>,
        reads: Map<String, Long>,
    ): IO<Unit> = performRenameFolder(
        folderIdsToNames = folderIdsToNames,
        reads = reads,
    )

    private fun performRenameFolder(
        folderIdsToNames: Map<String, String>,
        reads: Map<String, Long>,
    ) = modifyFolderById(
        folderIdsToNames
            .keys,
        parts = FolderParts.Of(setOf(FolderPart.Name)),
        reads = reads,
    ) { model ->
        val newName = folderIdsToNames.getValue(model.folderId)

        var new = model
        new = new.copy(
            data_ = BitwardenFolder.name.set(new.data_, newName),
        )
        new
    }.map { }
}
