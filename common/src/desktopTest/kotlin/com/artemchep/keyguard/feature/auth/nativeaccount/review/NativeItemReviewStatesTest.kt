package com.artemchep.keyguard.feature.auth.nativeaccount.review

import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.peopleQuery
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeConflictIndex
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeReviewTarget
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.testNativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.text
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_change_review_required_text
import com.artemchep.keyguard.test.MediumDateFormatter
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class NativeItemReviewStatesTest {
    @Test
    fun aNewRevisionConcealsTheOldValuesAndIgnoresThePreviousConfirmation() = withItem { device, target ->
        val canWrite = MutableStateFlow(true)
        val states = states(device, target, canWrite)
        val old = states.ready()
        val field = old.fields.single()
        device.saved(NativeChange.Parts(target.id, listOf(NativePartChange.Set("/name", text("New name")))))
        val hidden = assertIs<NativeReviewState.Failed>(states.first { it is NativeReviewState.Failed })
        assertEquals(Res.string.native_change_review_required_text, hidden.message)
        assertNotNull(old.resolve).invoke(field, field.alternatives.first().entry)
        hidden.retry()
        val fresh = states.ready()
        assertTrue(fresh.fields.single().read.revision > field.read.revision)
        canWrite.value = false
        val limited = states.ready { it.resolve == null }
        assertEquals(fresh.fields, limited.fields)
        val current = fresh.fields.single()
        assertNotNull(fresh.resolve).invoke(current, current.alternatives.first().entry)
        canWrite.value = true
        val writable = states.ready { it.resolve != null }
        assertEquals(fresh.fields, writable.fields)
        assertNotNull(writable.resolve).invoke(current, current.alternatives.first().entry)
        assertIs<NativeReviewState.Saved>(states.first { it != NativeReviewState.Loading })
        device.locked {
            assertTrue(it.nativeItemConflictQueries.getByAccountId(device.accountId).executeAsList().isEmpty())
        }
    }

    @Test
    fun aPartialSaveFollowsTheSameItemAndOnlyTheFinalSaveClosesTheComparison() = withItem(
        extra = { NativePartChange.Set("/name", text("Travel ${it.name}")) },
    ) { device, target ->
        val states = states(device, target)
        val original = states.ready()
        assertEquals(listOf("/name", "/notes"), original.fields.map { it.path })
        val name = original.fields.first()
        val choice = name.alternatives.single { it.entry != name.winner }
        assertNotNull(original.resolve).invoke(name, choice.entry)
        val next = states.ready { it.savedAt == 0 }
        assertEquals(choice.json, text(assertNotNull(next.title)))
        val notes = next.fields.single()
        assertEquals("/notes", notes.path)
        device.locked {
            val row = it.nativeItemConflictQueries.getByAccountId(device.accountId).executeAsOne()
            assertEquals(1L, row.fieldCount)
        }
        assertNotNull(next.resolve).invoke(notes, notes.alternatives.first().entry)
        assertIs<NativeReviewState.Saved>(states.first { it != NativeReviewState.Loading })
    }

    @Test
    fun savingPasswordVerificationClosesTheReviewWithNoPermissionToShowRemainingFields() = withItem(
        extra = { device ->
            val value = if (device.name == "A") "None" else "Password"
            NativePartChange.Set("/reprompt", text(value), whole = true)
        },
    ) { device, target ->
        assertFalse(target.reprompt)
        val states = states(device, target)
        val initial = states.ready()
        val reprompt = initial.fields.single { it.path == "/reprompt" }
        val choice = reprompt.alternatives.single { it.json == text("Password") }
        assertNotNull(initial.resolve).invoke(reprompt, choice.entry)
        assertIs<NativeReviewState.Saved>(states.first { it != NativeReviewState.Loading })
        val review = testNativeAccountSave(device.manager).review
        val index = assertIs<NativeConflictIndex.Ready>(review.index(device.accountId).first())
        val remaining = index.items.getValue(target.id)
        assertTrue(remaining.target.reprompt)
        assertEquals(1, remaining.count)
    }

    @Test
    fun losingAccessClearsTheComparisonAndClosesReviewOnRetry() = withItem { device, target ->
        val states = states(device, target)
        val old = states.ready()
        assertEquals("Travel", old.title)
        val profiles = device.database.profileQueries
        val profile = device.locked { profiles.getByAccountId(device.accountId).executeAsOne() }
        device.locked { profiles.insert(profile.data_.copy(hidden = true), device.accountId, profile.profileId) }
        val changed = assertIs<NativeReviewState.Failed>(states.first { it is NativeReviewState.Failed })
        changed.retry()
        states.first { it == NativeReviewState.Unavailable }
        device.locked { profiles.insert(profile.data_, device.accountId, profile.profileId) }
        old.refresh()
        assertIs<NativeReviewState.Unavailable>(states.first())
    }

    @Test
    fun newVerificationAndVaultLockBothRequireReentry() = withItem { device, target ->
        val original = states(device, target)
        original.ready()
        val change = NativePartChange.Set("/reprompt", text("Password"))
        device.saved(NativeChange.Parts(target.id, listOf(change)))
        val changed = assertIs<NativeReviewState.Failed>(original.first { it is NativeReviewState.Failed })
        changed.retry()
        original.first { it == NativeReviewState.Unavailable }

        val review = testNativeAccountSave(device.manager).review
        val index = assertIs<NativeConflictIndex.Ready>(review.index(device.accountId).first())
        val protected = index.items.getValue(target.id).target
        assertTrue(protected.reprompt)
        val verified = states(device, protected)
        val previous = verified.ready()
        assertEquals("Travel", previous.title)
        screenScope.coroutineContext.job.cancelAndJoin()
        previous.refresh()
        assertIs<NativeReviewState.Unavailable>(verified.first())

        val restored = NativeFakeScreen()
        try {
            val oldRoute = restored.states(device, protected, sessionId = "next")
            assertIs<NativeReviewState.Unavailable>(oldRoute.first())
        } finally {
            restored.scope.cancel()
        }
    }

    @Test
    fun theMissingAlternativeIsReadAgainAfterTheSyncAttemptEvenWithoutARevisionChange() = withItem { device, target ->
        val review = testNativeAccountSave(device.manager).review
        val field = review.conflicts(device.accountId, target.id).single()
        val other = field.alternatives.single { it.entry != field.winner }.entry.toByteArray()
        val account = device.accountId
        val bytes = device.database.nativePayloadQueries
        val held = bytes.getByEntryId(account, other).executeAsOne()
        bytes.deleteByEntryId(account, other)
        var attempts = 0
        val states = states(device, target) {
            attempts++
            if (attempts == 2) {
                device.locked { bytes.insert(account, other, held.bytes, held.state, held.receivedAt) }
            }
            true
        }
        val incomplete = states.ready()
        assertTrue(incomplete.fields.single().missing)
        assertFalse(incomplete.fields.single().complete)
        assertNotNull(incomplete.onSyncNow).invoke()
        val after = states.ready { it.syncResult != null }
        assertTrue(after.fields.single().missing)
        assertNotNull(after.onSyncNow).invoke()
        val complete = states.ready { it.fields.single().complete }
        assertNull(complete.onSyncNow)
        assertEquals(field, complete.fields.single())
        assertEquals(2, attempts)
    }

    private fun NativeFakeScreen.states(
        device: SyncDevice,
        target: NativeReviewTarget,
        canWrite: Flow<Boolean> = flowOf(true),
        sessionId: String? = "session",
        sync: suspend () -> Boolean = { error("Unexpected sync") },
    ) = NativeItemReviewStateProducer(
        scope = create(),
        route = NativeReviewRoute.Item(device.accountId, target, "session"),
        review = testNativeAccountSave(device.manager).review,
        dates = MediumDateFormatter,
        people = device.peopleQuery(),
        folderNames = { emptyMap() },
        canWrite = canWrite,
        syncing = flowOf(false),
        syncNow = sync,
    ).states(sessionId)

    private suspend fun Flow<NativeReviewState>.ready(predicate: (NativeReviewState.Conflicts) -> Boolean = { true }) =
        assertIs<NativeReviewState.Conflicts>(
            first {
                when (it) {
                    is NativeReviewState.Conflicts -> predicate(it)
                    is NativeReviewState.Failed, NativeReviewState.Saved, NativeReviewState.Unavailable -> true
                    else -> false
                }
            },
        )

    private fun withItem(
        extra: (SyncDevice) -> NativePartChange? = { null },
        block: suspend NativeFakeScreen.(SyncDevice, NativeReviewTarget) -> Unit,
    ) = runBlocking<Unit> {
        val a = firstDevice("A")
        val note = noteRow("Travel", notes = "Before")
        a.saved(NativeChange.NewItem(note))
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        // Make the displayed version deterministic, including the verification requirement.
        a.now = b.now + 1.seconds
        listOf(a, b).forEach { device ->
            val parts = listOfNotNull(NativePartChange.Set("/notes", text(device.name)), extra(device))
            device.saved(NativeChange.Parts(note.cipherId, parts))
        }
        settle(listOf(a, b))
        val review = testNativeAccountSave(a.manager).review
        val index = assertIs<NativeConflictIndex.Ready>(review.index(a.accountId).first())
        val screen = NativeFakeScreen()
        try {
            withTimeout(30.seconds) { screen.block(a, index.items.getValue(note.cipherId).target) }
            assertTrue(screen.errors.isEmpty())
        } finally {
            screen.scope.cancel()
        }
    }
}
