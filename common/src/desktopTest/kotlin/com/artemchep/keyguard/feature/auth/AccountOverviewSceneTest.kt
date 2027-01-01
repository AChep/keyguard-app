@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.feature.auth

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.keyguard.pairing.pairingMethodActions
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAddDevice
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeVaultHero
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeVaultHeroState
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.syncState
import com.artemchep.keyguard.feature.detail.DetailVersion
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.test.createAccount
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.clickMenuOption
import com.artemchep.keyguard.ui.draw
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.mouseClick
import com.artemchep.keyguard.ui.nodeWithDescription
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.textLayout
import com.artemchep.keyguard.ui.textNode
import com.artemchep.keyguard.ui.texts
import com.artemchep.keyguard.ui.withScene
import kotlinx.coroutines.Job
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

class AccountOverviewSceneTest {
    @Test
    fun theHintRemainsRevealedOnlyForTheSameAccountVersion() {
        val hint = VaultViewItem.Value(
            id = "master_password_hint",
            title = "Hint",
            value = "Example hint",
            visibility = Visibility(concealed = true),
        )
        val items = VaultViewItem.Action(AccountItemIds.CIPHERS, title = "Items", counter = 1)
        val details = AccountViewState.Content.Data(
            data = createAccount("id", AccountType.BITWARDEN),
            items = listOf(items, hint),
            actions = emptyList(),
            sync = AccountSyncState(AccountSyncState.Status.New, null, null, onSync = {}),
            version = DetailVersion(Job()),
        )
        val state = mutableStateOf(details)
        withScene({ AccountViewScreen(AccountViewState(state.value)) }) {
            mouseClick(nodeWithDescription("Reveal Hint").boundsInRoot.center)
            advanceTimeBy(300)
            nodeWithDescription("Hide Hint")
            state.value = details.copy(items = listOf(items.copy(counter = 2), hint))
            draw()
            nodeWithDescription("Hide Hint")
            state.value = details.copy(version = DetailVersion(Job()))
            advanceTimeBy(300)
            nodeWithDescription("Reveal Hint")
            assertNull(nodeWithTextOrNull(hint.value))
        }
    }

