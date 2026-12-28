package com.artemchep.keyguard.provider.bitwarden.mapper

import com.artemchep.keyguard.common.model.DFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder

/** The folder with [revision], the revision of its row as read (`folder.revision`). */
fun BitwardenFolder.toDomain(
    revision: Long = 0L,
): DFolder {
    return DFolder(
        id = folderId,
        accountId = accountId,
        revisionDate = revisionDate,
        service = service,
        name = name,
        parentId = parentId,
        hierarchyMode = hierarchyMode,
        deleted = service.deleted,
        synced = !service.deleted &&
                revisionDate == service.remote?.revisionDate,
        revision = revision,
    )
}
