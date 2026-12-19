package com.artemchep.keyguard.common.service.autofill

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSecret.Uri.MatchType
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.service.session.testMasterSessionKey
import com.artemchep.keyguard.common.usecase.CipherSnapshot
import com.artemchep.keyguard.common.usecase.CipherSnapshotKey
import com.artemchep.keyguard.test.createSecret
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
internal class AutofillIndexSyncTest : AutofillIndexTestFixture() {
    private val unlocked = testMasterSessionKey()
    private val sessions = MutableStateFlow<MasterSession>(MasterSession.Empty())
    private val modes = MutableStateFlow(MatchType.Domain)
    private val cipher = createSecret(id = item.cipherId, accountId = item.accountId, name = item.name)
    private val snapshot = CipherSnapshot(cipher, CipherSnapshotKey(cipher.id, 1))
    private val source = object : AutofillIndexSource {
        override val snapshots = MutableStateFlow(listOf(snapshot))

        override suspend fun visibleCiphers(snapshots: List<CipherSnapshot>) =
            snapshots.map { it.cipher }
    }

    @AfterTest
    fun closeSession() {
        unlocked.session.close()
    }

    private fun TestScope.startSync(beforeProject: suspend (MatchType) -> Unit = {}) {
        backgroundScope.launch {
            index.sync(
                sessions = sessions,
                modes = modes,
                suffixVersion = "suffix-list",
                source = { source },
                project = { ciphers, mode ->
                    beforeProject(mode)
                    ciphers.map { item.copy(name = it.name) }
                },
                onFailure = { _, error -> throw error },
            )
        }
        runCurrent()
    }

    @Test
    fun `starting enabled creates the first index without a settings toggle`() = runTest {
        // Simulate Android's default on a fresh database, before setEnabled has ever run.
        settings.setAutofillLockedSuggestions(true).bind()
        assertEquals(0L, count("autofillIndexState"))
        sessions.value = unlocked
        startSync()
        assertEquals(listOf(item), index.matching(listOf(hash), stamp).bind())
    }

    @Test
    fun `an enabled index collects only while unlocked and retains published rows on lock`() = runTest {
        startSync()
        assertEquals(0, sessions.subscriptionCount.value)
        index.setEnabled(true).bind()
        runCurrent()
        assertEquals(0, source.snapshots.subscriptionCount.value)
        sessions.value = unlocked
        runCurrent()
        assertEquals(1, source.snapshots.subscriptionCount.value)
        assertEquals(listOf(item), index.matching(listOf(hash), stamp).bind())

        sessions.value = MasterSession.Empty()
        runCurrent()
        assertEquals(0, source.snapshots.subscriptionCount.value)
        source.snapshots.value = emptyList()
        runCurrent()
        assertEquals(listOf(item), index.matching(listOf(hash), stamp).bind())

        modes.value = MatchType.Host
        runCurrent()
        assertEquals(0, source.snapshots.subscriptionCount.value)
        assertEquals(0L, count("autofillItem"))
    }

    @Test
    fun `locking during a rebuild discards invalidated labels and cancels the old writer`() = runTest {
        index.setEnabled(true).bind()
        sessions.value = unlocked
        var rebuilding = false
        startSync {
            if (rebuilding) awaitCancellation()
        }
        assertEquals(1L, count("autofillItem"))
        rebuilding = true
        index.invalidate()
        runCurrent()
        assertTrue(index.matching(listOf(hash), stamp).bind().isEmpty())

        unlocked.session.retire()
        sessions.value = MasterSession.Empty()
        runCurrent()
        assertEquals(0, source.snapshots.subscriptionCount.value)
        assertEquals(0L, count("autofillItem"))
        assertEquals(0L, count("autofillTarget"))
    }

    @Test
    fun `a mode change cancels the old projection before publishing the replacement`() = runTest {
        index.setEnabled(true).bind()
        sessions.value = unlocked
        val events = mutableListOf<String>()
        startSync { mode ->
            events += mode.name
            if (mode == MatchType.Domain) {
                try {
                    awaitCancellation()
                } finally {
                    events += "cancelled"
                }
            }
        }
        modes.value = MatchType.Host
        runCurrent()
        assertEquals(listOf("Domain", "cancelled", "Host"), events)
        assertTrue(index.matching(listOf(hash), stamp).bind().isEmpty())
        val hostStamp = autofillIndexStamp("suffix-list", MatchType.Host)
        assertEquals(listOf(item), index.matching(listOf(hash), hostStamp).bind())
    }

    @Test
    fun `opting out during a rebuild stops the writer and opting in uses the latest snapshot`() = runTest {
        index.setEnabled(true).bind()
        sessions.value = unlocked
        var attempts = 0
        startSync {
            if (++attempts == 2) awaitCancellation()
        }
        assertEquals(listOf(item), index.matching(listOf(hash), stamp).bind())
        index.invalidate()
        runCurrent()
        assertEquals(2, attempts)
        assertTrue(index.matching(listOf(hash), stamp).bind().isEmpty())

        index.setEnabled(false).bind()
        runCurrent()
        assertEquals(0, sessions.subscriptionCount.value)
        assertEquals(0, source.snapshots.subscriptionCount.value)
        assertEquals(0L, count("autofillItem"))
        assertEquals(0L, count("autofillTarget"))

        val changed = cipher.copy(name = "Changed")
        source.snapshots.value = listOf(CipherSnapshot(changed, CipherSnapshotKey(changed.id, 2)))
        index.setEnabled(true).bind()
        runCurrent()
        assertEquals(listOf(item.copy(name = changed.name)), index.matching(listOf(hash), stamp).bind())
    }
}
