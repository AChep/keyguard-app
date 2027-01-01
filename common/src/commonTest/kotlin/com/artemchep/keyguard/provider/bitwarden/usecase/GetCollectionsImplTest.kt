package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCollection
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenCollectionRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GetCollectionsImplTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun permissionChecksReceiveFailuresWithoutPublishingAnotherCollectionList() = runTest {
        val fail = CompletableDeferred<Unit>()
        var reads = 0
        val repository = object : BitwardenCollectionRepository {
            override fun getWithRevisions() = flow {
                reads++
                emit(emptyList<Pair<BitwardenCollection, Long>>())
                fail.await()
                error("Collection read failed")
            }

            override fun get() = error("Unused")

            override fun put(model: BitwardenCollection) = error("Unused")
        }
        val getCollections = GetCollectionsImpl(
            logRepository = LogRepositoryBridge(emptyList()),
            collectionRepository = repository,
            windowCoroutineScope = object : WindowCoroutineScope, CoroutineScope by backgroundScope {},
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        val lists = mutableListOf<List<DCollection>>()
        getCollections().onEach { lists += it }.launchIn(backgroundScope)
        assertTrue(getCollections.observeResults().first().isRight())
        fail.complete(Unit)
        runCurrent()

        assertTrue(getCollections.observeResults().first().isLeft())
        assertNull(getCollections().firstOrNull())
        assertEquals(listOf(emptyList()), lists)
        assertEquals(1, reads)
    }
}
