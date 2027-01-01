package com.artemchep.keyguard.feature.auth.nativeaccount.people

import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.feature.auth.keyguard.keyguardTestProxy
import com.artemchep.keyguard.feature.auth.nativeaccount.NATIVE_HOST_PASSWORD_KEY
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountPairRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.SmallShare
import com.artemchep.keyguard.feature.auth.nativeaccount.accountChanges
import com.artemchep.keyguard.feature.auth.nativeaccount.answerPassword
import com.artemchep.keyguard.feature.auth.nativeaccount.assertQuiet
import com.artemchep.keyguard.feature.auth.nativeaccount.click
import com.artemchep.keyguard.feature.auth.nativeaccount.closeDuringDialog
import com.artemchep.keyguard.feature.auth.nativeaccount.collections
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.NativeCollectionRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeAccountDevicesState
import com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeDeviceDetailsRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.devices.nativeAccountDevicesStateProducer
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeActions
import com.artemchep.keyguard.feature.auth.nativeaccount.people
import com.artemchep.keyguard.feature.auth.nativeaccount.shortId
import com.artemchep.keyguard.feature.auth.nativeaccount.smallShare
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationState
import com.artemchep.keyguard.feature.confirmation.confirmationStateProducer
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.HostStatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.Planned
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalPlan
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.host.NativeRemovalPreviewAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.pairing.PASSWORD_A
import com.artemchep.keyguard.provider.nativeaccount.pairing.showingDevice
import com.artemchep.keyguard.provider.nativeaccount.pairing.statementIds
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeerPresence
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.share.command
import com.artemchep.keyguard.provider.nativeaccount.share.createCollection
import com.artemchep.keyguard.provider.nativeaccount.share.grant
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.hostGrant
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.removalPreview
import com.artemchep.keyguard.provider.nativeaccount.share.removalPreviewAnswer
import com.artemchep.keyguard.provider.nativeaccount.share.rename
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.share.state
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.laterBuildSettings
import com.artemchep.keyguard.provider.nativeaccount.sync.link
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_device_cut_off
import com.artemchep.keyguard.res.native_grant_level_edit
import com.artemchep.keyguard.res.native_grant_level_view
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.SimpleNote
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * The people screen of a native account, for its host: each person with what they may read and
 * their devices in the shape of the linked devices kit, this device's person first with the
 * devices screen's own rows; the menus each role allows; and each menu's command reached through
 * the same dialogs as before, with the result in what the screen shows afterwards.
 */
@Suppress("LargeClass", "TooManyFunctions") // The cases, and the screen's helpers.
class NativeAccountPeopleStateProducerTest {
    // ---------------------------------------------------------------- what the screen shows

