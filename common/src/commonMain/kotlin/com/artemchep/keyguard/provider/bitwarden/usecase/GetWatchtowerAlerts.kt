package com.artemchep.keyguard.provider.bitwarden.usecase

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.CipherId
import com.artemchep.keyguard.common.model.DWatchtowerAlert
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.GetWatchtowerAlerts
import com.artemchep.keyguard.data.WatchtowerThreatQueries
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flattenConcat
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.transform

/**
 * @author Artem Chepurnyi
 */
class GetWatchtowerAlertsImpl(
    private val databaseManager: VaultDatabaseManager,
) : GetWatchtowerAlerts {
    private val sharedFlow = databaseManager.get()
        .effectMap {
            it.watchtowerThreatQueries
                .observeThreats(Dispatchers.Default)
                .map { list ->
                    list
                        .mapNotNull { item ->
                            val type = DWatchtowerAlertType.of(item.type)
                                ?: return@mapNotNull null
                            val accountId = AccountId(item.accountId!!)
                            val cipherId = CipherId(item.cipherId)
                            DWatchtowerAlert(
                                alertId = item.cipherId + "|" + item.type,
                                cipherId = cipherId,
                                accountId = accountId,
                                type = type,
                                reportedAt = item.reportedAt,
                                read = item.read,
                                version = item.version,
                            )
                        }
                }
        }
        .asFlow()
        .flattenConcat()
        .distinctUntilChanged()
        .shareIn(
            scope = GlobalScope,
            started = SharingStarted.WhileSubscribed(5000),
            replay = 1,
        )

    override fun invoke(): Flow<List<DWatchtowerAlert>> = sharedFlow
}

private const val ALERT_REFRESH_INTERVAL_MS = 50L

// Every write batch invalidates the full alert query, even when all its
// results were clean. Refresh immediately, then conflate further invalidations
// during a burst. Always read the latest state after the last write.
internal fun WatchtowerThreatQueries.observeThreats(
    dispatcher: CoroutineDispatcher,
) = getThreats()
    .asFlow()
    .conflate()
    .transform { query ->
        emit(query)
        delay(ALERT_REFRESH_INTERVAL_MS)
    }
    .mapToList(dispatcher)
