package com.artemchep.keyguard.feature.detail

import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.usecase.PasskeyTarget
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.ElevatedAccessResult
import com.artemchep.keyguard.feature.confirmation.folder.FolderConfirmationResult
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.confirmation.organization.OrganizationConfirmationResult
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewState
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import com.artemchep.keyguard.test.TEST_INSTANT
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class VaultDetailConfirmationTest {
    @Test
    fun lateApprovalDoesNotRevealAReplacementEvenIfTheOriginalReturns() = runTest {
        val target = DetailTestScope.login().copy(reprompt = true)
        val fixture = DetailTestScope(this, target)
        val states = fixture.vault().filter { it.content !is VaultViewState.Content.Loading }.stateIn(fixture.screen)
        val initial = states.value.cipher()
        var revealed = false
        initial.password().visibility.transformUserEvent(true) { revealed = it }
        runCurrent()
        val challenge = fixture.accessPrompt()
        fixture.ciphers.value = listOf(target.copy(login = target.login!!.copy(password = "changed")))
        states.first { it.cipher().data != target }
        fixture.ciphers.value = listOf(target)
        val current = states.first { it.cipher().data == target }.cipher()
        challenge.resultTransmitter(ElevatedAccessResult.Allow)
        runCurrent()
        assertFalse(revealed)
        assertFalse(current.elevatedAccessGranted.value)
    }

    @Test
    fun pickingAPasskeySharesTheGrantOnlyWithinTheCurrentVersion() = runTest {
        val credential = detailPasskey()
        val login = DetailTestScope.login()
        val target = login.copy(
            reprompt = true,
            login = login.login!!.copy(fido2Credentials = listOf(credential)),
        )
        val fixture = DetailTestScope(this, target)
        val picked = mutableListOf<DSecret.Login.Fido2Credentials>()
        val picker = AppMode.PickPasskey(PasskeyTarget(credential.rpId)) { _, key -> picked += key }
        val states =
            fixture.vault(picker).filter { it.content is VaultViewState.Content.Cipher }.stateIn(fixture.screen)
        fun passkeyAction() =
            assertNotNull(states.value.cipher().items.filterIsInstance<VaultViewItem.Passkey>().single().onUse)

        val oldPick = passkeyAction()
        oldPick()
        runCurrent()
        val stalePrompt = fixture.accessPrompt()
        fixture.navigation.intents.clear()
        fixture.ciphers.value = listOf(target.copy(notes = "Revised"))
        val current = states.first { it.cipher().data != target }.cipher()
        stalePrompt.resultTransmitter(ElevatedAccessResult.Allow)
        runCurrent()
        oldPick()
        runCurrent()
        assertTrue(fixture.navigation.intents.isEmpty())
        assertTrue(picked.isEmpty())
        assertFalse(current.elevatedAccessGranted.value)

        passkeyAction().invoke()
        runCurrent()
        fixture.accessPrompt().resultTransmitter(ElevatedAccessResult.Allow)
        runCurrent()
        assertTrue(current.elevatedAccessGranted.value)
        assertEquals(listOf(credential), picked)
        var revealed = false
        current.password().visibility.transformUserEvent(true) { revealed = it }
        assertTrue(revealed)
    }

    @Test
    fun lostWriteAccessDismissesAnOutstandingConfirmationEvenAfterAccessReturns() = runTest {
        val synced = DetailTestScope.login().copy(
            service = BitwardenService(remote = BitwardenService.Remote("remote", TEST_INSTANT, null)),
        )
        val fixture = DetailTestScope(this, synced)
        val states = fixture.vault().stateIn(fixture.screen)
        fun requestTrash() = request<ConfirmationResult>(fixture, states, "cipher.trash")
        val pending = requestTrash()
        fixture.write.value = false
        runCurrent()
        assertTrue(states.value.cipher().actions.none { it.id == "cipher.trash" })
        fixture.write.value = true
        runCurrent()
        pending.resultTransmitter(ConfirmationResult.Confirm(emptyMap()))
        runCurrent()
        assertEquals(0, fixture.trashCalls)
        requestTrash().resultTransmitter(ConfirmationResult.Confirm(emptyMap()))
        runCurrent()
        assertEquals(1, fixture.trashCalls)
    }

    @Test
    fun oldCopyAndMovePickersCannotApplyToAChangedItem() = runTest {
        val fixture = DetailTestScope(this)
        val states = fixture.vault().stateIn(fixture.screen)
        val move = request<FolderConfirmationResult>(fixture, states, "cipher.moveToFolder")
        val copy = request<OrganizationConfirmationResult>(fixture, states, "cipher.copyTo")
        fixture.ciphers.value = listOf(fixture.ciphers.value.single().copy(name = "replacement"))
        runCurrent()
        val folder = FolderInfo.New("destination")
        move.resultTransmitter(FolderConfirmationResult.Confirm(folder))
        copy.resultTransmitter(OrganizationConfirmationResult.Confirm("account-id", null, emptySet(), folder))
        runCurrent()
        // These use cases are deliberately absent from the fixture. Either call fails the test.
        assertEquals("replacement", states.value.cipher().data.name)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun <T> TestScope.request(
    fixture: DetailTestScope,
    states: StateFlow<VaultViewState>,
    actionId: String,
): RouteResultReceiver<T> {
    val action = states.value.cipher().actions.single { it.id == actionId }
    assertNotNull(action.onClick).invoke()
    runCurrent()
    val navigate = assertIs<NavigationIntent.NavigateToRoute>(fixture.navigation.intents.last())

    @Suppress("UNCHECKED_CAST")
    return navigate.route as RouteResultReceiver<T>
}
