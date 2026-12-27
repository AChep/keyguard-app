package com.artemchep.keyguard.feature.auth.nativeaccount.icon

import com.artemchep.keyguard.common.model.icon.AccountIcons
import com.artemchep.keyguard.common.model.icon.testIcon
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.answerPassword
import com.artemchep.keyguard.feature.auth.nativeaccount.wrapSeed
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.platform.leParseUri
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.io.encoding.Base64
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.writeBytes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

internal abstract class NativeIconEditorFixture {
    protected val screen = NativeFakeScreen()
    protected val owner = shareableHost()
    protected val editor = editorFor(CurrentPlatform)
    protected val png = testIcon(-1)

    protected fun editorFor(platform: Platform) = IconEditor(
        scope = screen.create(),
        accountId = owner.accountId,
        files = FileServiceImpl(),
        writer = NativeAccountSave(owner.manager, testNativeCrypto, owner.clock),
        host = owner.host(),
        confirmations = ConfirmationRouteFactoryDefault,
        platform = platform,
    )

    protected fun stateOf(icons: AccountIcons) =
        editor.state(icons, owner = true, edit = editor.change.value, working = false)

    @AfterTest
    fun close() {
        screen.scope.cancel()
        owner.driver.close()
    }
}

internal class NativeIconPickerTest : NativeIconEditorFixture() {
    private suspend fun openPicker(
        icons: AccountIcons,
        audience: IconAudience,
    ) = coroutineScope {
        val state = stateOf(icons)
        val picker = async(start = CoroutineStart.UNDISPATCHED) { state.picker.first() }
        state.choose(audience)
        assertIs<FilePickerIntent.OpenDocument>(picker.await())
    }

    @Test
    fun aFailedPickLeavesTheEditorReadyForAnotherImage() = runBlocking {
        val path = createTempFile(suffix = ".png")
        val selected = FilePickerResult(leParseUri(path.toUri().toString()), "icon.png", null)
        suspend fun pick() = withTimeout(30.seconds) {
            openPicker(AccountIcons(), IconAudience.Personal).onResult(selected)
            editor.busy.first { !it }
        }
        try {
            pick()
            assertNull(editor.change.value)
            assertEquals(1, screen.messages.size)
            path.writeBytes(Base64.decode(png))
            pick()
            val draft = assertNotNull(editor.change.value)
            assertEquals(IconAudience.Personal, draft.audience)
            assertEquals(png, draft.png)
        } finally {
            path.deleteIfExists()
        }
    }

    private fun pickDuringSync(
        before: AccountIcons,
        audience: IconAudience,
        arrived: AccountIcons,
    ) = runBlocking {
        val path = createTempFile(suffix = ".png")
        try {
            path.writeBytes(Base64.decode(png))
            withTimeout(30.seconds) {
                val intent = openPicker(before, audience)
                stateOf(arrived)
                assertNull(editor.change.value)
                intent.onResult(FilePickerResult(leParseUri(path.toUri().toString()), "icon.png", null))
                editor.busy.first { !it }
            }
        } finally {
            path.deleteIfExists()
        }
    }

    @Test
    fun aReplacementPickSurvivesTheOriginalPreviewArrivingBySync() {
        val missing = AccountIcons(sharedRevision = "owner", sharedMissing = true)
        val original = testIcon(0)
        editor.change.value = missing.editIcon(IconAudience.Shared, original)
        val arrived = missing.copy(shared = original, sharedMissing = false)
        pickDuringSync(missing, IconAudience.Shared, arrived)
        val replacement = assertNotNull(editor.change.value)
        assertEquals(png, replacement.png)
        assertTrue(replacement.isCurrent(arrived))
    }

    @Test
    fun reselectingAnImageRemovedWhilePickingReportsAConflict() {
        pickDuringSync(AccountIcons(personal = png), IconAudience.Personal, AccountIcons())
        assertNull(editor.change.value)
        assertEquals(1, screen.messages.size)
        assertEquals(0, screen.closed.get())
    }

