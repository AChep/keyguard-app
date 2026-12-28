package com.artemchep.keyguard.provider.bitwarden.repository

import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import kotlinx.coroutines.flow.Flow

interface BitwardenFolderRepository : BaseRepository<BitwardenFolder> {
    /** The folders, each with the revision of its row: 0 for the other account types. */
    fun getWithRevisions(): Flow<List<Pair<BitwardenFolder, Long>>>
}
