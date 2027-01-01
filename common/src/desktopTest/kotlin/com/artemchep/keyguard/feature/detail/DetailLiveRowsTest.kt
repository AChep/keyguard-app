package com.artemchep.keyguard.feature.detail

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import arrow.core.Either
import com.artemchep.keyguard.common.model.DGpgKeyserverState
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.common.model.GpgKeyserverVerificationStatus
import com.artemchep.keyguard.common.model.TotpCode
import com.artemchep.keyguard.common.service.download.DownloadProgress
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.feature.attachments.model.AttachmentDragPreparer
import com.artemchep.keyguard.feature.attachments.model.AttachmentItem
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.ElevatedAccessResult
import com.artemchep.keyguard.feature.dragout.compose.DragOutTestContent
import com.artemchep.keyguard.feature.dragout.model.DragOutCapabilities
import com.artemchep.keyguard.feature.dragout.model.DragPayload
import com.artemchep.keyguard.feature.home.vault.component.requestVisibility
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewState
import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.totp.TotpCodeState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class DetailLiveRowsTest {
    @Test
    fun aVisibilityRequestUpdatesLocalStateOnlyAfterApproval() {
        val initial = Visibility.Event(false, Instant.DISTANT_PAST)
        val state = mutableStateOf(initial)
        lateinit var approve: () -> Unit
        val config = Visibility(concealed = true, transformUserEvent = { value, accept ->
            approve = { accept(value) }
        })
        var focusNote = false
        state.requestVisibility(config, true) { accepted ->
            assertSame(initial, state.value)
            focusNote = accepted
        }
        assertSame(initial, state.value)
        assertFalse(focusNote)

        approve()
        assertTrue(focusNote)
        assertTrue(state.value.value)
        assertTrue(state.value.timestamp > initial.timestamp)
    }

    private val remoteId = "00000000-0000-4000-8000-000000000001"
    private val login = DetailTestScope.login(withCode = true).copy(
        service = BitwardenService(remote = BitwardenService.Remote(remoteId, TEST_INSTANT, null)),
        attachments = listOf(DSecret.Attachment.Remote("file", null, "open", "file.txt", null, 100L)),
    )

    @Test
    fun unrelatedChangesDoNotRebuildTheDetailButBacklinksAndReuseDo() = runTest {
        val fixture = DetailTestScope(this, login)
        fixture.ciphers.value = largeVault(login)
        var emissions = 0
        val states = fixture.vault().onEach { emissions++ }.stateIn(fixture.screen)
        val first = states.value.cipher()
        first.password().badge2.forEach { it.launchIn(fixture.screen) }
        runCurrent()
        val baseline = emissions
        val jobs = fixture.activeJobs()
        repeat(10) {
            fixture.editLastNote(it)
            runCurrent()
        }
        assertEquals(baseline, emissions)
        assertEquals(jobs, fixture.activeJobs())
        assertEquals(1, fixture.strengthCalls)
        assertEquals(1, fixture.leakCalls)
        val other = createSecret("other", accountId = "other-account", login = login.login)
        fixture.ciphers.value = listOf(login, other)
        val reused = states.first { it.contains("login.password.reused") }.cipher()
        assertEquals(2, reused.items.filterIsInstance<VaultViewItem.ReusedPassword>().single().count)
        val incoming = createSecret("source", links = listOf(DSecret.Link(remoteId)))
        fixture.ciphers.value = listOf(login, other.copy(archivedDate = TEST_INSTANT), incoming)
        val linked = states.first { it.contains("cipher_links.incoming") }
        assertFalse(linked.contains("login.password.reused"))
        assertTrue(linked.contains("cipher_links.incoming.source"))
        assertSame(first.totp().localStateFlow, linked.cipher().totp().localStateFlow)
        assertSame(first.attachment(), linked.cipher().attachment())
        assertEquals(1, fixture.strengthCalls)
        assertEquals(1, fixture.leakCalls)
        fixture.ciphers.value = listOf(login, incoming.copy(deletedDate = TEST_INSTANT))
        states.first { it.content is VaultViewState.Content.Cipher && !it.contains("cipher_links.incoming") }
        runCurrent()
        assertEquals(jobs, fixture.activeJobs())
    }

    @Test
    fun aProtectedAttachmentNeedsANewDragAfterApprovalAndRejectsStaleGestures() = runTest {
        val fixture = DetailTestScope(this, login.copy(reprompt = true))
        fixture.attachmentDrag = AttachmentDragPreparer(
            prepareAttachmentContent = { request, _ -> DragOutTestContent(request.name).content },
            capabilities = DragOutCapabilities(files = true, fileMaximumBytes = null, urls = true),
        )
        val states = fixture.vault().stateIn(fixture.screen)
        val drag = assertNotNull(states.value.cipher().items.filterIsInstance<VaultViewItem.Attachment>().single().drag)
        assertNull(drag.promisedFileName)
        fun startDrag(): DragPayload? {
            val results = mutableListOf<DragPayload?>()
            drag.start(results::add)
            runCurrent()
            return results.single()
        }
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            assertNull(startDrag())
            fixture.accessPrompt().resultTransmitter(ElevatedAccessResult.Allow)
            runCurrent()
            assertNotNull(startDrag()).use { assertEquals("file.txt", it.label) }
            fixture.ciphers.value = listOf(login)
            runCurrent()
            assertNull(startDrag())
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun delayedCodeDownloadAndPasswordCheckDoNotHoldUpTheUsernameOrOfferPrematureActions() = runTest {
        val fixture = DetailTestScope(this, login)
        val download = CompletableDeferred<Unit>()
        val strength = CompletableDeferred<Unit>()
        fixture.downloadGate = download
        fixture.strengthGate = strength
        var emissions = 0
        val states = fixture.vault().onEach { emissions++ }.stateIn(fixture.screen)
        val initial = states.value.cipher()
        assertTrue(states.value.contains("login.username"))
        val code = initial.totp().localStateFlow
        val file = initial.attachment()
        val badges = initial.password().badge2
        val badge = code.detailCodeFlow().stateIn(fixture.screen)
        assertIs<TotpCodeState.Loading>(badge.value)
        file.actionsState.launchIn(fixture.screen)
        file.statusState.launchIn(fixture.screen)
        badges.forEach { it.launchIn(fixture.screen) }
        runCurrent()
        assertTrue(code.value.dropdown.isEmpty())
        assertTrue(file.actionsState.value.isEmpty())
        assertTrue(badges.all { it.value == null })
        assertEquals(1, fixture.strengthCalls)
        val start = emissions
        download.complete(Unit)
        strength.complete(Unit)
        runCurrent()
        assertTrue(badges.any { it.value != null })
        assertTrue(file.actionsState.value.isNotEmpty())
        var previousCopy: (() -> Unit)? = null
        repeat(10) { index ->
            val value = "12345$index"
            fixture.otp.emit(Either.Right(TotpCode(value, TotpCode.IncrementBasedCounter(index.toLong()))))
            fixture.downloads.value = DownloadProgress.Loading(index.toLong(), 10L)
            runCurrent()
            val copy = code.value.dropdown.filterIsInstance<FlatItemAction>().first { it.id == "cipher.totp.copyCode" }
            assertEquals(1, fixture.otp.subscriptionCount.value)
            assertEquals(value, assertIs<TotpCodeState.Success>(badge.value).codeRaw)
            previousCopy?.invoke()
            assertEquals(index, fixture.clipboard.clips.size)
            previousCopy = assertNotNull(copy.onClick)
            assertNotNull(copy.onClick).invoke()
            assertEquals(value, fixture.clipboard.clips.last().value)
            assertEquals(index.toLong(), assertIs<AttachmentItem.Status.Loading>(file.statusState.value).downloaded)
        }
        assertEquals(start, emissions)
        fixture.screen.cancel()
        runCurrent()
        assertEquals(0, fixture.downloads.subscriptionCount.value)
        assertEquals(0, fixture.otp.subscriptionCount.value)
        assertEquals(0, fixture.offline.subscriptionCount.value)
    }

    @Test
    fun recollectingOrReplacingTheRevisionLeavesOnlyTheCurrentObservers() = runTest {
        val fixture = DetailTestScope(this, login)
        val producer = fixture.vault()
        val initial = producer.first().cipher()
        runCurrent()
        val jobs = fixture.activeJobs()
        repeat(5) {
            val current = producer.first().cipher()
            assertSame(initial.totp().localStateFlow, current.totp().localStateFlow)
            assertSame(initial.attachment(), current.attachment())
            runCurrent()
            assertEquals(jobs, fixture.activeJobs())
        }
        initial.totp().localStateFlow.launchIn(fixture.screen)
        initial.attachment().statusState.launchIn(fixture.screen)
        runCurrent()
        assertEquals(1, fixture.otp.subscriptionCount.value)
        assertEquals(1, fixture.downloads.subscriptionCount.value)
        repeat(5) { index ->
            fixture.ciphers.value = listOf(login.copy(revisionDate = TEST_INSTANT + (index + 1).seconds))
            runCurrent()
            val current = producer.first().cipher()
            assertTrue(current.version!!.isCurrent)
            assertFalse(initial.version!!.isCurrent)
            runCurrent()
            assertEquals(0, fixture.otp.subscriptionCount.value)
            assertEquals(0, fixture.downloads.subscriptionCount.value)
            // The two collectors above intentionally still hold references to retired rows.
            assertEquals(jobs + 2, fixture.activeJobs())
        }
    }

    @Test
    fun pinChecksAndIgnoredAlertsAreIndependentOfReuse() = runTest {
        val pin = login.copy(login = DSecret.Login(password = "1234"))
        val fixture = DetailTestScope(this, pin)
        fixture.checkPins.value = false
        val other = createSecret("other", login = pin.login)
        fixture.ciphers.value = listOf(pin, other)
        val states = fixture.vault().stateIn(fixture.screen)
        assertTrue(states.value.contains("login.password.reused"))
        assertTrue(states.value.cipher().password().badge2.isEmpty())
        fixture.checkPins.value = true
        val enabled = states.first { it.cipher().password().badge2.isNotEmpty() }
        assertEquals(2, enabled.cipher().password().badge2.size)
        val ignored = pin.copy(
            ignoredAlerts = pin.ignoredAlerts + mapOf(
                DWatchtowerAlertType.PWNED_PASSWORD to TEST_INSTANT,
                DWatchtowerAlertType.REUSED_PASSWORD to TEST_INSTANT,
            ),
        )
        fixture.ciphers.value = listOf(ignored, other)
        val next = states.first { (it.content as? VaultViewState.Content.Cipher)?.data == ignored }
        assertEquals(1, next.cipher().password().badge2.size)
        assertFalse(next.contains("login.password.reused"))
    }

    @Test
    fun customKeysFollowOnlyUniqueNativeIdsAndNeverContainFieldData() = runTest {
        fun field(
            id: String,
            value: String,
        ) = DSecret.Field(
            name = "duplicate",
            value = value,
            type = DSecret.Field.Type.Hidden,
            elementId = ElementId(id),
        )
        val fields = listOf(field("a", "first"), field("b", "second"), field("", "third"), field("", "fourth"))
        val fixture = DetailTestScope(this, login.copy(fields = fields))
        val producer = fixture.vault()
        fun VaultViewState.Content.Cipher.keys() = items.filterIsInstance<VaultViewItem.Value>()
            .filter { it.id.startsWith("custom.") }.associate { it.value to it.id }
        val before = producer.first().cipher()
        val first = before.keys()
        assertEquals("custom.id.a", first["first"])
        assertEquals(4, first.values.toSet().size)
        val duplicate = fields + listOf(field("a", "extra"))
        fixture.ciphers.value = listOf(login.copy(fields = fields.reversed()))
        runCurrent()
        val reordered = producer.first().cipher()
        assertEquals(first["first"], reordered.keys()["first"])
        assertFalse(before.version!!.isCurrent)
        fixture.ciphers.value = listOf(login.copy(fields = duplicate))
        runCurrent()
        val keys = producer.first().cipher().keys()
        assertEquals(5, keys.values.toSet().size)
        assertTrue(keys.values.none { key -> key.contains("duplicate") || key in first.keys })
    }

    @Test
    fun changingThemeUpdatesStyledRowsWithoutReplacingLiveObservers() = runTest {
        val linked = DSecret.Field(
            name = "Account",
            type = DSecret.Field.Type.Linked,
            linkedId = DSecret.Field.LinkedId.Login_Username,
        )
        val fixture = DetailTestScope(this, login.copy(fields = listOf(linked)))
        fixture.colors.value = DetailColors(content = Color.Red)
        val states = fixture.vault().stateIn(fixture.screen)
        fun color() = states.value.cipher().items.filterIsInstance<VaultViewItem.Label>()
            .single { it.id.startsWith("custom.") }.text.spanStyles.single().item.color
        val original = states.value.cipher()
        assertEquals(Color.Red, color())
        fixture.colors.value = DetailColors(content = Color.Green)
        runCurrent()
        assertEquals(Color.Green, color())
        assertSame(original.version, states.value.cipher().version)
        assertSame(original.totp().localStateFlow, states.value.cipher().totp().localStateFlow)
    }

    @Test
    fun anEmailIsUsableBeforeItsAvatarAndTheLookupIsShared() = runTest {
        val fixture = DetailTestScope(this, login.copy(login = login.login!!.copy(username = "person@example.org")))
        val gate = CompletableDeferred<Unit>()
        fixture.avatarGate = gate
        var emissions = 0
        val states = fixture.vault().onEach { emissions++ }.stateIn(fixture.screen)
        fun username() =
            states.value.cipher().items.filterIsInstance<VaultViewItem.Value>().single { it.id == "login.username" }
        val avatar = assertNotNull(username().avatar)
        avatar.launchIn(fixture.screen)
        avatar.launchIn(fixture.screen)
        runCurrent()
        assertEquals(1, fixture.avatarCalls)
        assertEquals("person@example.org", username().value)
        val count = emissions
        gate.complete(Unit)
        runCurrent()
        assertEquals(count, emissions)
        assertEquals("https://example.org/avatar", avatar.value?.url)
        fixture.markdown.value = true
        runCurrent()
        assertSame(avatar, username().avatar)
        assertEquals(1, fixture.avatarCalls)
        val beforeToggle = emissions
        fixture.gravatarEnabled.value = false
        runCurrent()
        assertNull(avatar.value)
        fixture.gravatarEnabled.value = true
        runCurrent()
        assertEquals("https://example.org/avatar", avatar.value?.url)
        assertEquals(2, fixture.avatarCalls)
        assertEquals(beforeToggle, emissions)
    }

    @Test
    fun keyserverChangesOnlyAffectTheSelectedKey() = runTest {
        val fingerprint = "1234567890ABCDEF1234567890ABCDEF12345678"
        val key = createSecret(
            id = "open",
            type = DSecret.Type.GpgKey,
            gpgKey = DSecret.GpgKey(fingerprint = fingerprint),
        )
        val fixture = DetailTestScope(this, key)
        val states = fixture.vault().stateIn(fixture.screen)
        assertTrue(states.value.contains("gpg.fingerprint"))
        assertFalse(states.value.contains("gpg.keyserver"))
        fixture.keyserver.value =
            DGpgKeyserverState(fingerprint, verificationStatus = GpgKeyserverVerificationStatus.VERIFIED)
        states.first { it.contains("gpg.keyserver") }
        fixture.ciphers.value = listOf(login)
        states.first { it.contains("login.username") }
        runCurrent()
        assertEquals(0, fixture.keyserver.subscriptionCount.value)
    }

    @Test
    fun codeShortcutReusesTheVisibleStreamAndCanReadAnOffscreenRow() = runTest {
        val fixture = DetailTestScope(this, login)
        fixture.show()
        val states = fixture.vault().stateIn(fixture.screen)
        val stream = states.value.cipher().totp().localStateFlow
        val visible = stream.launchIn(fixture.screen)
        val shortcut = KeyPress(
            GlobalShortcutKey.C,
            isCtrlPressed = true,
            isMetaPressed = true,
            isAltPressed = true,
        )
        fixture.otp.emit(Either.Right(TotpCode("123456", TotpCode.IncrementBasedCounter(0))))
        runCurrent()
        assertTrue(fixture.press(shortcut))
        runCurrent()
        assertEquals("123456", fixture.clipboard.clips.single().value)
        assertEquals(1, fixture.codeSubscriptions)

        visible.cancel()
        runCurrent()
        assertEquals(0, fixture.otp.subscriptionCount.value)
        fixture.otp.emit(Either.Right(TotpCode("654321", TotpCode.IncrementBasedCounter(1))))
        assertTrue(fixture.press(shortcut))
        runCurrent()
        assertEquals("654321", fixture.clipboard.clips.last().value)
        assertEquals(2, fixture.codeSubscriptions)
        assertEquals(0, fixture.otp.subscriptionCount.value)
    }
}

private fun DetailTestScope.activeJobs(): Int {
    fun count(job: kotlinx.coroutines.Job): Int = job.children.sumOf { 1 + count(it) }
    return count(screen.coroutineContext.job)
}

private fun VaultViewState.contains(id: String) =
    (content as? VaultViewState.Content.Cipher)?.items?.any { it.id == id } == true

private fun VaultViewState.Content.Cipher.totp() = items.filterIsInstance<VaultViewItem.Totp>().single()

private fun VaultViewState.Content.Cipher.attachment() =
    items.filterIsInstance<VaultViewItem.Attachment>().single().item
