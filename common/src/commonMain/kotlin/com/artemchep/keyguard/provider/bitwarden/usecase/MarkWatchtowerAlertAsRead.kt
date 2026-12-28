package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.CipherId
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.watchtower.recordWatchtowerReads
import com.artemchep.keyguard.common.usecase.MarkWatchtowerAlertAsRead
import kotlin.time.Clock

/**
 * @author Artem Chepurnyi
 */
class MarkWatchtowerAlertAsReadImpl(
    private val databaseManager: VaultDatabaseManager,
) : MarkWatchtowerAlertAsRead {
    override fun invoke(
        cipherId: CipherId,
    ): IO<Unit> = databaseManager.mutate("MarkWatchtowerAlertAsRead") { db ->
        db.transaction {
            db.watchtowerThreatQueries.markAsRead(cipherId = cipherId.id)
            db.recordWatchtowerReads(listOf(cipherId.id), Clock.System.now().toEpochMilliseconds())
        }
    }
}
