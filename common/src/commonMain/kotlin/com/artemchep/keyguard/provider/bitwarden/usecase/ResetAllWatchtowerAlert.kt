package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.ResetAllWatchtowerAlert
import com.artemchep.keyguard.common.usecase.impl.WatchtowerResetState

/**
 * @author Artem Chepurnyi
 */
internal class ResetAllWatchtowerAlertImpl(
    private val databaseManager: VaultDatabaseManager,
    private val resetState: WatchtowerResetState,
) : ResetAllWatchtowerAlert {
    override fun invoke(
    ): IO<Unit> = databaseManager.mutate("ResetAllWatchtowerAlert") { db ->
        db.watchtowerThreatQueries.deleteAll()
        resetState.invalidate()
    }
}
