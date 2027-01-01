@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.feature.auth

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.auth.AccountSyncState.Status
import com.artemchep.keyguard.feature.auth.common.SwitchFieldModel
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.keyguard.KeyguardNetworkState
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeKitCodeDialog
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeKitCodeState
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountRelayScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountRelayState
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.test.createAccount
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.LocalComposeWindow
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.clickMenuOption
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.draw
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.nodeWithDescription
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.sceneWindow
import com.artemchep.keyguard.ui.textLayout
import com.artemchep.keyguard.ui.textNode
import com.artemchep.keyguard.ui.withScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountControlsSceneTest {
    private fun ImageComposeScene.controls() = mergedNodes().map { it.config }

    @Test
    fun accountHeaderUsesTheNameForEveryProviderAndFallsBackForUnnamedAccounts() {
        for (type in AccountType.entries) {
            val account = createAccount("id", type).copy(
                username = "me@example.com".takeIf { type == AccountType.BITWARDEN },
            )
            val details = AccountViewState.Content.Data(account, emptyList(), emptyList())
            val name = VaultViewItem.Value(AccountItemIds.NAME, title = "Account name", value = "Personal")
            val header = AccountViewState(details.copy(accountName = name)).toAccountViewHeaderState()
            assertEquals("Personal", header.name)
            assertEquals(account.host, header.host)
            assertEquals(type.logoImageRes, header.logoImageRes)
            assertEquals(account.username ?: type.fullName, AccountViewState(details).toAccountViewHeaderState().name)
        }
    }

    @Test
    fun accountHeaderHasOneLineForTheFileAndTheNameOpensItsMenu() {
        val file = "Long database name ".repeat(10) + ".kdbx"
        var copied = false
        val name = VaultViewItem.Value(
            id = AccountItemIds.NAME,
            title = "Account name",
            value = "Personal",
            dropdown = listOf(FlatItemAction(title = TextHolder.Value("Copy"), onClick = { copied = true })),
        )
        val details = AccountViewState.Content.Data(
            data = createAccount("id", AccountType.KEEPASS).copy(host = file, username = null),
            accountName = name,
            items = emptyList(),
            actions = emptyList(),
        )
        withScene({ AccountViewScreen(AccountViewState(details)) }) {
            val fileLayout = textNode(file).textLayout()
            assertEquals(1, fileLayout.lineCount)
            assertTrue(fileLayout.isLineEllipsized(0))
            assertNull(nodeWithTextOrNull("Account name"))
            assertTrue(textNode("Personal").boundsInRoot.top > textNode(file).boundsInRoot.top)
            clickText("Personal")
            advanceTimeBy(400)
            clickMenuOption("Copy")
            assertTrue(copied)
        }
    }

    @Test
    fun missingAccountReplacesTheLoadingState() {
        var state by mutableStateOf(AccountViewState())
        withScene({
            CompositionLocalProvider(LocalComposeWindow provides sceneWindow) {
                AccountViewScreen(state)
            }
        }) {
            assertNull(nodeWithTextOrNull("Account not found"))
            state = AccountViewState(AccountViewState.Content.NotFound)
            draw()
            nodeWithText("Account not found")
        }
    }

    @Test
    fun emailStatusStaysVisibleWhenSyncDetailsAreCollapsed() {
        val email = VaultViewItem.Value(
            id = AccountItemIds.EMAIL,
            title = "Email",
            value = "alex@example.com",
            badge = VaultViewItem.Value.Badge("Email not verified", 0.5f),
        )
        val details = AccountViewState.Content.Data(
            data = createAccount("id", AccountType.BITWARDEN),
            items = listOf(
                email,
                VaultViewItem.Label(AccountItemIds.SYNC_TIMESTAMP, text = AnnotatedString("Yesterday")),
                VaultViewItem.Action(AccountItemIds.CIPHERS, title = "Items", counter = 3),
            ),
            actions = emptyList(),
            sync = AccountSyncState(Status.Synced, null, email.value, onSync = {}),
        )
        withScene({ AccountViewScreen(AccountViewState(details)) }) {
            nodeWithText(email.value)
            nodeWithText("Email not verified")
            assertNull(nodeWithTextOrNull("Yesterday"))
            assertTrue(controls().any { SemanticsActions.Expand in it })
        }
    }

    @Test
    fun onlyBetaAccountsEndWithAPlainBetaLabel() {
        val message = "This feature is in beta. We’re actively improving it."
        for (type in AccountType.entries) {
            val details = AccountViewState.Content.Data(
                data = createAccount("id", type),
                items = listOf(VaultViewItem.Label("last", text = AnnotatedString("Last row"))),
                actions = emptyList(),
            )
            withScene({ AccountViewScreen(AccountViewState(details)) }) {
                assertNull(nodeWithTextOrNull("Beta"))
                if (type.beta) {
                    assertTrue(textNode(message).boundsInRoot.top > textNode("Last row").boundsInRoot.top)
                    assertEquals(
                        textNode("Last row").textLayout().layoutInput.style,
                        textNode(message).textLayout().layoutInput.style,
                    )
                } else {
                    assertNull(nodeWithTextOrNull(message))
                }
            }
        }
    }

    @Test
    fun copyingTheRecoveryCodeLeavesSaveAndDiscardAvailable() {
        val code = List(14) { "ABCD" }.joinToString("-")
        val paper = code.toCharArray()
        val events = mutableListOf<String>()
        val state = NativeKitCodeState(
            onCopy = { events += it },
            onSaved = { events += "saved" },
            onDiscard = { events += "discarded" },
        )
        withScene({ NativeKitCodeDialog(paper, state) }) {
            nodeWithText(code)
            clickText("Copy code")
            draw()
            assertEquals(listOf(code), events)
            nodeWithText("Discard code")
            clickText("I have saved it")
            assertEquals(listOf(code, "saved"), events)
        }
    }

    @Test
    fun relayEditorOffersCopyAndSavesOnlyOnRequest() {
        var checked by mutableStateOf(true)
        var copied = false
        var saved = false
        withScene({
            val relay = NativeAccountRelayState(
                network = KeyguardNetworkState(
                    relayUrl = TextFieldModel.empty,
                    iceUrl = TextFieldModel.empty,
                    accessToken = TextFieldModel.empty,
                    allowLan = SwitchFieldModel(),
                    relayStorage = SwitchFieldModel(checked) { checked = it },
                ),
                onCopyRelay = { copied = true },
                onSave = { saved = true },
            )
            NativeAccountRelayScreen(Loadable.Ok(relay))
        }) {
            nodeWithText("Relay server")
            nodeWithText("Relay URL")
            nodeWithText("Access token")
            clickText("Copy settings from Linked devices")
            assertTrue(copied)
            nodeWithText("Relay storage")
            fun switch() = controls().single { it.getOrNull(SemanticsProperties.Role) == Role.Switch }
            assertEquals(ToggleableState.On, switch()[SemanticsProperties.ToggleableState])
            assertTrue(switch()[SemanticsActions.OnClick].action!!.invoke())
            draw()
            assertEquals(ToggleableState.Off, switch()[SemanticsProperties.ToggleableState])
            assertFalse(saved)
            val save = nodeWithDescription("Save")
            assertTrue(save.config[SemanticsActions.OnClick].action!!.invoke())
            assertTrue(saved)
        }
    }

    @Test
    fun syncCardOffersTheRepairInPlaceOfARetry() {
        val calls = mutableListOf<String>()
        val repair = AccountViewState.Content.Data.PrimaryAction("Reconnect Google Drive") { calls += "repair" }
        var state by mutableStateOf(AccountSyncState(Status.Failed, null, null, repair) { calls += "sync" })
        withScene({ ProviderSyncCard(createAccount("id", AccountType.KEEPASS), state, emptyList()) }) {
            fun click(text: String) = controls()
                .single { config -> config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true }
                .let { assertTrue(it[SemanticsActions.OnClick].action!!.invoke()) }
            assertNull(nodeWithTextOrNull("Retry"))
            click("Reconnect Google Drive")
            state = state.copy(repair = null)
            draw()
            click("Retry")
            assertEquals(listOf("repair", "sync"), calls)
            // A failure that only a review helps with.
            state = state.copy(onSync = null)
            draw()
            assertNull(nodeWithTextOrNull("Retry"))
        }
    }

    @Test
    fun syncCardOffersOnlyTheApplicableDetailsAction() {
        val account = createAccount("id", AccountType.KEEPASS)
        val details = listOf(VaultViewItem.Label("time", text = AnnotatedString("Yesterday")))
        var state by mutableStateOf(AccountSyncState(Status.Synced, null, null, onSync = null))
        var rows by mutableStateOf(details)
        withScene({ ProviderSyncCard(account, state, rows) }) {
            fun expand() = controls().single { SemanticsActions.Expand in it }[SemanticsActions.Expand]
            fun collapse() = controls().single { SemanticsActions.Collapse in it }[SemanticsActions.Collapse]
            assertNull(nodeWithTextOrNull("Yesterday"))
            assertTrue(expand().action!!.invoke())
            draw()
            assertNotNull(nodeWithTextOrNull("Yesterday"))
            assertTrue(collapse().action!!.invoke())
            draw()
            assertTrue(controls().none { SemanticsActions.Collapse in it })
            state = state.copy(status = Status.SignIn)
            draw()
            assertTrue(controls().any { SemanticsActions.Collapse in it })
            rows = emptyList()
            draw()
            assertTrue(controls().none { SemanticsActions.Expand in it || SemanticsActions.Collapse in it })
        }
    }
}
