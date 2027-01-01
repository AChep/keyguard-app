package com.artemchep.keyguard.feature.detail

import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.AutofillActArgs
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.ElevatedAccessResult
import com.artemchep.keyguard.feature.environments.EnvironmentDefinition
import com.artemchep.keyguard.feature.environments.EnvironmentFieldReference
import com.artemchep.keyguard.feature.environments.EnvironmentValueSource
import com.artemchep.keyguard.feature.environments.EnvironmentVariable
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewState
import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.test.environmentPayload
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class VaultDetailProducerTest {
    private val VaultViewState.Content.Cipher.hasPermissionNotice: Boolean
        get() = items.any { it.id == "info.access" }

    private val restricted = DCollection(
        id = "private",
        externalId = null,
        organizationId = null,
        accountId = "account-id",
        revisionDate = TEST_INSTANT,
        name = "private",
        readOnly = true,
        hidePasswords = true,
        hidden = true,
    )

    @Test
    fun closingTheDetailReleasesReadersEvenIfTheWindowLivesOn() = runTest {
        val window =
            CoroutineScope(backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext.job))
        repeat(5) {
            val fixture = DetailTestScope(this, parentWindow = window)
            fixture.show()
            fixture.vault().first()
            fixture.screen.cancel()
            runCurrent()
            assertEquals(0, fixture.ciphers.subscriptionCount.value)
            assertTrue(window.coroutineContext.job.children.none())
        }
    }

    @Test
    fun pendingCollectionLookupRestrictsAccessWithoutShowingTheNotice() = runTest {
        val target = DetailTestScope.login().copy(collectionIds = setOf(restricted.id))
        val fixture = DetailTestScope(this, target)
        val updates = MutableSharedFlow<List<DCollection>>(replay = 1)
        fixture.membershipUpdates = updates
        val states = fixture.vault().filter { it.content is VaultViewState.Content.Cipher }.stateIn(fixture.screen)
        val pending = states.value.cipher()
        assertNull(pending.onEdit)
        assertTrue(pending.password().visibility.hidden)
        assertTrue(pending.password().dropdown.isEmpty())
        assertTrue(pending.password().value.isEmpty())
        assertFalse(pending.hasPermissionNotice)
        testScheduler.advanceTimeBy(5_000)
        assertFalse(states.value.cipher().hasPermissionNotice)

        updates.emit(emptyList())
        runCurrent()
        val missing = states.value.cipher()
        assertTrue(missing.hasPermissionNotice)
        assertTrue(missing.password().visibility.hidden)
        assertNull(missing.onEdit)

        updates.emit(listOf(restricted))
        runCurrent()
        val resolved = states.value.cipher()
        assertFalse(resolved.hasPermissionNotice)
        assertTrue(resolved.password().visibility.hidden)
    }

    @Test
    fun missingPrivateCollectionCannotTemporarilyGrantAccess() = runTest {
        val target = DetailTestScope.login().copy(collectionIds = setOf(restricted.id))
        val fixture = DetailTestScope(this, target)
        fixture.collections.value =
            listOf(restricted.copy(accountId = "other", hidePasswords = false, readOnly = false))
        val states = fixture.vault().filter { it.content is VaultViewState.Content.Cipher }.stateIn(fixture.screen)
        val missing = states.first { it.cipher().hasPermissionNotice }.cipher()
        assertNull(missing.onEdit)
        assertTrue(missing.password().visibility.hidden)
        assertTrue(missing.password().dropdown.isEmpty())
        assertTrue(missing.password().value.isEmpty())
        fixture.collections.value = listOf(restricted.copy(readOnly = false, hidePasswords = false))
        val granted = states.first { it.cipher().onEdit != null }.cipher()
        assertFalse(granted.hasPermissionNotice)
        assertFalse(granted.password().visibility.hidden)
        fixture.collections.value = listOf(restricted)
        val revoked = states.first { it.cipher().onEdit == null }.cipher()
        assertTrue(revoked.password().visibility.hidden)
        assertTrue(revoked.items.none { it is VaultViewItem.Collection })
        assertNotNull(granted.onEdit).invoke()
        runCurrent()
        assertTrue(fixture.navigation.intents.isEmpty())
    }

    @Test
    fun hidingThePasswordStillAllowsAutofillOnceMembershipIsKnown() = runTest {
        val target = DetailTestScope.login().copy(collectionIds = setOf(restricted.id), reprompt = true)
        val fixture = DetailTestScope(this, target)
        fixture.write.value = false
        val filled = mutableListOf<String>()
        val picker = AppMode.Pick(args = AutofillActArgs()) { item, _ -> filled += item.id }
        val states =
            fixture.vault(picker).filter { it.content is VaultViewState.Content.Cipher }.stateIn(fixture.screen)
        assertNull(states.value.cipher().primaryAction)

        fixture.collections.value = listOf(restricted)
        val current = states.first { it.cipher().primaryAction != null }.cipher()
        assertTrue(current.password().visibility.hidden)
        assertTrue(current.password().dropdown.isEmpty())
        assertNull(current.onEdit)
        val fill = assertNotNull(current.primaryAction?.onClick)
        fill()
        assertEquals(listOf(target.id), filled)
        assertTrue(fixture.navigation.intents.isEmpty())

        fixture.collections.value = emptyList()
        states.first { it.cipher().primaryAction == null }
        fill()
        assertEquals(listOf(target.id), filled)
    }

    @Test
    fun failingCollectionLookupRevokesAnAlreadyVisiblePassword() = runTest {
        val fixture = DetailTestScope(this, DetailTestScope.login().copy(collectionIds = setOf(restricted.id)))
        val fail = CompletableDeferred<Unit>()
        fixture.membershipUpdates = flow {
            emit(listOf(restricted.copy(readOnly = false, hidePasswords = false)))
            fail.await()
            error("No membership information")
        }
        val states = fixture.vault().filter { it.content is VaultViewState.Content.Cipher }.stateIn(fixture.screen)
        val visible = states.first { it.cipher().onEdit != null }.cipher()
        val copy = assertNotNull(visible.password().dropdown.filterIsInstance<FlatItemAction>().first().onClick)
        fail.complete(Unit)
        val unavailable = states.first { it.cipher().password().visibility.hidden }.cipher()
        assertNull(unavailable.onEdit)
        assertTrue(unavailable.hasPermissionNotice)
        copy()
        assertTrue(fixture.clipboard.clips.isEmpty())
    }

    @Test
    fun anEntirelyProtectedUriSectionRequiresCollectionAccessAndVerification() = runTest {
        val target = DetailTestScope.login().copy(
            reprompt = true,
            collectionIds = setOf(restricted.id),
            uris = listOf(DSecret.Uri("https://example.com/{PASSWORD}")),
        )
        val fixture = DetailTestScope(this, target)
        val updates = MutableSharedFlow<List<DCollection>>(replay = 1)
        fixture.membershipUpdates = updates
        val states = fixture.vault().filter { it.content is VaultViewState.Content.Cipher }.stateIn(fixture.screen)
        fun links() = states.value.cipher().items.filter { it.id.startsWith("link.") }
        runCurrent()
        assertTrue(links().isEmpty())
        updates.emit(listOf(restricted))
        runCurrent()
        assertTrue(links().isEmpty())
        updates.emit(listOf(restricted.copy(hidePasswords = false)))
        runCurrent()
        val protected = links()
        assertEquals(listOf("link.website", "link.reveal"), protected.map { it.id })
        val reveal = assertNotNull(assertIs<VaultViewItem.Status>(protected.last()).action)
        reveal.onClick()
        runCurrent()
        fixture.accessPrompt().resultTransmitter(ElevatedAccessResult.Deny)
        runCurrent()
        assertEquals(protected, links())
        fixture.navigation.intents.clear()
        reveal.onClick()
        runCurrent()
        fixture.accessPrompt().resultTransmitter(ElevatedAccessResult.Allow)
        runCurrent()
        assertEquals(protected.first(), links().first())
        assertIs<VaultViewItem.Uri>(links().drop(1).single())
        updates.emit(listOf(restricted))
        runCurrent()
        assertTrue(links().isEmpty())
    }

    @Test
    fun wifiCodeWaitsForPasswordAccessEvenWithoutReprompt() = runTest {
        val target = DetailTestScope.login().copy(
            collectionIds = setOf(restricted.id),
            fields = listOf(DSecret.Field("WiFi Hidden", "true", type = DSecret.Field.Type.Text)),
        )
        val fixture = DetailTestScope(this, target)
        val updates = MutableSharedFlow<List<DCollection>>(replay = 1)
        fixture.membershipUpdates = updates
        val states = fixture.vault().filter { it.content is VaultViewState.Content.Cipher }.stateIn(fixture.screen)
        fun codes() = states.value.cipher().items.filterIsInstance<VaultViewItem.Qr>()
        assertTrue(codes().isEmpty())
        updates.emit(listOf(restricted))
        runCurrent()
        assertTrue(codes().isEmpty())
        updates.emit(listOf(restricted.copy(hidePasswords = false)))
        runCurrent()
        val code = assertIs<VaultViewItem.Qr.Content.Revealed>(codes().single().content)
        assertEquals("WIFI:S:sample;P:fixture password;H:true;;", code.data)
        assertTrue(fixture.navigation.intents.isEmpty())
    }

    @Test
    fun wifiCodeRequiresApprovalAndDisappearsWhenPasswordAccessIsLost() = runTest {
        val target = DetailTestScope.login().copy(
            reprompt = true,
            fields = listOf(DSecret.Field("WiFi Authentication Type", "WPA", type = DSecret.Field.Type.Text)),
        )
        val fixture = DetailTestScope(this, target)
        val states = fixture.vault().stateIn(fixture.screen)
        fun qr() = states.value.cipher().items.filterIsInstance<VaultViewItem.Qr>().single()
        val before = qr()
        val concealed = assertIs<VaultViewItem.Qr.Content.Concealed>(before.content)
        concealed.onReveal()
        runCurrent()
        fixture.accessPrompt().resultTransmitter(ElevatedAccessResult.Deny)
        runCurrent()
        assertEquals(before, qr())

        fixture.navigation.intents.clear()
        concealed.onReveal()
        runCurrent()
        fixture.accessPrompt().resultTransmitter(ElevatedAccessResult.Allow)
        runCurrent()
        assertEquals(before.id, qr().id)
        val code = assertIs<VaultViewItem.Qr.Content.Revealed>(qr().content)
        assertEquals("WIFI:S:sample;T:WPA;P:fixture password;;", code.data)
        fixture.ciphers.value = listOf(target.copy(collectionIds = setOf(restricted.id)))
        runCurrent()
        assertTrue(states.value.cipher().items.none { it is VaultViewItem.Qr })
    }

    @Test
    fun missingOnEntryStaysOpenButLaterDeletionClosesTheScreen() = runTest {
        val fixture = DetailTestScope(this)
        val existing = fixture.ciphers.value
        fixture.ciphers.value = emptyList()
        val states = fixture.vault().filter { it.content !is VaultViewState.Content.Loading }.stateIn(fixture.screen)
        assertIs<VaultViewState.Content.NotFound>(states.value.content)
        assertTrue(fixture.navigation.intents.isEmpty())
        fixture.ciphers.value = existing
        states.first { it.content is VaultViewState.Content.Cipher }
        fixture.ciphers.value = emptyList()
        states.first { it.content == VaultViewState.Content.NotFound }
        runCurrent()
        assertEquals(1, fixture.navigation.intents.size)
    }

    @Test
    fun removingTheAccountRevokesTheOpenItemAndItsKeyboardCommands() = runTest {
        val fixture = DetailTestScope(this)
        fixture.show()
        val states = fixture.vault().stateIn(fixture.screen)
        val original = states.value.cipher()
        val shortcut = KeyPress(GlobalShortcutKey.C, isCtrlPressed = true, isMetaPressed = true, isShiftPressed = true)
        runCurrent()
        assertTrue(fixture.press(shortcut))
        assertEquals(1, fixture.clipboard.clips.size)
        val accounts = fixture.accounts.value
        fixture.accounts.value = emptyList()
        states.first { it.content is VaultViewState.Content.NotFound }
        runCurrent()
        assertFalse(fixture.press(shortcut))
        fixture.accounts.value = accounts
        states.first { it.content is VaultViewState.Content.Cipher }
        assertNotNull(original.onEdit).invoke()
        original.password().dropdown.filterIsInstance<FlatItemAction>().first().onClick?.invoke()
        runCurrent()
        assertTrue(fixture.navigation.intents.isEmpty())
        assertEquals(1, fixture.clipboard.clips.size)
    }

    @Test
    fun revokingAccessToAReferencedItemAlsoRetiresTheOldEnvironmentActions() = runTest {
        val remote = "00000000-0000-4000-8000-000000000005"
        val definition = EnvironmentDefinition(
            listOf(
                EnvironmentVariable(
                    "API_KEY",
                    EnvironmentValueSource.Reference(remote, EnvironmentFieldReference.Password),
                ),
            ),
        )
        val environment =
            createSecret("open", type = DSecret.Type.Environment).copy(environment = environmentPayload(definition))
        val target = DetailTestScope.login().copy(
            id = "target",
            collectionIds = setOf(restricted.id),
            service = BitwardenService(remote = BitwardenService.Remote(remote, TEST_INSTANT, null)),
        )
        val fixture = DetailTestScope(this, environment)
        fixture.ciphers.value = listOf(environment, target)
        fixture.collections.value = listOf(restricted.copy(hidePasswords = false))
        val states = fixture.vault().filter { it.content is VaultViewState.Content.Cipher }.stateIn(fixture.screen)
        fun VaultViewState.variable() =
            cipher().items.filterIsInstance<VaultViewItem.Value>().single { it.id == "environment.0" }
        val visible = states.first { !it.variable().visibility.hidden }.variable()
        val copy = visible.dropdown.filterIsInstance<FlatItemAction>().first { it.type == FlatItemAction.Type.COPY }
        assertEquals(target.login?.password, visible.value)
        fixture.collections.value = listOf(restricted)
        val hidden = states.first { it.variable().visibility.hidden }.variable()
        assertTrue(hidden.value.isEmpty())
        assertTrue(hidden.dropdown.isEmpty())
        assertNotNull(copy.onClick).invoke()
        assertTrue(fixture.clipboard.clips.isEmpty())
        fixture.collections.value = listOf(restricted.copy(hidePasswords = false))
        states.first { !it.variable().visibility.hidden }
        fixture.ciphers.value = listOf(environment, target.copy(reprompt = true))
        states.first { it.variable().visibility.hidden }
    }
}
