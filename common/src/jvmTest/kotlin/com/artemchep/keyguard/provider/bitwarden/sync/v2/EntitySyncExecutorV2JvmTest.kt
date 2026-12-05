package com.artemchep.keyguard.provider.bitwarden.sync.v2

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

/** The [EntitySyncExecutorV2Test] case that overrides `Throwable.getLocalizedMessage`, a JVM-only member. */
class EntitySyncExecutorV2JvmTest {
    @Test
    fun `markRemoteFailure prefers localized message and falls back to message`() = runTest {
        val local = changedLocal(localId = "local-1", remoteId = "remote-1", revisionDate = T1)
        val ops = TestEntitySyncOps(listOf(local))
        val localized =
            object : RuntimeException("raw message") {
                override fun getLocalizedMessage(): String = "localized message"
            }
        val fallback =
            object : RuntimeException("raw message") {
                override fun getLocalizedMessage(): String? = null
            }

        assertEquals(
            "localized message",
            ops.markRemoteFailure(local, remoteLocal = null, error = localized).service.error?.message,
        )
        assertEquals(
            "raw message",
            ops.markRemoteFailure(local, remoteLocal = null, error = fallback).service.error?.message,
        )
    }
}
