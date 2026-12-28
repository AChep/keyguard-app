package com.artemchep.keyguard.feature.auth.nativeaccount

import com.artemchep.keyguard.copy.DateFormatterJvm
import com.artemchep.keyguard.feature.auth.nativeaccount.activity.NativeActivityState
import com.artemchep.keyguard.feature.auth.nativeaccount.activity.nativeActivityState
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.nativeaccount.people.ActivityChange
import com.artemchep.keyguard.provider.nativeaccount.people.NativeActivity
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.hostGrant
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.rename
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

class NativeActivityTest {
    @Test
    fun privateVaultShowsDevicesWithoutTheImplicitCollection() = runBlocking {
        val host = firstDevice()
        val peer = pairDevice(host, "B", label = "Tablet")
        host.now += 1.days
        val received = host.now
        host.removeDevice(peer.device, lost = true)
        val events = host.activity().events
        assertEquals(received, events.first().receivedAt)
        assertEquals(ActivityChange.Device(peer.device, ActivityChange.Device.Action.Lost), events.first().change)
        assertTrue(events.all { it.actor == host.person })
        assertTrue(events.any { it.change == ActivityChange.Created })
        assertFalse(events.any { it.change is ActivityChange.CollectionCreated })
        assertEquals(events, host.activity().events)
    }

    @Test
    fun hostSeesSignerAndOriginalGrantAfterRevocation() = runBlocking {
        val share = smallShare()
        val host = share.host
        host.now += 1.days
        val revoke = host.hostRemove(RemovalTarget.Revoke(share.grant))
        val events = host.activity().events
        val access = ActivityChange.Access(share.ann.person, share.family, GrantLevel.Edit, revoked = false)
        assertEquals(access, events.single { it.id == share.grant }.change)
        assertEquals(access.copy(revoked = true), events.single { it.id == revoke }.change)
        assertEquals(share.ann.person, events.single { it.id == share.ann.device }.actor)
        assertTrue(events.zipWithNext().all { (a, b) -> a.receivedAt >= b.receivedAt })
        assertEquals(events.size, events.distinctBy { it.id }.size)
    }

    @Test
    fun openLogUpdatesWhenAccessEnds() = runBlocking {
        val share = smallShare()
        val host = share.host
        val snapshots = withTimeout(10.seconds) {
            host.peopleQuery().activity(host.accountId).take(2).onEach { activity ->
                if (activity.events.none { it.change is ActivityChange.Removed }) {
                    host.hostRemove(RemovalTarget.PersonRemove(share.ann.person))
                }
            }.toList()
        }
        val removed = ActivityChange.Removed(share.ann.person)
        assertFalse(snapshots.first().events.any { it.change == removed })
        assertTrue(snapshots.last().events.any { it.change == removed })
    }

    @Test
    fun guestSeesOwnAccessWithoutOtherInvitationsOrGrants() = runBlocking {
        val share = smallShare()
        val bob = inviteGuest(share.host, "Bob")
        val other = share.host.hostCreate("Other")
        share.host.hostGrant(other, bob.person, GrantLevel.View)
        handOver(share.host, share.ann)
        val changes = share.ann.activity().events.map { it.change }
        assertEquals(
            listOf(ActivityChange.Invited(share.ann.person)),
            changes.filterIsInstance<ActivityChange.Invited>(),
        )
        assertEquals(
            listOf(ActivityChange.Access(share.ann.person, share.family, GrantLevel.Edit, revoked = false)),
            changes.filterIsInstance<ActivityChange.Access>(),
        )
        assertTrue(changes.filterIsInstance<ActivityChange.Device>().all { it.device == share.ann.device })
    }

    @Test
    fun screenGroupsReceiptsAndResolvesCurrentNames() = runBlocking {
        val share = smallShare()
        val host = share.host
        host.now += 2.days
        host.rename(share.ann.person, "Anne")
        val activity = host.activity()
        val screen = NativeFakeScreen()
        try {
            val scope = screen.create()
            val dates = DateFormatterJvm(LeContext())
            val names = mapOf(share.family.toString() to "Family")
            var requested = false
            val first = scope.nativeActivityState(activity, names, dates, 1) { requested = true }
            val page = assertIs<NativeActivityState.Content>(first)
            assertEquals("native_activity_renamed:Anne", page.days.single().rows.single().description)
            page.more?.invoke()
            assertTrue(requested)
            val all = scope.nativeActivityState(activity, names, dates, activity.events.size) {}
            val content = assertIs<NativeActivityState.Content>(all)
            assertTrue(content.days.size >= 2)
            assertEquals(null, content.more)
            val row = content.days.flatMap { it.rows }.single { it.id == share.grant.toString() }
            assertEquals("native_activity_grant_edit:Anne,Family", row.description)
            assertEquals("native_people_you", row.actor)
            assertTrue(row.time.isNotEmpty())
            assertEquals(host.person.toString(), row.avatar?.accentSeed)
        } finally {
            screen.scope.cancel()
        }
    }

    private suspend fun SyncDevice.activity(): NativeActivity = peopleQuery().activity(accountId).first()
}
