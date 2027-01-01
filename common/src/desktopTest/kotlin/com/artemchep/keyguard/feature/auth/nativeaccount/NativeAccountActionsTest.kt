package com.artemchep.keyguard.feature.auth.nativeaccount

import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.feature.auth.keyguard.KeyguardProducerTestScope
import com.artemchep.keyguard.feature.auth.keyguard.keyguardTestProxy
import com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeAccountDevicesRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativeAccountPeopleRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.confirmation.ConfirmationState
import com.artemchep.keyguard.feature.confirmation.confirmationStateProducer
import com.artemchep.keyguard.feature.detail.DetailBinding
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.pairing.PASSWORD_A
import com.artemchep.keyguard.provider.nativeaccount.pairing.showingDevice
import com.artemchep.keyguard.provider.nativeaccount.people.NativeKeptCollection
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * The smallest way in to removing, kept copies and the recovery kit on the account's screen of a
 * native account: which rows are offered where, and that what the dialogs show and
 * give reaches the commands, with the result in what the people's query, the rows or the token
 * give afterwards.
 */
@Suppress("LargeClass", "TooManyFunctions") // The cases, and the screen's helpers.
class NativeAccountActionsTest {
    private fun SyncDevice.personNamed(name: String): NativePerson = people().single { it.name == name }

    private fun SyncDevice.kept(): List<NativeKeptCollection> =
        runBlocking { peopleQuery().keptCopies(accountId).first() }

    /** What the account's screen offers on [this] device now, read as the screen reads it. */
    private fun SyncDevice.offers(): NativeAccountOffers = runBlocking {
        val query = peopleQuery()
        nativeAccountOffers(
            token = token,
            people = query.people(accountId).first(),
            thisDevice = query.thisDevice(accountId).first(),
            kept = query.keptCopies(accountId).first(),
            kitWaits = kit().waits(accountId).first(),
        )
    }

    // ---------------------------------------------------------------- which rows are there