    @Test
    fun `you come first with the devices screen's devices, then the guests by name with their devices`() = runBlocking {
        val host = showingDevice("H", type = AccountType.Shareable)
        pairDevice(host, "H2", label = "Pixel 9", platform = "android")
        val ben = inviteGuest(host, "Ben", label = "Work laptop", platform = "linux")
        val ann = inviteGuest(host, "ann")
        val screen = NativeFakeScreen()
        try {
            val state = screen.people(host)
            // Names whatever their case.
            assertEquals(listOf(host.person, ann.person, ben.person).map { it.toString() }, state.people.map { it.id })
            val you = state.people.first()
            assertEquals("native_people_you", you.badge)
            assertEquals("native_person_access_all", you.text)
            assertEquals(listOf("rename"), you.dropdown.ids())
            // Exactly the devices screen's rows and menus, this device first.
            val devices = screen.devicesOf(host)
            val expected = listOf(devices.thisDevice) + devices.peers + devices.removed
            assertEquals(expected.map { it.withoutMenu() }, you.devices.map { it.withoutMenu() })
            assertEquals(expected.map { it.dropdown.ids() }, you.devices.map { it.dropdown.ids() })
            assertEquals(listOf("remove_self"), you.devices.first().dropdown.ids())
            // A guest's device: what its `deviceAdd` calls it, its platform, and that it was never met.
            val benDevice = state.person(ben.person).devices.single()
            benDevice.details?.onClick?.invoke()
            assertEquals(NativeDeviceDetailsRoute(host.accountId, ben.device), screen.routes.single())
            assertEquals("Work laptop", benDevice.label)
            assertEquals("linux", benDevice.platform)
            assertFalse(benDevice.isThisDevice)
            assertEquals("app_link_device_never_seen", benDevice.statusText)
            assertEquals(KeyguardDevicesState.Health.NEUTRAL, benDevice.health)
            val annDevice = state.person(ann.person).devices.single()
            assertEquals("native_device_label:${shortId(ann.device)}", annDevice.label)
            assertEquals("", annDevice.platform)
            // The guests' devices, none connected.
            assertEquals("native_devices_connected_plural:0,2", state.header?.upToDateText)
            assertEquals(KeyguardDevicesState.Health.NEUTRAL, state.header?.health)
            screen.assertQuiet()
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `guests with the same name have distinct labels and keep their initials`() = runBlocking {
        val small = smallShare()
        val other = inviteGuest(small.host, "Ann")
        val screen = NativeFakeScreen()
        try {
            val state = screen.people(small.host)
            listOf(small.ann, other).forEach { guest ->
                val row = state.person(guest.person)
                assertEquals("generic_detail_pair:Ann,${shortId(guest.person)}", row.name)
                assertEquals("An", row.initials)
            }
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `a guest says what they may read, or that they may read nothing, and a removed person is apart, read-only`() =
        runBlocking {
            val small = smallShare()
            val ben = inviteGuest(small.host, "Ben")
            val cid = inviteGuest(small.host, "Cid")
            small.host.hostRemove(RemovalTarget.PersonRemove(cid.person))
            val screen = NativeFakeScreen()
            try {
                val state = screen.people(small.host)
                val ids = listOf(small.host.person, small.ann.person, ben.person).map { it.toString() }
                assertEquals(ids, state.people.map { it.id })
                val ann = state.person(small.ann.person)
                assertEquals("Ann", ann.name)
                assertNull(ann.badge)
                assertEquals("native_person_access_edit:Family", ann.text)
                // An avatar as an account's: initials of the name, an accent by the person's id.
                assertEquals("An", ann.initials)
                assertEquals(small.ann.person.toString(), ann.accentSeed)
                assertEquals("native_person_no_access", state.person(ben.person).text)
                val removed = state.removed.single()
                assertEquals(cid.person.toString(), removed.id)
                assertEquals("native_person_removed", removed.badge)
                assertNull(removed.text)
                assertEquals(emptyList(), removed.dropdown)
                val device = removed.devices.single()
                assertEquals("native_device_removed", device.statusText)
                assertNull(device.health)
                assertEquals(emptyList(), device.dropdown)
                // Only the active guests' devices count.
                assertEquals("native_devices_connected_plural:0,2", state.header?.upToDateText)
                screen.assertQuiet()
            } finally {
                screen.scope.cancel()
            }
        }

    @Test
    fun `a guest's device with a running session shows as connected, in its row and the header`() = runBlocking {
        val small = smallShare()
        val screen = NativeFakeScreen()
        val running = link(small.host, small.ann, AtomicLong())
        try {
            val state = withTimeout(30.seconds) {
                screen.peopleFlow(small.host).first { state ->
                    state.person(small.ann.person).devices.single().health == KeyguardDevicesState.Health.OK
                }
            }
            assertEquals("native_device_connected", state.person(small.ann.person).devices.single().statusText)
            assertEquals(KeyguardDevicesState.Health.OK, state.header?.health)
            assertEquals("native_devices_connected_plural:1,1", state.header?.upToDateText)
        } finally {
            running.link.cut()
            running.jobs.forEach { it.cancelAndJoin() }
            screen.scope.cancel()
        }
    }

    @Test
    fun `alone, the host is offered to invite a person, who is named, then shown a code`() = runBlocking {
        val host = showingDevice("H", type = AccountType.Shareable)
        val screen = NativeFakeScreen()
        try {
            val state = screen.people(host)
            assertEquals(listOf(host.person.toString()), state.people.map { it.id })
            assertFalse(state.hasGuests)
            assertNull(state.header)
            screen.answers += { args ->
                assertEquals("native_pair_invite_title", args.title)
                ConfirmationResult.Confirm(mapOf("name" to "Ben"))
            }
            screen.click(state.onInvite!!)
            assertEquals(NativeAccountPairRoute(host.accountId, invitee = "Ben"), screen.routes.single())
            screen.assertQuiet()
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `only an active device of the host of a shareable account lists the people`() = runBlocking {
        val privateDevice = firstDevice("A")
        val small = smallShare()
        val host = shareableHost("H1")
        val h2 = pairDevice(host, "H2")
        assertIs<NativeHostAnswer.Signed>(h2.removeDevice(h2.device))
        val screen = NativeFakeScreen()
        try {
            listOf(privateDevice, small.ann, h2).forEach { device ->
                assertEquals(NativeAccountPeopleState.Empty, screen.people(device))
            }
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `connecting a guest leaves the other people and menus intact`() = runBlocking {
        val small = smallShare()
        val ben = inviteGuest(small.host, "Ben")
        val screen = NativeFakeScreen()
        val presence = MutableStateFlow<Map<Id, NativePeerPresence>>(emptyMap())
        try {
            val states = screen.create()
                .nativeAccountPeopleStateProducer(
                    changes = small.host.accountChanges(small.host.nativeActions(presence)),
                    tokenFlow = flowOf(small.host.token),
                )
                .mapNotNull { (it as? Loadable.Ok)?.value }
                .stateIn(screen.scope)
            val before = states.value
            presence.value = mapOf(small.ann.device to NativePeerPresence(connected = true, lastMet = null))
            val after = withTimeout(10.seconds) { states.first { it !== before } }
            assertNotSame(before.person(small.ann.person), after.person(small.ann.person))
            assertSame(before.person(ben.person), after.person(ben.person))
            assertSame(before.person(small.host.person), after.person(small.host.person))
        } finally {
            screen.scope.cancel()
        }
    }

    // ---------------------------------------------------------------- the menus of each role

    @Test
    fun `a guest's menu gives access where there is a collection, opens each they can read, and removes them`() =
        runBlocking {
            val small = smallShare()
            val ben = inviteGuest(small.host, "Ben")
            val alone = shareableHost("H1")
            val cid = inviteGuest(alone, "Cid")
            val screen = NativeFakeScreen()
            try {
                val state = screen.people(small.host)
                val ann = state.person(small.ann.person)
                assertEquals(listOf("rename", "grant", "collection.${small.family}", "remove"), ann.dropdown.ids())
                assertTrue(ann.dropdown[ann.dropdown.lastIndex - 1] is ContextItem.Section)
                assertTrue(ann.dropdown[ann.dropdown.lastIndex - 2] is FlatItemAction)
                val family = ann.dropdown.action("collection.${small.family}")
                assertEquals(TextHolder.Value("Family"), family.title)
                assertEquals(TextHolder.Res(Res.string.native_grant_level_edit), family.text)
                family.onClick!!()
                val route = NativeCollectionRoute(small.host.accountId, small.family.toString())
                assertEquals(listOf<Any>(route), screen.routes.toList())
                assertEquals(listOf("rename", "grant", "remove"), state.person(ben.person).dropdown.ids())
                // Each active device of a guest is cut off.
                val cut = ann.devices.single().dropdown.action("Cut")
                assertEquals(TextHolder.Res(Res.string.native_device_cut_off), cut.title)
                assertEquals(listOf("Cut"), ann.devices.single().dropdown.ids())
                assertNotNull(state.onInvite)
                // With no collection there is nothing to give.
                val menu = screen.people(alone).person(cid.person).dropdown
                assertEquals(listOf("rename", "remove"), menu.ids())
            } finally {
                screen.scope.cancel()
            }
        }

    @Test
    fun `a guest's menu has each collection once, with the level that counts, and no other`() = runBlocking {
        val small = smallShare()
        val work = small.host.hostCreate("Work")
        small.host.hostGrant(work, small.ann.person, GrantLevel.View)
        // Two live grants of one collection: one line for both, which ends neither by itself.
        small.host.hostGrant(small.family, small.ann.person, GrantLevel.View)
        assertEquals(2, small.host.personNamed("Ann").grants.count { it.collection == small.family && it.live })
        val screen = NativeFakeScreen()
        try {
            val menu = screen.people(small.host).person(small.ann.person).dropdown
            assertEquals(
                listOf("rename", "grant", "collection.${small.family}", "collection.$work", "remove"),
                menu.ids(),
            )
            assertEquals(
                listOf(
                    TextHolder.Res(Res.string.native_grant_level_edit),
                    TextHolder.Res(Res.string.native_grant_level_view),
                ),
                listOf(small.family, work).map { menu.action("collection.$it").text },
            )
            // Family no longer listed, as when it is deleted: there is no page to open.
            val onlyWork = small.host.collections().map { list -> list.filter { it.name == "Work" } }
            val state = withTimeout(30.seconds) {
                screen.create()
                    .nativeAccountPeopleStateProducer(
                        changes = small.host.accountChanges(collections = onlyWork),
                        tokenFlow = flowOf(small.host.token),
                    )
                    .mapNotNull { (it as? Loadable.Ok)?.value }
                    .first()
            }
            assertEquals(
                listOf("rename", "grant", "collection.$work", "remove"),
                state.person(small.ann.person).dropdown.ids(),
            )
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `below the minimum the people and their devices show, with no menu, no invitation, and a note`() {
        val h1 = shareableHost("H1")
        val family = h1.createCollection("Family")
        val h2 = pairDevice(h1, "H2")
        val ann = inviteGuest(h1, "Ann")
        assertIs<NativeHostAnswer.Signed>(h1.grant(family, ann.person, GrantLevel.Edit))
        settle(listOf(h1, h2))
        val screen = NativeFakeScreen()
        try {
            val before = runBlocking { screen.people(h2) }
            assertTrue(before.person(ann.person).dropdown.isNotEmpty())
            assertNotNull(before.onInvite)

            takeByHand(h2, h1, Bundle(statements = listOf(h1.laterBuildSettings(2uL))))
            val state = runBlocking { screen.people(h2) }
            assertEquals(listOf(SimpleNote("native_account_too_old", SimpleNote.Type.ERROR)), state.notes)
            assertNull(state.onInvite)
            assertEquals(before.people.map { it.id }, state.people.map { it.id })
            assertTrue(state.people.all { person -> person.dropdown.isEmpty() })
            assertTrue(state.people.flatMap { it.devices }.all { it.dropdown.isEmpty() })
            // What the guest may read still shows.
            assertEquals(before.person(ann.person).text, state.person(ann.person).text)
        } finally {
            screen.scope.cancel()
        }
    }

    // ---------------------------------------------------------------- the commands, through the menus

    @Test
    fun `rename uses the original name without the short id and checks bytes before approval`() = runBlocking {
        val small = smallShare()
        val other = inviteGuest(small.host, "Ann")
        val screen = NativeFakeScreen()
        try {
            val before = screen.people(small.host).person(small.ann.person)
            assertTrue(before.name.contains(shortId(small.ann.person)))
            screen.answers += { args ->
                assertEquals("native_person_rename_text", args.message)
                val field = assertIs<ConfirmationRoute.Args.Item.StringItem>(args.items.single())
                assertEquals("Ann", field.value)
                assertFalse(field.canBeEmpty)
                val validate = checkNotNull(args.validate)
                assertTrue(validate(mapOf(field.key to "é".repeat(128))).isEmpty())
                assertTrue(field.key in validate(mapOf(field.key to "é".repeat(129))))
                ConfirmationResult.Confirm(mapOf(field.key to "  Anna  "))
            }
            screen.answers += { args ->
                assertTrue(args.message.orEmpty().contains("${before.name},Anna"))
                args.answerPassword(PASSWORD_A)
            }
            screen.click(before.dropdown.item("rename"))
            val after = screen.people(small.host)
            assertEquals("Anna", after.person(small.ann.person).name)
            assertEquals("Ann", after.person(other.person).name)
            handOver(small.host, small.ann)
            assertEquals("Anna", small.ann.people().single { it.isOwn }.name)
            screen.assertQuiet()
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `the owner's name draft survives cancellation and a wrong password`() = runBlocking {
        val small = smallShare()
        val screen = NativeFakeScreen()
        try {
            val owner = screen.people(small.host).person(small.host.person)
            screen.answers += { args ->
                assertEquals("native_person_rename_self_text", args.message)
                assertEquals(owner.name, args.items.single().value)
                ConfirmationResult.Confirm(mapOf("name" to "Sam"))
            }
            screen.answers += { ConfirmationResult.Deny }
            screen.answers += { args ->
                assertEquals("Sam", args.items.single().value)
                ConfirmationResult.Confirm(mapOf("name" to "Sam"))
            }
            screen.answers += { it.answerPassword("wrong") }
            screen.answers += { args ->
                val field = assertIs<ConfirmationRoute.Args.Item.StringItem>(args.items.single())
                assertEquals("error_incorrect_password", field.initialError)
                args.answerPassword(PASSWORD_A)
            }
            screen.click(owner.dropdown.item("rename"))
            assertEquals("Sam", screen.people(small.host).person(small.host.person).name)
            handOver(small.host, small.ann)
            assertEquals("Sam", small.ann.people().single { it.isHost }.name)
            screen.assertQuiet()
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `a concurrent rename returns to the draft and leaving the current name signs nothing`() = runBlocking {
        val small = smallShare()
        val screen = NativeFakeScreen()
        try {
            val before = small.host.statementIds()
            screen.answers += { ConfirmationResult.Confirm(mapOf("name" to "Anna")) }
            screen.answers += {
                assertIs<NativeHostAnswer.Signed>(small.host.rename(small.ann.person, "Anne"))
                it.answerPassword(PASSWORD_A)
            }
            screen.answers += { args ->
                assertTrue("native_person_name_changed:Anne" in args.message.orEmpty())
                assertEquals("Anna", args.items.single().value)
                ConfirmationResult.Confirm(mapOf("name" to " Anne "))
            }
            screen.click(screen.people(small.host).person(small.ann.person).dropdown.item("rename"))
            assertEquals("Anne", screen.people(small.host).person(small.ann.person).name)
            assertEquals(1, (small.host.statementIds() - before).size)
            screen.assertQuiet()
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `a removed guest cannot be renamed from an open confirmation`() = runBlocking {
        val small = smallShare()
        val screen = NativeFakeScreen()
        try {
            val person = screen.people(small.host).person(small.ann.person)
            screen.answers += { ConfirmationResult.Confirm(mapOf("name" to "Anna")) }
            screen.answers += {
                small.host.hostRemove(RemovalTarget.PersonRemove(small.ann.person))
                it.answerPassword(PASSWORD_A)
            }
            screen.click(person.dropdown.item("rename"))
            val removed = screen.people(small.host).removed.single()
            assertEquals("Ann", removed.name)
            assertTrue(removed.dropdown.isEmpty())
            val message = assertIs<ToastMessage>(screen.messages.single())
            assertEquals("error_native_host_no_such_person", message.title)
            assertTrue(screen.errors.isEmpty())
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `a person removed from their menu goes to the removed people`() = runBlocking {
        val small = smallShare()
        val screen = NativeFakeScreen()
        try {
            screen.answers += { args ->
                assertEquals("native_person_remove_named_title:Ann", args.title)
                assertTrue(args.items.isEmpty())
                assertEquals("continue_", args.confirmLabel)
                ConfirmationResult.Confirm(emptyMap())
            }
            screen.answers += { it.answerPassword(PASSWORD_A) }
            screen.click(screen.people(small.host).person(small.ann.person).dropdown.item("remove"))
            assertFalse(small.host.personNamed("Ann").active)
            val state = screen.people(small.host)
            assertEquals(listOf(small.host.person.toString()), state.people.map { it.id })
            assertEquals(listOf(small.ann.person.toString()), state.removed.map { it.id })
            assertNull(state.header)
            screen.assertQuiet()
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `a guest's device cut off from its menu, the dialog saying their person can enrol another`() = runBlocking {
        val small = smallShare()
        val screen = NativeFakeScreen()
        try {
            screen.answers += { args ->
                assertEquals("native_device_cut_title", args.title)
                val message = args.message.orEmpty()
                assertTrue("native_removal_enrols_another" in message, message)
                assertTrue(args.items.isEmpty())
                assertEquals("continue_", args.confirmLabel)
                ConfirmationResult.Confirm(emptyMap())
            }
            screen.answers += { it.answerPassword(PASSWORD_A) }
            screen.click(screen.people(small.host).person(small.ann.person).devices.single().dropdown.item("Cut"))
            val ann = small.host.personNamed("Ann")
            assertTrue(ann.active, "Only the device is cut.")
            assertEquals(listOf(false), ann.devices.map { it.active })
            // The device is already cut off, with nothing to do.
            val device = screen.people(small.host).person(small.ann.person).devices.single()
            assertEquals("native_device_cut_status", device.statusText)
            assertEquals(emptyList(), device.dropdown)
            screen.assertQuiet()
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `owner cuts a reported lost device without removing the guest or their other device`() = runBlocking {
        val small = smallShare()
        val lost = pairDevice(small.ann, "A2", label = "Old phone")
        assertIs<NativeHostAnswer.Signed>(small.ann.removeDevice(lost.device, lost = true))
        handOver(small.ann, small.host)
        val screen = NativeFakeScreen()
        try {
            val before = screen.people(small.host).person(small.ann.person)
            val old = before.devices.single { it.id == lost.device.toString() }
            assertEquals("native_device_reported_lost", old.statusText)
            assertNull(old.health)
            assertEquals(1, screen.people(small.host).header?.total)
            assertEquals(listOf("Cut"), old.dropdown.ids())
            assertTrue(screen.devicesOf(small.ann).removed.single().dropdown.isEmpty())
            screen.answers += { args ->
                assertTrue("Old phone" in args.message.orEmpty())
                assertTrue("native_device_cut_text" in args.message.orEmpty())
                assertTrue("native_removal_enrols_another" in args.message.orEmpty())
                ConfirmationResult.Confirm(emptyMap())
            }
            screen.answers += { it.answerPassword(PASSWORD_A) }
            screen.click(old.dropdown.item("Cut"))
            val after = screen.people(small.host).person(small.ann.person)
            val cut = after.devices.single { it.id == old.id }
            assertEquals("native_device_cut_status", cut.statusText)
            assertTrue(cut.dropdown.isEmpty())
            assertTrue(small.host.personNamed("Ann").devices.single { it.id == small.ann.device }.active)
            screen.assertQuiet()
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `a late lost report cannot reopen a pending cut and syncing finishes it`() = runBlocking {
        val small = smallShare()
        val host = small.host
        val ann = small.ann
        val work = host.hostCreate("Work")
        host.hostGrant(work, ann.person, GrantLevel.Edit)
        handOver(host, ann)
        val phone = pairDevice(ann, "Phone")
        handOver(ann, phone)
        handOver(ann, host)
        val other = pairDevice(host, "H2")
        val target = RemovalTarget.DeviceCut(phone.device)
        // Make a cut spanning two collections fit only with a separate page.
        phone.saved(NativeChange.NewItem(noteRow("Home"), small.family.toString()))
        handOver(phone, host)
        val limit = host.locked {
            val plan = HostStatementWriter(host.primitives).plan(host.store(), target)
            assertIs<Planned.Ready<RemovalPlan>>(plan).plan.size
        }
        phone.saved(NativeChange.NewItem(noteRow("Office"), work.toString()))
        handOver(phone, host)
        handOver(host, other)
        val signer = NativeHostSigner(testNativeCrypto, rekeyLimit = 16, removalLimit = limit)
        val mark = host.removalPreview(target, signer).mark
        assertIs<NativeHostAnswer.Signed>(
            host.command { db, seed, now, after ->
                signer.remove(db, host.accountId, target, mark, seed, now, after)
            },
        )
        val cut = host.state().countingOf<DeviceCut>().single()
        val decision = host.locked { PublicBytes(checkNotNull(host.store().statementBytes(cut.id))) }
        takeByHand(other, host, Bundle(statements = listOf(decision)))
        assertIs<NativeHostAnswer.Signed>(ann.removeDevice(phone.device, lost = true))
        handOver(ann, other)
        val screen = NativeFakeScreen()
        try {
            fun NativeAccountPeopleState.phoneRow() = person(ann.person).devices
                .single { it.id == phone.device.toString() }

            val pending = screen.peopleFlow(other) { handOver(host, other) }.first().phoneRow()
            assertEquals("native_device_cut_pending", pending.statusText)
            assertEquals(listOf("Sync"), pending.dropdown.ids())
            assertEquals(NativeRemovalPreviewAnswer.AlreadyCut, other.removalPreviewAnswer(target))
            screen.click(pending.dropdown.item("Sync"))
            val complete = screen.people(other).phoneRow()
            assertEquals("native_device_cut_status", complete.statusText)
            assertTrue(complete.dropdown.isEmpty())
            screen.assertQuiet()
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `another cut during approval cannot narrow history a second time`() = runBlocking {
        val small = smallShare()
        val screen = NativeFakeScreen()
        try {
            val guest = screen.people(small.host).person(small.ann.person)
            val before = small.host.statementIds()
            screen.answers += { ConfirmationResult.Confirm(emptyMap()) }
            screen.answers += {
                small.host.hostRemove(RemovalTarget.DeviceCut(small.ann.device))
                it.answerPassword(PASSWORD_A)
            }
            screen.click(guest.devices.single().dropdown.item("Cut"))
            assertEquals(1, (small.host.statementIds() - before).size)
            assertEquals("native_device_already_cut", assertIs<ToastMessage>(screen.messages.single()).title)
            assertTrue(screen.errors.isEmpty())
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `a removal waits for a sync, which the person's row shows, then reviews what it brought`() = runBlocking {
        val small = smallShare()
        val state = removeAfterSync(small, title = "native_person_remove_named_title:Ann") { ann ->
            ann.dropdown.item("remove")
        }
        val ann = state.person(small.ann.person)
        assertEquals("syncstatus_status_syncing", ann.badge)
        assertEquals("app_link_device_never_seen", ann.devices.single().statusText)
        assertFalse(small.host.personNamed("Ann").active)
    }

    @Test
    fun `a cut-off waits for a sync, which the device's row shows, then reviews what it brought`() = runBlocking {
        val small = smallShare()
        val state = removeAfterSync(small, title = "native_device_cut_title") { ann ->
            ann.devices.single().dropdown.item("Cut")
        }
        val ann = state.person(small.ann.person)
        assertNull(ann.badge)
        assertEquals("syncstatus_status_syncing", ann.devices.single().statusText)
        assertEquals(listOf(false), small.host.personNamed("Ann").devices.map { it.active })
    }

    /**
     * Removes what [remove] clicks on in the row of Ann, who writes an item that only the sync
     * brings, and gives what the screen showed until the sync ended.
     */
    private suspend fun removeAfterSync(
        small: SmallShare,
        title: String,
        remove: (NativeAccountPeopleState.Person) -> () -> Unit,
    ): NativeAccountPeopleState {
        val gate = CompletableDeferred<Unit>()
        val syncs = AtomicInteger()
        val screen = NativeFakeScreen()
        try {
            val states = screen
                .peopleFlow(small.host) {
                    syncs.incrementAndGet()
                    gate.await()
                    small.ann.saved(NativeChange.NewItem(noteRow("Late"), small.family.toString()))
                    handOver(small.ann, small.host)
                }
                .stateIn(screen.scope)
            val before = states.value
            assertFalse(before.busy)
            val ann = before.person(small.ann.person)
            remove(ann)()
            val waiting = withTimeout(30.seconds) { states.first { it.busy && it != before && it.syncs() } }
            // Nobody has a menu meanwhile, and what was on the screen before does nothing either.
            assertTrue(waiting.people.all { person -> person.dropdown.isEmpty() })
            assertTrue(waiting.people.flatMap { it.devices }.all { it.dropdown.isEmpty() })
            listOf(remove(ann), ann.dropdown.item("grant"), checkNotNull(before.onInvite)).forEach { it() }
            screen.answers += { args ->
                assertEquals(title, args.title)
                val message = args.message.orEmpty()
                assertTrue("native_removal_newest" in message, message)
                assertFalse("native_removal_none_held" in message, message)
                ConfirmationResult.Confirm(emptyMap())
            }
            screen.answers += { it.answerPassword(PASSWORD_A) }
            gate.complete(Unit)
            screen.click {}
            screen.assertQuiet()
            assertEquals(1, syncs.get())
            withTimeout(30.seconds) { states.first { !it.busy && !it.syncs() } }
            return waiting
        } finally {
            screen.scope.cancel()
        }
    }

    private fun NativeAccountPeopleState.syncs() = people.any { person ->
        person.badge == "syncstatus_status_syncing" ||
            person.devices.any { it.statusText == "syncstatus_status_syncing" }
    }

    @Test
    fun `a screen that another one covers by the end of the sync removes nobody`() = runBlocking {
        val small = smallShare()
        val before = small.host.statementIds()
        val screen = NativeFakeScreen()
        try {
            val state = screen.peopleFlow(small.host) { screen.started.value = false }.first()
            screen.click(state.person(small.ann.person).dropdown.item("remove"))
            screen.assertQuiet()
            assertEquals(before, small.host.statementIds())
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `a plan that changed shows the dialog again, saying so, and signs nothing the first time`() = runBlocking {
        val small = smallShare()
        val screen = NativeFakeScreen()
        try {
            val menu = screen.people(small.host).person(small.ann.person).dropdown
            var afterChange: Set<Id>? = null
            screen.answers += { args ->
                assertFalse("native_change_review_required_text" in args.message.orEmpty())
                ConfirmationResult.Confirm(emptyMap())
            }
            screen.answers += { args ->
                // The plan changes while verification is open.
                val work = small.host.hostCreate("Work")
                small.host.hostGrant(work, small.ann.person, GrantLevel.View)
                afterChange = small.host.statementIds()
                args.answerPassword(PASSWORD_A)
            }
            screen.answers += { args ->
                // Nothing was signed by the first confirmation.
                assertEquals(afterChange, small.host.statementIds())
                val message = args.message.orEmpty()
                assertTrue(message.startsWith("native_change_review_required_text"), message)
                assertTrue("Work" in message, message)
                assertTrue(args.items.isEmpty())
                assertEquals("continue_", args.confirmLabel)
                ConfirmationResult.Confirm(emptyMap())
            }
            screen.answers += { it.answerPassword(PASSWORD_A) }
            screen.click(menu.item("remove"))
            assertTrue(screen.answers.isEmpty(), "The dialog was shown again.")
            screen.assertQuiet()
            assertFalse(small.host.personNamed("Ann").active)
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `a wrong password retries only verification before signing the removal`() = runBlocking {
        val small = smallShare()
        val screen = NativeFakeScreen()
        try {
            val before = small.host.statementIds()
            screen.answers += { ConfirmationResult.Confirm(emptyMap()) }
            screen.answers += { it.answerPassword("wrong") }
            screen.answers += {
                assertEquals(null, it.message)
                val password = it.items.single() as ConfirmationRoute.Args.Item.StringItem
                assertEquals("error_incorrect_password", password.initialError)
                assertEquals(before, small.host.statementIds())
                it.answerPassword(PASSWORD_A)
            }
            screen.click(screen.people(small.host).person(small.ann.person).dropdown.item("remove"))
            screen.assertQuiet()
            assertFalse(small.host.personNamed("Ann").active)
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `a screen that closes during the approval of a removal shows no other dialog, and removes nobody`() =
        runBlocking {
            val small = smallShare()
            val before = small.host.statementIds()
            val screen = NativeFakeScreen()
            try {
                screen.answers += { ConfirmationResult.Confirm(emptyMap()) }
                screen.closeDuringDialog()
                screen.click(screen.people(small.host).person(small.ann.person).dropdown.item("remove"))
                screen.assertQuiet()
                assertEquals(before, small.host.statementIds())
            } finally {
                screen.scope.cancel()
            }
        }

    @Test
    fun `the dialogs' titles cut a long name`() = runBlocking {
        val small = smallShare()
        val name = "B".repeat(256)
        val ben = inviteGuest(small.host, name)
        val cut = "${name.take(60)}…"
        val id = shortId(ben.person)
        val screen = NativeFakeScreen()
        try {
            val menu = screen.people(small.host).person(ben.person).dropdown
            screen.answers += { args ->
                assertEquals("native_person_remove_named_title:generic_detail_pair:$cut,$id", args.title)
                ConfirmationResult.Deny
            }
            screen.click(menu.item("remove"))
            screen.answers += { args ->
                assertEquals("generic_detail_pair:$cut,$id", args.subtitle)
                ConfirmationResult.Deny
            }
            screen.click(menu.item("grant"))
            screen.assertQuiet()
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `a grant from a guest's menu reaches the command with the collection the dialog showed`() = runBlocking {
        val host = showingDevice("H", type = AccountType.Shareable)
        val ann = inviteGuest(host, "Ann")
        val family = host.hostCreate("Family")
        val screen = NativeFakeScreen()
        try {
            val menu = screen.people(host).person(ann.person).dropdown
            screen.answers += { args ->
                assertEquals("native_grant_title", args.title)
                val shown = args.items.single { it.key == family.toString() } as ConfirmationRoute.Args.Item.EnumItem
                assertTrue(shown.items.any { it.key == GrantLevel.Edit.name })
                assertEquals("continue_", args.confirmLabel)
                assertEquals(listOf(shown), args.items)
                ConfirmationResult.Confirm(mapOf(shown.key to GrantLevel.Edit.name))
            }
            screen.answers += { args ->
                assertEquals("generic_detail_pair:Ann,${shortId(ann.person)}", args.subtitle)
                args.answerPassword(PASSWORD_A)
            }
            screen.click(menu.item("grant"))
            val grant = host.personNamed("Ann").grants.single()
            assertTrue(grant.live)
            assertEquals(family, grant.collection)
            assertEquals(GrantLevel.Edit, grant.level)
            assertEquals("native_person_access_edit:Family", screen.people(host).person(ann.person).text)
            screen.assertQuiet()
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `the access a guest has already is a choice, where none is not`() = runBlocking {
        val host = showingDevice("H", type = AccountType.Shareable)
        val guest = inviteGuest(host, "Ann")
        val family = host.hostCreate("Family")
        val work = host.hostCreate("Work")
        host.hostGrant(family, guest.person, GrantLevel.View)
        val screen = NativeFakeScreen()
        try {
            screen.answers += { args ->
                val groups = args.items.filterIsInstance<ConfirmationRoute.Args.Item.EnumItem>().associateBy { it.key }
                val upgrade = groups.getValue(family.toString())
                assertNull(upgrade.menu?.emptyKey)
                assertEquals("unchanged", groups.getValue(work.toString()).menu?.emptyKey)
                ConfirmationResult.Deny
            }
            screen.click(screen.people(host).person(guest.person).dropdown.item("grant"))
            screen.assertQuiet()
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `cancelling returns to the selected grant and the password is never persisted`() = runBlocking {
        val host = showingDevice("H", type = AccountType.Shareable)
        val guest = inviteGuest(host, "Ann")
        val family = host.hostCreate("Family")
        val screen = NativeFakeScreen()
        try {
            var shown: ConfirmationRoute.Args? = null
            screen.answers += { ConfirmationResult.Confirm(mapOf(family.toString() to GrantLevel.View.name)) }
            screen.answers += { args ->
                shown = args
                ConfirmationResult.Deny
            }
            screen.answers += { draft ->
                assertEquals(GrantLevel.View.name, draft.items.single().value)
                ConfirmationResult.Deny
            }
            screen.click(screen.people(host).person(guest.person).dropdown.item("grant"))
            screen.assertQuiet()
            val args = checkNotNull(shown)
            val password = args.items.single { it.key == NATIVE_HOST_PASSWORD_KEY }
            assertTrue((password as ConfirmationRoute.Args.Item.StringItem).ephemeral)

            // The dialog itself, on a screen that records what it saves.
            val dialog = NativeFakeScreen()
            var result: ConfirmationResult? = null
            val states = dialog.create().confirmationStateProducer(
                args = args,
                transmitter = object : RouteResultTransmitter<ConfirmationResult> {
                    override fun invoke(unit: ConfirmationResult) {
                        result = unit
                    }
                },
                fileService = keyguardTestProxy<FileService> { method, _ -> error("Unexpected file call: $method") },
            ).stateIn(dialog.scope, SharingStarted.Eagerly, null)
            fun ConfirmationState.field() = items.getOrNull()
                ?.firstOrNull { it.key == NATIVE_HOST_PASSWORD_KEY } as? ConfirmationState.Item.StringItem
            val initial = withTimeout(10.seconds) { states.filterNotNull().first { it.field() != null } }
            initial.field()!!.state.onChange!!.invoke(SECRET)
            val filled = withTimeout(10.seconds) { states.filterNotNull().first { it.onConfirm != null } }
            filled.onConfirm!!.invoke()
            assertEquals(SECRET, (result as ConfirmationResult.Confirm).data[NATIVE_HOST_PASSWORD_KEY])
            assertNull(dialog.persisted.keys.firstOrNull { it.contains(NATIVE_HOST_PASSWORD_KEY) })
            assertTrue(dialog.persisted.values.none { it.value.toString().contains(SECRET) })
            dialog.scope.cancel()
            screen.assertQuiet()
        } finally {
            screen.scope.cancel()
        }
    }

    // ---------------------------------------------------------------- the screen

    private fun SyncDevice.personNamed(name: String): NativePerson = people().single { it.name == name }

    /** The people screen of [device], each time it changes, once loaded. */
    private fun NativeFakeScreen.peopleFlow(
        device: SyncDevice,
        sync: suspend () -> Unit = {},
    ): Flow<NativeAccountPeopleState> = create()
        .nativeAccountPeopleStateProducer(
            changes = device.accountChanges(sync = sync),
            tokenFlow = flowOf(device.token),
        )
        .mapNotNull { (it as? Loadable.Ok)?.value }

    /** The people screen of [device] as it is now. */
    private suspend fun NativeFakeScreen.people(device: SyncDevice): NativeAccountPeopleState =
        withTimeout(30.seconds) { peopleFlow(device).first() }

    /** The devices screen of [device] as it is now. */
    private suspend fun NativeFakeScreen.devicesOf(device: SyncDevice): NativeAccountDevicesState =
        withTimeout(30.seconds) {
            create()
                .nativeAccountDevicesStateProducer(
                    changes = device.accountChanges(),
                    tokenFlow = flowOf(device.token),
                    hasLinkedDevices = flowOf(true),
                )
                .mapNotNull { (it as? Loadable.Ok)?.value }
                .first()
        }

    private fun NativeAccountPeopleState.person(id: Id) = people.single { it.id == id.toString() }

    private fun KeyguardDevicesState.Device.withoutMenu() = copy(
        dropdown = persistentListOf(),
        details = details?.copy(onClick = null),
    )

    private fun List<ContextItem>.ids() = filterIsInstance<FlatItemAction>().map { it.id }

    private fun List<ContextItem>.action(id: String) = filterIsInstance<FlatItemAction>().single { it.id == id }

    private fun List<ContextItem>.item(id: String): () -> Unit = action(id).onClick!!

    private companion object {
        const val SECRET = "the typed app password"
    }
}
