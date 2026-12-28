package com.artemchep.keyguard.provider.bitwarden.sync.v2

import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.SyncAction
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.EntitySyncPlanBuilder
import kotlin.test.Test
import kotlin.test.assertEquals

class EntitySyncPlanBuilderV2Test {
    @Test
    fun `build plan runs snapshot metadata through the sync differ`() {
        val localClean = syncedLocal(localId = "local-a", remoteId = "remote-a")
        val localPending = localOnly(localId = "local-new")
        val serverChanged = TestServer(id = "remote-a", revisionDate = T1)
        val serverNew = TestServer(id = "remote-new", revisionDate = T1)
        val builder = EntitySyncPlanBuilder(TestSyncStrategy)

        val plan = builder.buildPlan(
            localEntities = listOf(localClean, localPending),
            serverEntities = listOf(serverChanged, serverNew),
        )

        assertEquals(
            listOf(
                SyncAction.UpdateLocally(
                    localId = "local-a",
                    serverId = "remote-a",
                ),
                SyncAction.InsertLocally(serverId = "remote-new"),
                SyncAction.PushToServer(
                    localId = "local-new",
                    serverId = null,
                ),
            ),
            plan.actions,
        )
        assertEquals(localClean, plan.localSnapshot.entitiesByLocalId["local-a"])
        assertEquals(serverChanged, plan.serverSnapshot.entitiesById["remote-a"])
    }

    @Test
    fun `build plan carries stale server observations from the sync differ`() {
        val local =
            syncedLocal(
                localId = "local-stale",
                remoteId = "remote-stale",
                revisionDate = T2,
            )
        val builder = EntitySyncPlanBuilder(TestSyncStrategy)

        val plan = builder.buildPlan(
            localEntities = listOf(local),
            serverEntities = listOf(TestServer(id = "remote-stale", revisionDate = T1)),
        )

        assertEquals(emptyList(), plan.actions)
        assertEquals(1, plan.staleServerEntities)
    }

    @Test
    fun `build plan preserves strategy flags for force refresh and force push repairs`() {
        val oldServiceVersion =
            syncedLocal(localId = "local-old-version", remoteId = "remote-old-version")
                .copy(
                    service =
                        testService(
                            remoteId = "remote-old-version",
                            remoteRevisionDate = T0,
                            version = BitwardenService.VERSION - 1,
                        ),
                )
        val forcePush =
            syncedLocal(localId = "local-force-push", remoteId = "remote-force-push")
                .copy(requiresForcePushWhenDatesMatch = true)
        val retryableError =
            syncedLocal(localId = "local-error", remoteId = "remote-error")
                .copy(
                    hasErrorOverride = true,
                    canRetryError = false,
                )
        val builder = EntitySyncPlanBuilder(TestSyncStrategy)

        val plan = builder.buildPlan(
            localEntities = listOf(oldServiceVersion, forcePush, retryableError),
            serverEntities = listOf(
                TestServer(id = "remote-old-version", revisionDate = T0),
                TestServer(id = "remote-force-push", revisionDate = T0),
                TestServer(id = "remote-error", revisionDate = T0),
            ),
        )

        assertEquals(
            listOf(
                SyncAction.UpdateLocally(
                    localId = "local-old-version",
                    serverId = "remote-old-version",
                    force = true,
                ),
                SyncAction.PushToServer(
                    localId = "local-force-push",
                    serverId = "remote-force-push",
                    force = true,
                ),
                SyncAction.UpdateLocally(
                    localId = "local-error",
                    serverId = "remote-error",
                ),
            ),
            plan.actions,
        )
    }
}