    @Test
    fun fallbackEmailIsShownInFullOnlyOnce() {
        val cases = listOf(
            "alex@example.org" to 2f,
            "morgan.bennett.long.work.address@example.org" to 1f,
        )
        for ((email, scale) in cases) {
            val details = AccountViewState.Content.Data(
                data = createAccount("id", AccountType.BITWARDEN).copy(username = email, host = "vault.example.org"),
                items = emptyList(),
                actions = emptyList(),
                sync = AccountSyncState(AccountSyncState.Status.Synced, null, email, onSync = {}),
            )
            withScene({
                CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = scale)) {
                    Box(Modifier.width(360.dp)) { AccountViewScreen(AccountViewState(details)) }
                }
            }) {
                assertEquals(1, mergedNodes().flatMap { it.texts() }.count { it == email })
                val layout = textNode(email).textLayout()
                val lastLine = layout.lineCount - 1
                assertFalse(layout.isLineEllipsized(lastLine))
                assertEquals(email.length, layout.getLineEnd(lastLine, visibleEnd = true))
                assertTrue(textNode(email).boundsInRoot.left < textNode("vault.example.org").boundsInRoot.left)
            }
        }
    }

    @Test
    fun narrowNativeSummariesStackBelowTheCountPair() {
        val details = AccountViewState.Content.Data(
            data = createAccount("id", AccountType.NATIVE),
            items = listOf(
                VaultViewItem.Action(AccountItemIds.CIPHERS, title = "Items", counter = 18),
                VaultViewItem.Action(AccountItemIds.FOLDERS, title = "Folders", counter = 3),
                VaultViewItem.Action(AccountItemIds.NATIVE_DEVICES, title = "Devices", text = "Laptop, tablet"),
                VaultViewItem.Action(AccountItemIds.NATIVE_PEOPLE, title = "People", text = "You, Alex"),
            ),
            actions = emptyList(),
        )
        val overview = accountOverview(details.data.type, details.items)
        withScene({
            LazyColumn(Modifier.width(360.dp)) { accountOverview(details, overview) }
        }) {
            assertEquals(textNode("Items").boundsInRoot.top, textNode("Folders").boundsInRoot.top)
            assertTrue(textNode("People").boundsInRoot.top > textNode("Laptop, tablet").boundsInRoot.bottom)
        }
    }

    @Test
    fun theCardOpensDetailsAroundTheAddDeviceButton() {
        val clicks = mutableListOf<String>()
        val sync = syncState(emptyList())
        val hero = NativeVaultHeroState(
            route = sync.route,
            health = sync.health,
            icon = Icons.Outlined.Devices,
            title = sync.title,
            text = "Add this vault to another device to keep both devices in sync.",
            peersText = null,
            lastExchangeAt = null,
            onSyncNow = null,
            addDevice = NativeAddDevice(onClick = { clicks += "add" }),
            onDetails = { clicks += "details" },
        )
        withScene({ Box(Modifier.width(360.dp)) { NativeVaultHero(hero) } }) {
            val card = nodeWithText(hero.title).boundsInRoot
            val button = nodeWithDescription("Add a device").boundsInRoot
            mouseClick(Offset(button.center.x, card.top + 8f))
            mouseClick(button.center)
            mouseClick(Offset(button.center.x, card.bottom - 8f))
            assertEquals(listOf("details", "add", "details"), clicks)
        }
        clicks.clear()
        val actions = pairingMethodActions { scan -> clicks += if (scan) "scan" else "show" }
        val alone = hero.copy(addDevice = NativeAddDevice(actions = actions))
        withScene({ Box(Modifier.width(360.dp)) { NativeVaultHero(alone) } }) {
            mouseClick(nodeWithDescription("Add a device").boundsInRoot.center)
            advanceTimeBy(300)
            clickMenuOption("Show a code")
            assertEquals(listOf("show"), clicks)
        }
    }

    @Test
    fun expandingSyncedStatusRevealsTheExactTimeBelowTheHeadline() {
        val account = createAccount("id", AccountType.BITWARDEN)
        val sync = AccountSyncState(AccountSyncState.Status.Synced, Clock.System.now(), null, onSync = {})
        val time = "Last synced at 10:42"
        val rows = listOf(VaultViewItem.Label("time", text = AnnotatedString(time)))
        withScene({ ProviderSyncCard(account, sync, rows) }) {
            assertNull(nodeWithTextOrNull(time))
            val header = mergedNodes().single { SemanticsActions.Expand in it.config }
            val headline = header.texts().single()
            assertTrue(header.config[SemanticsActions.Expand].action!!.invoke())
            advanceTimeBy(500)
            val expanded = mergedNodes().single { SemanticsActions.Collapse in it.config }
            assertTrue(headline in expanded.texts())
            assertTrue(textNode(time).boundsInRoot.top >= textNode(headline).boundsInRoot.bottom)
        }
    }

    @Test
    fun collapsingFailureKeepsBothTimestamps() {
        val account = createAccount("id", AccountType.KEEPASS)
        val sync = AccountSyncState(AccountSyncState.Status.Failed, null, "KDBX 4.1", onSync = {})
        val rows = listOf(
            VaultViewItem.Error("error", name = "Sync failed", message = "Offline", timestamp = "10:42"),
            VaultViewItem.Label("time", text = AnnotatedString("Last synced yesterday")),
        )
        withScene({ ProviderSyncCard(account, sync, rows) }) {
            nodeWithText("Offline")
            val header = mergedNodes().single { SemanticsActions.Collapse in it.config }
            assertTrue(header.config[SemanticsActions.Collapse].action!!.invoke())
            draw()
            assertNull(nodeWithTextOrNull("Offline"))
            nodeWithText("Sync failed at 10:42")
            nodeWithText("Last synced yesterday")
        }
    }
}
