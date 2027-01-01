package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.logging.postFailure
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.common.util.withLogTimeOfFirstEvent
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenCollectionRepository
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.transformWhile

/**
 * @author Artem Chepurnyi
 */
class GetCollectionsImpl(
    private val logRepository: LogRepository,
    private val collectionRepository: BitwardenCollectionRepository,
    private val windowCoroutineScope: WindowCoroutineScope,
    private val dispatcher: CoroutineContext = Dispatchers.Default,
) : GetCollections {
    companion object {
        private const val TAG = "GetCollections.bitwarden"
    }

    private val results = collectionRepository
        .getWithRevisions()
        .map { list ->
            list
                .distinctBy { (collection, _) -> collection.collectionId to collection.accountId }
                .map { (collection, revision) -> collection.toDomain(revision) }
        }
        .withLogTimeOfFirstEvent(logRepository, TAG)
        // A shared flow does not forward upstream exceptions to its subscribers.
        .attempt()
        .onEach { result ->
            result.onLeft { logRepository.postFailure(TAG, "Could not read collections", it) }
        }
        .flowOn(dispatcher)
        .shareIn(windowCoroutineScope, SharingStarted.WhileSubscribed(5000L, replayExpirationMillis = 0), replay = 1)

    // End list reads on failure. Filtering out the last result would leave first() waiting forever.
    override fun invoke(): Flow<List<DCollection>> = results.transformWhile { result ->
        val collections = result.getOrNull() ?: return@transformWhile false
        emit(collections)
        true
    }

    override fun observeResults() = results
}
