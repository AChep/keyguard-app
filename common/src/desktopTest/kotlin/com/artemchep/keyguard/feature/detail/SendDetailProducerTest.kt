package com.artemchep.keyguard.feature.detail

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.usecase.SendUrlRequest
import com.artemchep.keyguard.common.usecase.impl.GetEnvSendUrlImpl
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.feature.send.view.SendViewState
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.createBitwardenToken
import com.artemchep.keyguard.test.createSend
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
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
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SendDetailProducerTest {
    @Test
    fun eachEndpointComesFromTheAccountEnvironment() = runTest {
        val resolver = GetEnvSendUrlImpl(Base64ServiceImpl())
        val token = createBitwardenToken(baseUrl = "")
        suspend fun link(environment: BitwardenToken.Environment): String {
            val account = token.copy(env = environment).toDomain()
            return resolver(SendUrlRequest(account.sendBaseUrl, "access", "abc+/=")).bind()
        }
        assertEquals("https://send.bitwarden.com/#access/abc-_", link(token.env))
        assertEquals(
            "https://vault.bitwarden.eu/#/send/access/abc-_",
            link(token.env.copy(region = BitwardenToken.Environment.Region.EU)),
        )
        assertEquals(
            "https://example.org/tenant/#/send/access/abc-_",
            link(token.env.copy(baseUrl = "https://example.org/tenant")),
        )
        assertEquals(
            "https://example.org/custom/#/send/access/abc-_",
            link(token.env.copy(webVaultUrl = "https://example.org/custom/")),
        )
    }

    @Test
    fun shortcutsAndRowsShareTheLinkAndInvalidateItOnRotation() = runTest {
        val fixture = DetailTestScope(this)
        val original = fixture.sends.value.single()
        val gate = CompletableDeferred<Unit>()
        fixture.urlGate = gate
        fixture.show()
        val states = fixture.send().filter { it.content !is SendViewState.Content.Loading }.stateIn(fixture.screen)
        val pending = states.value.cipher()
        assertTrue(pending.items.any { it.id == "text.text" })
        assertNull(pending.onCopy)
        assertNull(pending.onShare)
        gate.complete(Unit)
        val initial = states.first { it.cipher().onCopy != null }.cipher()
        assertSame(pending.valueRow("text.text"), initial.valueRow("text.text"))
        assertNotNull(initial.onCopy).invoke()
        assertEquals("Send: https://example.com/#/send/access-1", fixture.clipboard.clips.single().value)
        runCurrent()
        assertTrue(fixture.press(KeyPress(GlobalShortcutKey.C, isCtrlPressed = true, isMetaPressed = true)))
        assertEquals("https://example.com/#/send/access-1", fixture.clipboard.clips.last().value)
        fixture.sends.value = listOf(original.copy(accessCount = 10))
        val updated = states.first { it.cipher().data.accessCount == 10 }.cipher()
        runCurrent()
        assertEquals(1, fixture.urlCalls)
        assertNotNull(updated.onCopy)
        val rotate = CompletableDeferred<Unit>()
        fixture.urlGate = rotate
        fixture.sends.value = listOf(original.copy(keyBase64 = "other"))
        states.first { it.cipher().onCopy == null }
        assertNotNull(updated.onCopy).invoke()
        assertNotNull(updated.onShare).invoke()
        updated.items.filterIsInstance<VaultViewItem.Uri>().single().dropdown
            .filterIsInstance<FlatItemAction>().first().onClick?.invoke()
        assertEquals(2, fixture.clipboard.clips.size)
        assertTrue(fixture.navigation.intents.isEmpty())
        rotate.complete(Unit)
        states.first { it.cipher().onCopy != null }
        assertEquals(2, fixture.urlCalls)
        fixture.accounts.value = listOf(fixture.accounts.value.single().copy(sendBaseUrl = "https://new.example/#"))
        runCurrent()
        assertEquals(3, fixture.urlCalls)
        fixture.sends.value = listOf(original.copy(accessId = "new"))
        states.first { it.cipher().data.accessId == "new" && it.cipher().onCopy != null }
        assertEquals(4, fixture.urlCalls)
        assertEquals(0, fixture.ciphers.subscriptionCount.value)
        fixture.screen.cancel()
        runCurrent()
        assertTrue(fixture.window.coroutineContext.job.children.none())
    }

    @Test
    fun failureAllowsExplicitRetryAndKeepsTheSendReadable() = runTest {
        val fixture = DetailTestScope(this)
        fixture.failUrl = true
        val states = fixture.send().filter { it.content !is SendViewState.Content.Loading }.stateIn(fixture.screen)
        val failed = states.first { state -> state.cipher().items.any { it.id == "url.retry" } }.cipher()
        assertNull(failed.onShare)
        assertTrue(failed.items.any { it.id == "info" })
        fixture.failUrl = false
        val retry = failed.items.filterIsInstance<VaultViewItem.Button>().single().onClick
        retry()
        retry()
        states.first { it.cipher().onShare != null }
        assertEquals(2, fixture.urlCalls)
    }

    @Test
    fun fileSendFollowsWriteAndMarkdownSettingsWithoutOpeningTheVault() = runTest {
        val fixture = DetailTestScope(this)
        fixture.sends.value = listOf(
            createSend(
                accountId = "account-id",
                type = DSend.Type.File,
                text = null,
                file = DSend.File("file", "sample.txt"),
            ).copy(notes = "## Sample"),
        )
        val states = fixture.send().filter { it.content !is SendViewState.Content.Loading }.stateIn(fixture.screen)
        val original = states.first { it.cipher().onCopy != null }.cipher()
        assertIs<VaultViewItem.Note.Content.Text>(original.note())
        fixture.markdown.value = true
        states.first { it.cipher().note() is VaultViewItem.Note.Content.Markdown }
        fixture.write.value = false
        val restricted = states.first { it.cipher().onEdit == null }.cipher()
        assertFalse(restricted.actions.filterIsInstance<FlatItemAction>().any { it.id == "send.delete" })
        assertNotNull(original.onEdit).invoke()
        runCurrent()
        assertTrue(fixture.navigation.intents.isEmpty())
        assertEquals(1, fixture.urlCalls)
        assertEquals(0, fixture.ciphers.subscriptionCount.value)
    }

    @Test
    fun resolvingThePublicLinkKeepsTheFrozenFieldsAndTheirActions() = runTest {
        val source = DetailTestScope.login()
        val fixture = DetailTestScope(this, source)
        val copy = DSend.Item(source.id, TEST_INSTANT, null, emptyList(), null, source)
        val send = createSend(accountId = source.accountId, type = DSend.Type.Item, text = null, item = copy)
        fixture.sends.value = listOf(send)
        val gate = CompletableDeferred<Unit>()
        fixture.urlGate = gate
        val states = fixture.send().stateIn(fixture.screen)
        runCurrent()
        val pending = states.value.cipher()
        assertNull(pending.onCopy)
        val username = pending.valueRow("item.content.login.username")
        gate.complete(Unit)
        val ready = states.first { it.cipher().onCopy != null }.cipher()
        assertSame(username, ready.valueRow("item.content.login.username"))
        assertSame(pending.actions, ready.actions)
        assertEquals(1, fixture.urlCalls)
    }

    @Test
    fun onlyRelatedChangesRefreshAnItemSendAndTheCopyStaysFrozen() = runTest {
        val remote = "a0eebc99-9c0b-4ef8-bb6d-6bb9bd380a11"
        val source = DetailTestScope.login().copy(
            service = BitwardenService(remote = BitwardenService.Remote(remote.uppercase(), TEST_INSTANT, null)),
        )
        val fixture = DetailTestScope(this, source)
        val copy = DSend.Item(remote, TEST_INSTANT, null, emptyList(), null, source)
        val send = createSend(accountId = source.accountId, type = DSend.Type.Item, text = null, item = copy)
        fixture.sends.value = listOf(send)
        fixture.ciphers.value = largeVault(source)
        var emissions = 0
        val states = fixture.send().onEach { emissions++ }.stateIn(fixture.screen)
        runCurrent()
        val initial = states.value.cipher()
        val open = assertNotNull(initial.items.filterIsInstance<VaultViewItem.Link>().single().onClick)
        assertNull(initial.onEdit)
        val initialEmissions = emissions
        val initialJobs = fixture.screen.coroutineContext.job.children.count()
        repeat(10) {
            fixture.editLastNote(it)
            runCurrent()
        }
        assertEquals(initialEmissions, emissions)
        assertEquals(initialJobs, fixture.screen.coroutineContext.job.children.count())
        assertEquals(1, fixture.urlCalls)
        val changed = source.copy(revisionDate = TEST_INSTANT + 5.seconds, login = DSecret.Login(username = "new"))
        fixture.ciphers.value = listOf(changed)
        val current = states.first { it.cipher().items.any { row -> row.id == "item.changed" } }.cipher()
        val username =
            current.items.filterIsInstance<VaultViewItem.Value>().first { it.id == "item.content.login.username" }
        assertEquals("sample", username.value)
        fixture.ciphers.value = listOf(changed.copy(deletedDate = TEST_INSTANT))
        val missing = states.first { it.cipher().items.any { row -> row.id == "item.missing" } }.cipher()
        assertNull(missing.items.filterIsInstance<VaultViewItem.Link>().single().onClick)
        open()
        runCurrent()
        assertTrue(fixture.navigation.intents.isEmpty())
        fixture.sends.value = listOf(send.copy(item = copy.copy(content = null)))
        val unsupported = states.first { state ->
            (state.content as? SendViewState.Content.Cipher)?.items?.any { it.id == "item.unsupported" } == true
        }.cipher()
        assertFalse(unsupported.items.any { it.id.startsWith("item.content.") })
    }

    private fun SendViewState.cipher() = assertIs<SendViewState.Content.Cipher>(content)

    private fun SendViewState.Content.Cipher.valueRow(id: String) =
        assertIs<VaultViewItem.Value>(items.single { it.id == id })

    private fun SendViewState.Content.Cipher.note() = items.filterIsInstance<VaultViewItem.Note>().single().content
}