    @Test
    fun `an unsupported store explains that it cannot open and offers no account actions`() = runBlocking {
        val device = firstDevice("A")
        val screen = NativeFakeScreen()
        try {
            for (format in listOf(null, 2uL)) {
                val items = screen.items(device, device.token.copy(format = format))
                assertEquals("native_reader_required", items.notice?.id)
                assertTrue(items.devices.isEmpty() && items.security.isEmpty() && items.storage.isEmpty())
            }
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `a private account lists its devices, this one marked, and offers no kit or help`() {
        val a = firstDevice("A")
        val a2 = pairDevice(a, "A2")
        assertTrue(runBlocking { a.kit().waits(a.accountId).first() }, "A code waits.")
        val offers = a.offers()
        assertEquals(
            mapOf(
                a.device to NativeDeviceRow(a.device, isThis = true, active = true, actions = emptyList()),
                a2.device to NativeDeviceRow(
                    a2.device,
                    isThis = false,
                    active = true,
                    actions = listOf(NativeOwnDeviceAction.Replaced, NativeOwnDeviceAction.LostAndCut),
                ),
            ),
            offers.devices.associateBy { it.device },
        )
        assertFalse(offers.showsKit)
        assertFalse(offers.helpsRecover)
    }

    @Test
    fun `the host's active device offers its devices, the kit and help`() {
        val small = smallShare()
        val h2 = pairDevice(small.host, "H2")
        val offers = small.host.offers()
        val other = offers.devices.single { !it.isThis }
        assertEquals(h2.device, other.device)
        assertEquals(
            listOf(NativeOwnDeviceAction.Replaced, NativeOwnDeviceAction.LostAndCut, NativeOwnDeviceAction.Cut),
            other.actions,
        )
        assertTrue(offers.showsKit)
        assertTrue(offers.helpsRecover)
    }

    @Test
    fun `a guest's device lists its own devices and offers help`() {
        val small = smallShare()
        val a2 = pairDevice(small.ann, "A2")
        val offers = small.ann.offers()
        assertEquals(
            listOf(NativeOwnDeviceAction.Replaced, NativeOwnDeviceAction.Lost),
            offers.devices.single { it.device == a2.device }.actions,
        )
        assertEquals(small.ann.device, offers.devices.single { it.isThis }.device)
        assertTrue(offers.helpsRecover)
    }

    @Test
    fun `a device that has stopped offers no devices and no help`() {
        val host = shareableHost("H1")
        val h2 = pairDevice(host, "H2")
        assertTrue(h2.offers().helpsRecover)
        runBlocking { assertIs<NativeHostAnswer.Signed>(h2.removeDevice(h2.device)) }
        assertEquals(true, runBlocking { h2.peopleQuery().thisDevice(h2.accountId).first() }?.stopped)
        val offers = h2.offers()
        assertEquals(emptyList(), offers.devices)
        assertFalse(offers.helpsRecover)
        val screen = NativeFakeScreen()
        try {
            assertFalse(runBlocking { screen.items(h2).canEditIcon })
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `the kit is offered while a code waits, and not once it is done`() = runBlocking {
        val host = showingDevice("H", type = AccountType.Shareable)
        assertTrue(host.offers().showsKit)
        assertTrue(host.kit().done(host.accountId, saved = false))
        assertFalse(host.offers().showsKit)
    }

    @Test
    fun `a kept copy is listed with its collection's name, and none before`() {
        val small = smallShare()
        assertEquals(emptyList(), small.ann.offers().kept)
        small.host.hostRemove(RemovalTarget.Revoke(small.grant))
        handOver(small.host, small.ann)
        assertEquals(listOf(NativeKeptCollection(small.family, "Family")), small.ann.offers().kept)
    }

    @Test
    fun `the people row counts the active people, names them, you first, and opens their screen`() = runBlocking {
        val small = smallShare()
        inviteGuest(small.host, "Ben")
        val cid = inviteGuest(small.host, "Cid")
        small.host.hostRemove(RemovalTarget.PersonRemove(cid.person))
        val screen = NativeFakeScreen()
        try {
            val row = screen.create().nativeSharingItemsFlow(
                accountId = small.host.accountId,
                tokenFlow = flowOf(small.host.token),
                people = small.host.peopleQuery().peopleNow(small.host.accountId),
            ).first().action("native_people")
            // A removed person is not counted.
            assertEquals("native_people_count_plural:3", row.title)
            assertEquals("native_people_you, Ann, Ben", row.text)
            row.onClick!!()
            assertEquals(listOf<Any>(NativeAccountPeopleRoute(small.host.accountId)), screen.routes.toList())
        } finally {
            screen.scope.cancel()
        }
    }

    // ---------------------------------------------------------------- the commands, through the actions

    @Test
    fun `a kept copy discarded through the actions, after a dialog that asks no password`() = runBlocking {
        val small = smallShare()
        small.host.hostRemove(RemovalTarget.Revoke(small.grant))
        handOver(small.host, small.ann)
        val screen = NativeFakeScreen()
        try {
            val items = screen.items(small.ann)
            screen.answers += { args ->
                assertEquals(emptyList(), args.items)
                assertEquals("native_kept_discard_text:Family", args.message)
                ConfirmationResult.Confirm(emptyMap())
            }
            val review = items.kept.action("native_kept.${small.family}")
            assertEquals("Family", review.title)
            assertEquals("native_kept_review_action", review.text)
            val discard = items.kept.action("native_kept.discard.${small.family}")
            assertTrue(discard.danger)
            assertEquals("native_kept.help", items.kept.last().id)
            assertEquals(1, items.kept.filterIsInstance<VaultViewItem.Label>().size)
            screen.click(discard)
            assertEquals(emptyList(), small.ann.kept())
            assertEquals(emptyList(), screen.items(small.ann).kept)
            screen.assertQuiet()
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun aRetiredAccountClearsTheCodeWithoutWaitingForADialog() = runTest {
        val screen = KeyguardProducerTestScope(this)
        val binding = DetailBinding(screen.create())
        val paper = "temporary".toCharArray()
        val factory = binding.confirmations(ConfirmationRouteFactoryDefault)
        // The account changed while the code was being prepared.
        binding.retire()
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            binding.awaitNativeKitCode(factory, paper)
        }
        assertTrue(screen.navigations.isEmpty())
        assertTrue(result.isCompleted)
        assertEquals(NativeKitCodeResult.Closed, result.await())
        assertTrue(paper.all { it == '\u0000' })
    }

    @Test
    fun cancellingTheCodeRequestClearsItsTemporaryCharacters() = runTest {
        val screen = KeyguardProducerTestScope(this)
        val paper = "temporary".toCharArray()
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            screen.create().awaitNativeKitCode(ConfirmationRouteFactoryDefault, paper)
        }
        assertEquals(1, screen.navigations.size)
        result.cancelAndJoin()
        assertTrue(paper.all { it == '\u0000' })
    }

    @Test
    fun savingACodeCannotAffectAReplacementAccount() = runTest {
        val screen = KeyguardProducerTestScope(this)
        val binding = DetailBinding(screen.create())
        val paper = "temporary".toCharArray()
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            binding.awaitNativeKitCode(binding.confirmations(ConfirmationRouteFactoryDefault), paper)
        }
        val route = assertIs<NavigationIntent.NavigateToRoute>(screen.navigations.single()).route
        binding.retire()
        @Suppress("UNCHECKED_CAST")
        (route as RouteResultReceiver<NativeKitCodeResult>).resultTransmitter(NativeKitCodeResult.Saved)
        assertEquals(NativeKitCodeResult.Closed, result.await())
        assertTrue(paper.all { it == '\u0000' })
    }

    @Test
    fun `a code shown, kept by a discard that is not confirmed, then saved as when, and wiped as its dialog goes`() =
        runBlocking {
            val host = showingDevice("H", type = AccountType.Shareable)
            val screen = NativeFakeScreen()
            try {
                val shown = mutableListOf<CharArray>()
                // Discard it, then do not confirm: the code still waits.
                screen.answers += { ConfirmationResult.Confirm(mapOf(NATIVE_HOST_PASSWORD_KEY to PASSWORD_A)) }
                screen.kitAnswers += { paper ->
                    assertTrue(Regex("[A-Z2-7]{4}(-[A-Z2-7]{4}){13}").matches(paper.concatToString()))
                    shown += paper
                    NativeKitCodeResult.Discard
                }
                screen.answers += { args ->
                    assertEquals("native_recovery_code_discard_title", args.title)
                    ConfirmationResult.Deny
                }
                screen.click(screen.items(host).security.action("native_kit"))
                assertTrue(host.kit().waits(host.accountId).first())
                // Saved: the waiting ends.
                screen.answers += { ConfirmationResult.Confirm(mapOf(NATIVE_HOST_PASSWORD_KEY to PASSWORD_A)) }
                screen.kitAnswers += { paper ->
                    shown += paper
                    NativeKitCodeResult.Saved
                }
                screen.click(screen.items(host).security.action("native_kit"))
                assertFalse(host.kit().waits(host.accountId).first())
                // Saved: when, and nothing to open.
                val saved = screen.items(host).security.action("native_kit")
                assertEquals("native_recovery_code_saved_on:day ${host.storedToken().kitSavedAt}", saved.text)
                assertNull(saved.onClick)
                // What each dialog showed is wiped once it went.
                assertEquals(2, shown.size)
                assertTrue(shown.all { paper -> paper.all { it == '\u0000' } })
                screen.assertQuiet()
            } finally {
                screen.scope.cancel()
            }
        }

    @Test
    fun `help to recover opens the pairing's route for the helper's side`() = runBlocking {
        val small = smallShare()
        val screen = NativeFakeScreen()
        try {
            val help = assertNotNull(screen.items(small.ann).helpRecover)
            help.onClick!!()
            assertEquals(NativeAccountPairRoute(small.ann.accountId, helpsRecover = true), screen.routes.single())
        } finally {
            screen.scope.cancel()
        }
    }

    // ---------------------------------------------------------------- the devices row

    @Test
    fun `the devices row counts the active devices, names them this one first, and opens their screen`() = runBlocking {
        val a = firstDevice("A")
        pairDevice(a, "A2", label = "Pixel 9", platform = "android")
        val screen = NativeFakeScreen()
        try {
            val row = screen.items(a).devices.action("native_devices")
            assertEquals("native_devices_count_plural:2", row.title)
            // Nothing is connected: the text only names the devices.
            assertEquals("native_device_label:${shortId(a.device)}, Pixel 9", row.text)
            row.onClick!!()
            assertEquals(listOf<Any>(NativeAccountDevicesRoute(a.accountId)), screen.routes.toList())
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `past three devices the row names the first two and counts the rest, as its avatars do`() = runBlocking {
        val a = firstDevice("A")
        listOf("D", "b", "C").forEach { pairDevice(a, it, label = it) }
        val screen = NativeFakeScreen()
        try {
            val row = screen.items(a).devices.action("native_devices")
            assertEquals("native_devices_count_plural:4", row.title)
            assertEquals("native_names_more_plural:native_device_label:${shortId(a.device)}, b,2", row.text)
        } finally {
            screen.scope.cancel()
        }
    }

    // ---------------------------------------------------------------- what the dialogs keep

    @Test
    fun `neither the app password nor the kit's code is in a dialog's saved state`() = runBlocking {
        val screen = NativeFakeScreen()
        try {
            val scope = screen.create()
            val password = scope.nativeHostPasswordItem()
            val kit = scope.nativeTypedKitItem()
            assertTrue(password.ephemeral && kit.ephemeral)
            listOf(password to SECRET_PASSWORD, kit to SECRET_KIT).forEach { (item, secret) ->
                val dialog = NativeFakeScreen()
                var result: ConfirmationResult? = null
                val states = dialog.create().confirmationStateProducer(
                    args = ConfirmationRoute.Args(items = listOf(item)),
                    transmitter = object : RouteResultTransmitter<ConfirmationResult> {
                        override fun invoke(unit: ConfirmationResult) {
                            result = unit
                        }
                    },
                    fileService = keyguardTestProxy<FileService> { method, _ ->
                        error("Unexpected file call: $method")
                    },
                ).stateIn(dialog.scope, SharingStarted.Eagerly, null)
                fun ConfirmationState.field() =
                    items.getOrNull()?.firstOrNull { it.key == item.key } as? ConfirmationState.Item.StringItem
                val initial = withTimeout(10.seconds) { states.filterNotNull().first { it.field() != null } }
                initial.field()!!.state.onChange!!.invoke(secret)
                val filled = withTimeout(10.seconds) { states.filterNotNull().first { it.onConfirm != null } }
                filled.onConfirm!!.invoke()
                assertEquals(secret, (result as ConfirmationResult.Confirm).data[item.key])
                assertNull(dialog.persisted.keys.firstOrNull { it.contains(item.key) })
                assertTrue(dialog.persisted.values.none { it.value.toString().contains(secret) })
                dialog.scope.cancel()
            }

            // The dialog that shows a kit's code keeps nothing at all, and says so once it goes.
            val dialog = NativeFakeScreen()
            val results = mutableListOf<NativeKitCodeResult>()
            val state = dialog.create().nativeKitCodeStateProducer(
                transmitter = object : RouteResultTransmitter<NativeKitCodeResult> {
                    override fun invoke(unit: NativeKitCodeResult) {
                        results += unit
                    }
                },
            ).first()
            assertNotNull(state.onSaved)
            assertTrue(dialog.copied.isEmpty())
            assertNotNull(state.onCopy).invoke(SECRET_KIT)
            assertEquals(listOf(SECRET_KIT), dialog.copied.toList())
            assertEquals(listOf(true), dialog.concealed.toList())
            assertTrue(results.isEmpty())
            dialog.scope.cancel()
            dialog.scope.coroutineContext[Job]!!.join()
            assertEquals(listOf(NativeKitCodeResult.Closed), results)
            assertTrue(dialog.persisted.isEmpty())
        } finally {
            screen.scope.cancel()
        }
    }

    // ---------------------------------------------------------------- the screen

    private fun List<VaultViewItem>.action(id: String) = single { it.id == id } as VaultViewItem.Action

    /** Chooses the [item], and waits for what it does. */
    private suspend fun NativeFakeScreen.click(item: VaultViewItem.Action) = click(item.onClick!!)

    private companion object {
        const val SECRET_PASSWORD = "the typed app password"
        const val SECRET_KIT = "ABCD-EFGH-IJKL-MNOP"
    }
}
