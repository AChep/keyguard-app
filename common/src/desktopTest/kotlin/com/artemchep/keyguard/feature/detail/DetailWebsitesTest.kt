package com.artemchep.keyguard.feature.detail

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DGlobalUrlOverride
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.common.service.placeholder.impl.CustomPlaceholder
import com.artemchep.keyguard.common.service.placeholder.impl.TextReplaceRegexPlaceholder
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.ElevatedAccessResult
import com.artemchep.keyguard.feature.home.vault.apple.JvmTestTranslator
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.transformShapes
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewState
import com.artemchep.keyguard.feature.home.vault.screen.content.DetailPlaceholderUsage
import com.artemchep.keyguard.feature.home.vault.screen.content.cipherUriHoldersIo
import com.artemchep.keyguard.feature.home.vault.screen.content.testCipherContentServices
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.linked_uri
import com.artemchep.keyguard.res.linked_uris
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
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
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class DetailWebsitesTest {
    private val plain = "https://example.org/path"
    private val shortcut =
        KeyPress(GlobalShortcutKey.F, isCtrlPressed = true, isMetaPressed = true, isShiftPressed = true)
    private val override = DGlobalUrlOverride(
        name = "External",
        regex = Regex(".*"),
        command = "https://example.net/{PASSWORD}",
        createdDate = TEST_INSTANT,
        enabled = true,
    )

    @Test
    fun delayedRulesAndWatchtowerDoNotDelayFieldsOrEnableAnUnresolvedShortcut() = runTest {
        val login = DetailTestScope.login().copy(uris = listOf(DSecret.Uri(plain)), ignoredAlerts = emptyMap())
        val fixture = DetailTestScope(this, login)
        val rules = CompletableDeferred<Unit>()
        val alerts = CompletableDeferred<Unit>()
        fixture.overrideGate = rules
        fixture.watchtowerGate = alerts
        fixture.show()
        val states = fixture.rows()
        runCurrent()
        val username = states.value.username()
        val pending = states.value.links()
        assertEquals(listOf("link.website", "link.pending"), pending.map { it.id })
        val section = assertIs<VaultViewItem.Section>(pending.first())
        assertEquals(JvmTestTranslator.translate(Res.string.linked_uri), section.text)
        val loading = assertIs<VaultViewItem.Status>(pending.last())
        assertNull(loading.action)
        assertFalse(loading.error)
        assertFalse(fixture.press(shortcut))
        rules.complete(Unit)
        val ready = states.first { it.any { row -> row is VaultViewItem.Uri } }
        runCurrent()
        assertSame(username, ready.username())
        assertEquals(pending.first(), ready.links().first())
        assertTrue(ready.links().none { it is VaultViewItem.Status })
        assertEquals(plain, ready.filterIsInstance<VaultViewItem.Uri>().single().title.text)
        assertTrue(fixture.press(shortcut))
        assertIs<NavigationIntent.NavigateToBrowser>(fixture.navigation.intents.single())
        fixture.overrides.value = listOf(override)
        val updated = states.first { it.filterIsInstance<VaultViewItem.Uri>().singleOrNull()?.overrides?.size == 1 }
        assertSame(username, updated.username())
        alerts.complete(Unit)
    }

    @Test
    fun loadingUsesTheHeadingOfTheGroupThatWillReceiveTheLinks() = runTest {
        val app = DSecret.Uri("androidapp://com.example")
        for (uris in listOf(listOf(app), listOf(app, DSecret.Uri(plain)))) {
            val fixture = DetailTestScope(this, DetailTestScope.login().copy(uris = uris))
            val gate = CompletableDeferred<Unit>()
            fixture.overrideGate = gate
            val states = fixture.rows()
            runCurrent()
            val pending = states.value.links()
            val group = if (uris.size == 1) "link.app" else "link.website"
            assertEquals(listOf(group, "link.pending"), pending.map { it.id })
            gate.complete(Unit)
            val ready = states.first { it.filterIsInstance<VaultViewItem.Uri>().size == uris.size }
            assertEquals(pending.first(), ready.single { it.id == group })
        }
    }

    @Test
    fun insertingASectionOnlyReshapesItsNewNeighbors() {
        val original = List(4) { VaultViewItem.Value(id = it.toString(), title = null, value = "") }
            .transformShapes()
        val split = (original.take(2) + VaultViewItem.Section("websites") + original.drop(2)).transformShapes()
        assertSame(original.first(), split.first())
        assertSame(original.last(), split.last())
        assertEquals(ShapeState.END, assertIs<VaultViewItem.Value>(split[1]).shapeState)
        assertEquals(ShapeState.START, assertIs<VaultViewItem.Value>(split[3]).shapeState)
        val restored = split.filterNot { it.id == "websites" }.transformShapes()
        assertEquals(original, restored)
    }

    @Test
    fun failedOverrideRulesLeaveFieldsAvailableAndCanBeRetried() = runTest {
        val fixture = DetailTestScope(this, DetailTestScope.login().copy(uris = listOf(DSecret.Uri(plain))))
        val gate = CompletableDeferred<Unit>()
        fixture.overrideGate = gate
        fixture.show()
        val states = fixture.rows()
        gate.completeExceptionally(IllegalStateException("Offline"))
        val failed = states.first { items -> items.any { it.id == "link.retry" } }
        assertTrue(failed.any { it.id == "login.username" })
        assertFalse(fixture.press(shortcut))
        val links = failed.links()
        assertEquals(listOf("link.website", "link.retry"), links.map { it.id })
        val retry = assertIs<VaultViewItem.Status>(links.last())
        assertTrue(retry.error)
        assertEquals(ShapeState.ALL, retry.shapeState)
        fixture.overrideGate = null
        assertNotNull(retry.action).onClick()
        val ready = states.first { rows -> rows.any { it is VaultViewItem.Uri } }
        assertEquals(links.first(), ready.links().first())
        assertTrue(ready.links().none { it is VaultViewItem.Status })
        runCurrent()
        assertTrue(fixture.press(shortcut))
        assertIs<NavigationIntent.NavigateToBrowser>(fixture.navigation.intents.single())
    }

    @Test
    fun aBrokenPlaceholderKeepsTheOriginalUriAndDoesNotExposeWithheldLinks() = runTest {
        val invalid = "{T-REPLACE-RX:/text/[/replacement/}"
        val original = DSecret.Uri("$plain/$invalid")
        val cipher = DetailTestScope.login().copy(
            uris = listOf(original, DSecret.Uri("$plain/{PASSWORD}/$invalid"), DSecret.Uri(plain)),
        )
        val usage = DetailPlaceholderUsage(cipher, TEST_INSTANT, allowSecrets = false)
        val links = cipherUriHoldersIo(
            linkInfoExtractors = emptyList(),
            services = testCipherContentServices(placeholderFactories = listOf(TextReplaceRegexPlaceholder.Factory())),
            now = TEST_INSTANT,
            cipher = cipher,
            urlOverrides = listOf(override.copy(command = invalid)),
            usage = usage,
        ).bind()
        assertEquals(listOf(original, DSecret.Uri(plain)), links.map { it.uri })
        assertTrue(usage.withheld)
        assertTrue(links.all { it.overrides.single().contentOrException.isLeft() })
    }

    @Test
    fun rePromptGuardsSecretSubstitutionAndOldLinksLoseAuthority() = runTest {
        val original = DetailTestScope.login()
        val login = original.copy(
            reprompt = true,
            login = original.login!!.copy(password = "protected"),
            uris = listOf(DSecret.Uri(plain), DSecret.Uri("https://example.com/{PASSWORD}")),
        )
        val fixture = DetailTestScope(this, login)
        fixture.overrides.value = listOf(override)
        val states = fixture.rows()
        val before = states.first { rows -> rows.any { it.id == "link.reveal" } }
        val links = before.links()
        assertEquals(3, links.size)
        val section = assertIs<VaultViewItem.Section>(links.first())
        assertEquals(JvmTestTranslator.translate(Res.string.linked_uris), section.text)
        val visible = assertIs<VaultViewItem.Uri>(links[1])
        assertTrue(visible.overrides.isEmpty())
        assertEquals(ShapeState.START, visible.shapeState)
        val protected = assertIs<VaultViewItem.Status>(links.last())
        assertEquals(ShapeState.END, protected.shapeState)
        assertFalse(protected.error)
        assertNotNull(protected.action).onClick()
        runCurrent()
        fixture.accessPrompt().resultTransmitter(ElevatedAccessResult.Allow)
        val after = states.first { it.filterIsInstance<VaultViewItem.Uri>().size == 2 }
        assertSame(before.username(), after.username())
        assertEquals(section, after.links().first())
        assertTrue(after.links().none { it is VaultViewItem.Status })
        val link = after.filterIsInstance<VaultViewItem.Uri>().single { it.title.text.endsWith("protected") }
        assertEquals("https://example.net/protected", link.overrides.single().text)
        val drag = assertNotNull(link.drag)
        assertNotNull(drag.url)
        fixture.overrides.value = emptyList()
        states.first { rows -> rows.any { it is VaultViewItem.Uri && it.overrides.isEmpty() } }
        for (menu in listOf(link.dropdown, link.overrides.single().dropdown)) {
            val oldCopy = menu.filterIsInstance<FlatItemAction>().first { it.type == FlatItemAction.Type.COPY }
            assertNotNull(oldCopy.onClick).invoke()
        }
        assertTrue(fixture.clipboard.clips.isEmpty())
        assertNull(drag.url)
    }

    @Test
    fun aWithheldOverrideDoesNotAddAnotherUriToTheHeading() = runTest {
        val login = DetailTestScope.login().copy(reprompt = true, uris = listOf(DSecret.Uri(plain)))
        val fixture = DetailTestScope(this, login)
        fixture.overrides.value = listOf(override)
        val before = fixture.rows().first { rows -> rows.any { it.id == "link.reveal" } }
        val links = before.links()
        val section = assertIs<VaultViewItem.Section>(links.first())
        assertEquals(JvmTestTranslator.translate(Res.string.linked_uri), section.text)
        assertEquals(plain, links.filterIsInstance<VaultViewItem.Uri>().single().title.text)
        assertEquals("link.reveal", links.last().id)
    }

    @Test
    fun nestedSubstitutionsAndExpiringValuesAreCheckedByTheFormatter() = runTest {
        val cipher = DetailTestScope.login(withCode = true).copy(
            fields = listOf(
                DSecret.Field("lookup", "secret", type = DSecret.Field.Type.Text),
                DSecret.Field("secret", "value", type = DSecret.Field.Type.Hidden),
                DSecret.Field("İnfo", "private", type = DSecret.Field.Type.Hidden),
            ),
        )
        val placeholders = listOf(CustomPlaceholder(cipher))
        val denied = DetailPlaceholderUsage(cipher, TEST_INSTANT, false)
        assertEquals("secret", denied.format("{S:lookup}", placeholders))
        assertNull(denied.format("{S:{S:lookup}}", placeholders))
        assertNull(denied.format("{Otp}", placeholders))
        assertNull(denied.format("{PA\u017F\u017FWORD}", placeholders))
        assertNull(denied.format("{S:İnfo}", placeholders))
        assertTrue(denied.withheld)
        assertEquals(plain, denied.format(plain, placeholders))
        val allowed = DetailPlaceholderUsage(cipher, Instant.fromEpochSeconds(50), true)
        assertEquals("value", allowed.format("{S:{S:lookup}}", placeholders))
        assertNull(allowed.expires)
        allowed.format("{OTP}", placeholders)
        assertEquals(Instant.fromEpochSeconds(60), allowed.expires)
        allowed.format("{dt_utc_second}", placeholders)
        assertEquals(Instant.fromEpochSeconds(51), allowed.expires)
    }

    private fun List<VaultViewItem>.links() = filter { it.id.startsWith("link.") }

    private fun List<VaultViewItem>.username() = assertIs<VaultViewItem.Value>(single { it.id == "login.username" })

    private suspend fun DetailTestScope.rows() = vault()
        .filter { it.content is VaultViewState.Content.Cipher }
        .map { (it.content as VaultViewState.Content.Cipher).items }
        .stateIn(screen)
}
