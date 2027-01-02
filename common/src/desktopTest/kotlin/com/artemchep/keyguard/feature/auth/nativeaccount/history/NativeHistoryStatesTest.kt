package com.artemchep.keyguard.feature.auth.nativeaccount.history

import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.peopleQuery
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistoryItem
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistorySource
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.hostGrant
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.keptRowOf
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAskKind
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.historyItem
import com.artemchep.keyguard.provider.nativeaccount.testNativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.text
import com.artemchep.keyguard.test.MediumDateFormatter
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

class NativeHistoryStatesTest {
    @Test
    fun liveEditsAreGroupedByLocalReceiptAndPrivateChangesStaySeparate() = withScreen {
        val a = firstDevice()
        val note = noteRow("Trip", notes = "Never shown")
        val id = note.cipherId
        a.saved(NativeChange.NewItem(note))
        val item = a.historyItem(id)
        val states = states(a, item)
        val first = states.ready()
        assertEquals("Trip", first.title)
        assertFalse(first.partial)
        assertEquals(1, first.days.size)
        a.now += 2.days
        val change = NativePartChange.Set("/notes", text("Hidden content"))
        val saved = a.saved(NativeChange.Parts(id, listOf(change)))
        val event = saved.entries.single().toString()
        val shared = states.ready { it.days.first().rows.first().id == event }
        assertEquals(2, shared.days.size)
        val row = shared.days.first().rows.first()
        assertEquals("native_people_you", row.actor)
        assertTrue("notes" in row.summary)
        assertFalse("Hidden content" in row.summary)
        assertFalse(row.personal)
        assertTrue(shared.days.first().date.startsWith("medium:"))
        a.saved(NativeChange.View(id, listOf(NativePartChange.Set("/favorite", "true"))))
        val personal = states.ready { it.days.first().rows.first().personal }
        assertTrue("native_history_favorite" in personal.days.first().rows.first().summary)
        assertEquals(row.id, personal.days.first().rows[1].id)
        assertTrue(persisted.isEmpty())
        assertTrue(copied.isEmpty())
    }

    @Test
    fun missingEarlierChangesCanArriveAndAProtectedVisitCannotSurviveLock() = withScreen {
        val a = firstDevice()
        val id = noteRow("Home").also { a.saved(NativeChange.NewItem(it)) }.cipherId
        val item = a.historyItem(id)
        val history = testNativeAccountSave(a.manager).history
        val current = assertIs<NativeHistorySource.Current>(
            history.observe(item).first(),
        )
        val key = current.keys.last()
        val collection = checkNotNull(key.collection).toByteArray()
        val target = key.item.toByteArray()
        val states = states(a, item)
        states.ready()
        a.locked { it.nativeAskQueries.insert(a.accountId, collection, target, NativeAskKind.HEADER, byteArrayOf(1)) }
        states.ready { it.partial }
        a.locked { it.nativeAskQueries.deleteByItem(a.accountId, collection, target) }
        states.ready { !it.partial }
        a.saved(NativeChange.Parts(id, listOf(NativePartChange.Set("/reprompt", text("Password")))))
        states.first { it == NativeHistoryState.Restricted }
        val fresh = a.historyItem(id)
        assertTrue(fresh.reprompt)
        val protected = states(a, fresh)
        protected.ready()
        screenScope.coroutineContext.job.cancelAndJoin()
        assertIs<NativeHistoryState.Restricted>(protected.first())
        assertIs<NativeHistoryState.Restricted>(states(a, fresh, session = "another").first())
    }

    @Test
    fun aViewOnlyMemberSeesCurrentNamesAndLosesTheTimelineWhenTheGrantEnds() = withScreen {
        val host = shareableHost()
        val home = host.hostCreate("Household")
        val reader = inviteGuest(host, "Reader")
        val grant = host.hostGrant(home, reader.person, GrantLevel.View)
        val note = noteRow("Travel")
        host.saved(NativeChange.NewItem(note, home.toString()))
        host.saved(NativeChange.View(note.cipherId, listOf(NativePartChange.Set("/favorite", "true"))))
        handOver(host, reader)
        val item = reader.historyItem(note.cipherId)
        val people = reader.peopleQuery().people(reader.accountId).first()
        val owner = people.single { it.id == host.person }
        val authors = MutableStateFlow(listOf(owner.copy(name = null)))
        val states = states(reader, item, authors)
        val initial = states.ready()
        assertEquals("Household", initial.collection)
        val row = initial.days.single().rows.single()
        assertFalse(row.personal)
        assertEquals("native_person_unnamed", row.actor)
        authors.value = listOf(owner.copy(name = "Marta", devices = owner.devices.map { it.copy(label = "Tablet") }))
        val renamed = states.ready { it.days.single().rows.single().actor == "Marta" }
        assertEquals("Tablet", renamed.days.single().rows.single().device)
        authors.value = emptyList()
        val unknown = states.ready { it.days.single().rows.single().avatar == null }
        assertTrue(unknown.days.single().rows.single().device.startsWith("native_device_label"))
        host.hostRemove(RemovalTarget.Revoke(grant))
        handOver(host, reader)
        states.first { it == NativeHistoryState.Restricted }
        assertNotNull(reader.locked { reader.keptRowOf(home, note.cipherId) })
        authors.value = people
        assertIs<NativeHistoryState.Restricted>(states.first())
    }

    @Test
    fun aTransientReadFailureCanRetryButAHiddenProfileEndsTheVisit() = withScreen {
        val a = firstDevice()
        val id = noteRow("Home").also { a.saved(NativeChange.NewItem(it)) }.cipherId
        val item = a.historyItem(id)
        a.manager.failNext("NativeReview", IllegalStateException("Transient"))
        val states = states(a, item)
        val error = assertIs<NativeHistoryState.Failed>(states.first { it != NativeHistoryState.Loading })
        error.retry()
        states.ready()
        val profiles = a.database.profileQueries
        val row = a.locked { profiles.getByAccountId(a.accountId).executeAsOne() }
        a.locked { profiles.insert(row.data_.copy(hidden = true), a.accountId, row.profileId) }
        states.first { it == NativeHistoryState.Restricted }
        a.locked { profiles.insert(row.data_, a.accountId, row.profileId) }
        error.retry()
        assertIs<NativeHistoryState.Restricted>(states.first())
    }

    private fun NativeFakeScreen.states(
        device: SyncDevice,
        item: NativeHistoryItem,
        authors: Flow<List<NativePerson>> = device.peopleQuery().people(item.accountId),
        session: String = "this",
    ) = NativeHistoryStateProducer(
        create(),
        NativeHistoryRoute(item, "this"),
        testNativeAccountSave(device.manager).history,
        MediumDateFormatter,
        authors,
    ).states(session)

    private suspend fun Flow<NativeHistoryState>.ready(predicate: (NativeHistoryState.Content) -> Boolean = { true }) =
        assertIs<NativeHistoryState.Content>(
            first { state ->
                when (state) {
                    NativeHistoryState.Loading -> false
                    is NativeHistoryState.Content -> predicate(state)
                    else -> true
                }
            },
        )

    private fun withScreen(block: suspend NativeFakeScreen.() -> Unit) = runBlocking {
        val screen = NativeFakeScreen()
        try {
            withTimeout(30.seconds) { screen.block() }
            assertTrue(screen.errors.isEmpty(), screen.errors.toString())
        } finally {
            screen.scope.cancel()
        }
    }
}
