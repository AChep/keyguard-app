package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.P2pGroupId
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.MarkAllWatchtowerAlertAsRead
import kotlin.time.Clock

/**
 * @author Artem Chepurnyi
 */
class MarkAllWatchtowerAlertAsReadImpl(
    private val databaseManager: VaultDatabaseManager,
) : MarkAllWatchtowerAlertAsRead {
    override fun invoke(
    ): IO<Unit> = databaseManager.mutate("MarkAllWatchtowerAlertAsRead") { db ->
        db.transaction {
            db.watchtowerThreatQueries.markAllAsRead()
            db.watchtowerThreatOwnReadQueries.importRead(
                groupId = P2pGroupId.APP_LINK_ID,
                now = Clock.System.now().toEpochMilliseconds(),
            )
        }
    }
}
