@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.feature.auth

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.authrequest.AuthRequestContent
import com.artemchep.keyguard.feature.authrequest.AuthRequestItem
import com.artemchep.keyguard.feature.authrequest.AuthRequestItemContent
import com.artemchep.keyguard.feature.authrequest.AuthRequestState
import com.artemchep.keyguard.feature.equivalentdomains.EquivalentDomainsContent
import com.artemchep.keyguard.feature.equivalentdomains.EquivalentDomainsState
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.test.createAccount
import com.artemchep.keyguard.ui.assertWhole
import com.artemchep.keyguard.ui.draw
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.nodeWithDescription
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.textNode
import com.artemchep.keyguard.ui.texts
import com.artemchep.keyguard.ui.withScene
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

class AccountDestinationsSceneTest {
    @Test
    fun largeTextKeepsTheWholeNameBelowTheToolbar() {
        val name = "Morgan Bennett Personal Account for the Engineering Team"
        val details = AccountViewState.Content.Data(
            data = createAccount("id", AccountType.BITWARDEN),
            accountName = VaultViewItem.Value(AccountItemIds.NAME, title = "Account name", value = name),
            items = emptyList(),
            actions = emptyList(),
        )
        withScene({
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 2f)) {
                AccountViewScreen(AccountViewState(details))
            }
        }) {
            assertWhole(textNode(name))
            assertTrue(textNode(name).boundsInRoot.top > textNode("Account").boundsInRoot.bottom)
        }
    }

    @Test
    fun syncingKeepsTheShortcutVisibleAndDisabled() {
        val account = createAccount("id", AccountType.BITWARDEN)
        val state = AccountSyncState(AccountSyncState.Status.Syncing, null, null, onSync = null)
        withScene({ ProviderSyncCard(account, state, emptyList()) }) {
            val button = nodeWithDescription("Sync now")
            assertTrue(SemanticsProperties.Disabled in button.config)
        }
    }

    @Test
    fun retryingKeePassShowsTheFileDetailsOnlyOnce() {
        val account = createAccount("id", AccountType.KEEPASS)
        val version = "KDBX 4.1"
        val state = AccountSyncState(AccountSyncState.Status.Syncing, null, version, onSync = null)
        val error = VaultViewItem.Error("error", name = "Sync failed", message = "Offline", timestamp = "10:42")
        withScene({ ProviderSyncCard(account, state, listOf(error)) }) {
            val header = mergedNodes().single { SemanticsActions.Expand in it.config }
            assertTrue(header.config[SemanticsActions.Expand].action!!.invoke())
            draw()
            nodeWithText("Offline")
            assertEquals(1, mergedNodes().flatMap { it.texts() }.count { it == version })
        }
    }

    @Test
    fun appleAndWearKeepAccountBadgesWithoutChangingTheCopiedEmail() {
        val email = VaultViewItem.Value(
            id = AccountItemIds.EMAIL,
            title = "Email",
            value = "morgan@example.com",
            badge2 = listOf(MutableStateFlow(VaultViewItem.Value.Badge("Verified", 1f))),
        )
        val certificate = VaultViewItem.Action(
            id = "certificate",
            title = "Certificate",
            text = "Example CA",
            badge = VaultViewItem.Action.Badge("Expiring soon", 0.5f),
        )
        val rows = AccountViewState.Content.Data(
            data = createAccount("id", AccountType.BITWARDEN),
            items = listOf(email, certificate),
            actions = emptyList(),
        ).itemsWithName
        assertEquals(email.copy(title = "Email · Verified"), rows.first())
        assertEquals(certificate.copy(text = "Expiring soon · Example CA"), rows.last())
    }

    @Test
    fun equivalentDomainsAnnounceBothFlagsAndNameTheHelpAction() {
        val group = EquivalentDomainsState.Content.Item.Content(
            key = "group",
            title = "example.com, example.org",
            global = true,
            excluded = true,
            onClick = null,
        )
        val content = EquivalentDomainsState.Content(persistentListOf(group))
        withScene({ EquivalentDomainsContent(EquivalentDomainsState(Loadable.Ok(content))) }) {
            nodeWithText("Global · Excluded")
            nodeWithDescription("Learn more")
        }
    }

    @Test
    fun longConfirmationKeepsTheCountdownVisible() {
        val actions = AuthRequestItem.Actions(
            id = "actions",
            denyText = "Deny",
            confirmText = "Confirm access for the requesting device",
            expirationDate = Clock.System.now() + 5.minutes,
            onDeny = {},
            onConfirm = {},
        )
        withScene({
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 2f)) {
                AuthRequestItemContent(Modifier.width(360.dp), actions)
            }
        }) {
            val timer = mergedNodes().flatMap { it.texts() }.single { it.startsWith("(") }
            assertWhole(textNode(timer))
            assertTrue(textNode(timer).boundsInRoot.width > 0f)
        }
    }

    @Test
    fun pendingRequestsCanBeReloadedFromTheToolbar() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        var reloads = 0
        val state = AuthRequestState(items = Loadable.Ok(persistentListOf()), onReload = { reloads++ })
        withScene({
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                AuthRequestContent("Pending access requests", "No pending requests", state)
            }
        }) {
            val reload = nodeWithDescription("Refresh requests").config
            assertTrue(reload[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(1, reloads)
        }
    }
}