    @Test
    fun mobilePickerKeepsItsAudienceUntilCancelled() = runBlocking {
        val mobile = editorFor(Platform.Mobile.Ios.Jvm)
        val state = mobile.state(AccountIcons(), owner = true, edit = null, working = false)
        val picks = mutableListOf<FilePickerIntent.OpenDocument>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            state.picker.collect { picks += assertIs<FilePickerIntent.OpenDocument>(it) }
        }
        try {
            state.choose(IconAudience.Personal)
            state.choose(IconAudience.Shared)
            yield()
            picks.single().onResult(null)
            state.choose(IconAudience.Shared)
            yield()
            assertEquals(2, picks.size)
        } finally {
            collector.cancel()
        }
    }
}

internal class NativeIconEditorTest : NativeIconEditorFixture() {
    private fun save(icons: AccountIcons = AccountIcons()) = runBlocking {
        val state = stateOf(icons)
        assertNotNull(state.save).invoke()
        withTimeout(30.seconds) { editor.busy.first { !it } }
        assertTrue(screen.errors.isEmpty(), screen.errors.toString())
    }

    @Test
    fun removingADraftInvalidatesItsPreviousSaveCallback() = runBlocking {
        editor.change.value = AccountIcons().editIcon(IconAudience.Personal, png)
        val state = stateOf(AccountIcons())
        state.remove(IconAudience.Personal)
        assertNotNull(state.save).invoke()
        withTimeout(30.seconds) { editor.busy.first { !it } }
        assertEquals(0, screen.closed.get())
        assertNull(editor.change.value)
        val profile = owner.locked { it.profileQueries.getByAccountId(owner.accountId).executeAsOne().data_ }
        assertNull(profile.accountIcons.personal)
    }

    @Test
    fun anIdenticalImageReceivedDuringAPreviewNeedsNoApproval() {
        val missing = AccountIcons(sharedRevision = "owner", sharedMissing = true)
        editor.change.value = missing.editIcon(IconAudience.Shared, png)
        val arrived = missing.copy(shared = png, sharedMissing = false)
        val state = stateOf(arrived)
        assertNull(state.save)
        assertNull(editor.change.value)
        assertEquals(png, state.icons.shared)
    }

    @Test
    fun aPersonalEditThatSyncedDuringPreviewNeedsNoSave() {
        editor.change.value = AccountIcons().editIcon(IconAudience.Personal, png)
        val arrived = AccountIcons(personal = png)
        val state = stateOf(arrived)
        assertNull(state.save)
        assertNull(editor.change.value)
    }

    @Test
    fun personalConflictBetweenPreviewAndSaveClearsTheDraft() {
        editor.change.value = AccountIcons().editIcon(IconAudience.Personal, png)
        val synced = testIcon(0)
        owner.saved(NativeChange.PersonalIcon(synced, null))
        save()
        assertNull(editor.change.value)
        assertEquals(0, screen.closed.get())
        assertEquals(1, screen.messages.size)
    }

    @Test
    fun personalSaveClosesWithoutAnApproval() {
        editor.change.value = AccountIcons().editIcon(IconAudience.Personal, png)
        save()
        assertEquals(1, screen.closed.get())
        val profile = owner.locked { it.profileQueries.getByAccountId(owner.accountId).executeAsOne().data_ }
        assertEquals(png, profile.accountIcons.personal)
    }

    @Test
    fun decliningKeepsThePreviewButAConflictDuringApprovalDiscardsIt() {
        owner.wrapSeed("password")
        val draft = AccountIcons().editIcon(IconAudience.Shared, png)
        editor.change.value = draft
        screen.answers += { ConfirmationResult.Deny }
        save()
        assertEquals(draft, editor.change.value)
        screen.answers += { args ->
            val other = NativeSigningAction.VaultIcon(null, png)
            val signed = owner.signed { signer, db, seed, now ->
                signer.vaultIcon(db, owner.accountId, other, seed, now)
            }
            assertIs<NativeHostAnswer.Signed>(signed)
            args.answerPassword("password")
        }
        save()
        assertNull(editor.change.value)
        assertEquals(0, screen.closed.get())
        assertEquals(1, screen.messages.size)
    }
}
