package com.artemchep.keyguard.common.model

import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.exists
import kotlin.time.Instant

data class DFolder(
    val id: String,
    val accountId: String,
    val revisionDate: Instant,
    val service: BitwardenService,
    val deleted: Boolean,
    val synced: Boolean,
    val name: String,
    val parentId: String? = null,
    val hierarchyMode: FolderHierarchyMode = FolderHierarchyMode.Path,
    /**
     * The revision of the folder's row as it was read: a native account's
     * save is handed back where the row was written since. 0 for the other account types.
     */
    val revision: Long = 0L,
) : HasAccountId {
    companion object;

    val hasError = service.error.exists(revisionDate)

    override fun accountId(): String = accountId
}
