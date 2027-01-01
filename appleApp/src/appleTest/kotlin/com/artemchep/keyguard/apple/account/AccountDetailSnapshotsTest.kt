package com.artemchep.keyguard.apple.account

import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.feature.auth.AccountViewState
import com.artemchep.keyguard.feature.favicon.GravatarUrl
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.account_action_show_title
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AccountDetailSnapshotsTest {
    private val account = DAccount(
        id = AccountId("account"),
        username = "me@example.org",
        host = "example.org",
        webVaultUrl = null,
        localVaultUrl = null,
        type = AccountType.BITWARDEN,
    )

    @Test
    fun aHiddenProfileOffersShowAndKeepsTheOriginalCallback() {
        var clicked = false
        val hide = FlatItemAction(
            id = "account.hideProfile",
            title = TextHolder.Value("Hide"),
            selected = true,
            onClick = { clicked = true },
        )
        val data = AccountViewState.Content.Data(account, emptyList(), listOf(hide))
        val show = data.accountMenuActions().single()
        assertEquals(TextHolder.Res(Res.string.account_action_show_title), show.title)
        assertNotNull(show.onClick).invoke()
        assertTrue(clicked)
    }

    @Test
    fun theMenuOmitsDisabledCommandsAndRoutesTheRemainingActions() = runTest {
        val context = LeContext()
        val clicks = mutableListOf<String>()
        val data = AccountViewState.Content.Data(
            data = account,
            items = emptyList(),
            actions = listOf(
                FlatItemAction(id = "account.sync", title = TextHolder.Value("Sync"), onClick = null),
                FlatItemAction(
                    id = "account.hideProfile",
                    title = TextHolder.Value("Hide"),
                    onClick = { clicks += "hide" },
                ),
            ),
            onOpenWebVault = { clicks += "web" },
            primaryAction = AccountViewState.Content.Data.PrimaryAction("Sign in", onClick = { clicks += "login" }),
        )
        val update = flowOf(AccountViewState(data)).accountDetailSnapshots(context).first().value
        val action = update.snapshot.actions.single()
        assertEquals("account:account.hideProfile", action.id)
        assertEquals("Hide", action.title)
        assertFalse("account:account.sync" in update.handlers)
        update.handlers.getValue(action.id).invoke()
        update.handlers.getValue(assertNotNull(update.snapshot.openWebVaultActionId)).invoke()
        update.handlers.getValue(assertNotNull(update.snapshot.primaryAction).id).invoke()
        assertEquals(listOf("hide", "web", "login"), clicks)
    }

    @Test
    fun observesTheAvatarAndWithholdsTheHintUntilRevealed() = runTest {
        val avatar = MutableStateFlow<GravatarUrl?>(null)
        val email = VaultViewItem.Value(id = "email", title = "Email", value = "me@example.org", avatar = avatar)
        val hint = VaultViewItem.Value(
            id = "master_password_hint",
            title = "Hint",
            value = "sample hint",
            visibility = Visibility(concealed = true),
        )
        val data = AccountViewState.Content.Data(account, listOf(email, hint), emptyList())
        val state = MutableStateFlow(AccountViewState(data))
        val updates = mutableListOf<AccountDetailUpdate>()
        state.accountDetailSnapshots(LeContext()).onEach { updates += it.value }.launchIn(backgroundScope)
        runCurrent()
        fun hintRow() = updates.last().snapshot.items.single { it.id == hint.id }
        fun toggle() = updates.last().handlers.getValue(assertNotNull(hintRow().revealActionId)).invoke()
        assertNull(hintRow().text)
        assertFalse(hintRow().isVisible)
        assertEquals(1, avatar.subscriptionCount.value)
        avatar.value = GravatarUrl("https://example.org/avatar")
        runCurrent()
        assertEquals(avatar.value?.url, updates.last().snapshot.items.first().avatarUrl)
        assertNull(hintRow().text)
        toggle()
        runCurrent()
        assertEquals(hint.value, hintRow().text)
        assertTrue(hintRow().isVisible)
        avatar.value = null
        runCurrent()
        assertEquals(hint.value, hintRow().text)
        toggle()
        runCurrent()
        assertNull(hintRow().text)
        state.value = AccountViewState(AccountViewState.Content.NotFound)
        runCurrent()
        assertTrue(updates.last().snapshot.notFound)
        assertTrue(updates.last().handlers.isEmpty())
        assertEquals(0, avatar.subscriptionCount.value)
    }
}
