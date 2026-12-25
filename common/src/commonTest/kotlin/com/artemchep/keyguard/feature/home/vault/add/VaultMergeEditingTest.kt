package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.create.CreateRequest.Merge.PostAction
import com.artemchep.keyguard.common.model.create.StaleEditException
import com.artemchep.keyguard.common.model.create.VaultVersion
import com.artemchep.keyguard.common.usecase.CipherSnapshot
import com.artemchep.keyguard.common.usecase.CipherSnapshotKey
import com.artemchep.keyguard.common.usecase.GetCipherSnapshots
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.editor.DraftFieldScope
import com.artemchep.keyguard.feature.editor.EditorController
import com.artemchep.keyguard.feature.editor.acceptSaved
import com.artemchep.keyguard.feature.editor.reviewDialog
import com.artemchep.keyguard.presentation.editor.ConflictChoice
import com.artemchep.keyguard.presentation.editor.EditorChange
import com.artemchep.keyguard.provider.bitwarden.usecase.CipherMergeImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.GetCiphersImpl
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class VaultMergeEditingTest {
    @BeforeTest
    fun start() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun stop() = Dispatchers.resetMain()

    private val field = DSecret.Field(
        name = "name",
        value = "stored",
        type = DSecret.Field.Type.Text,
        elementId = ElementId("A"),
    )
    private val first = createSecret("first", name = "First", notes = "Original").copy(fields = listOf(field))
    private val second = createSecret("second", name = "Second", accountId = "other-account")
    private val originals = listOf(first, second)

    private fun DSecret.at(counter: Long) = CipherSnapshot(this, CipherSnapshotKey(id, counter))

    private inner class Fixture(
        val test: TestScope,
        initial: List<CipherSnapshot>,
    ) {
        val scope = AddStateTestScope(test.backgroundScope)
        val snapshots = MutableStateFlow(initial)
        val combine = CipherMergeImpl()
        val form = VaultForm(
            scope,
            AddRoute.Args(
                initialValue = combine(originals),
                merge = AddRoute.Args.Merge(originals),
                ownershipRo = false,
            ),
        )
        lateinit var editor: EditorController<VaultInput, VaultVersion>
        lateinit var page: DraftFieldScope
        val status get() = editor.state.value

        suspend fun open() {
            val source = GetCiphersImpl(
                object : GetCipherSnapshots {
                    override fun invoke() = snapshots
                },
                object : WindowCoroutineScope {
                    override val coroutineContext = test.backgroundScope.coroutineContext
                },
            )
            editor = form.editor(source, combine)
            assertFalse(status.canSave)
            load()
        }

        fun load() {
            page = form.fields(test.backgroundScope)
            // The screen registers controls before publishing a ready page and its review.
            form.pages.value.args.initialValue?.fields?.firstOrNull()?.let { field ->
                page.textFieldHandle("field.initial.0.text", field.value.orEmpty())
            }
            form.loaded(page)
            test.runCurrent()
        }

        fun submit(): CreateRequest? {
            var saved: CreateRequest? = null
            editor.submit(
                lease = { {} },
                write = { input, version ->
                    saved = input.request(CreateRequest(now = Instant.fromEpochSeconds(1)), version)
                    listOf("merged")
                },
                onSaved = {},
            )
            test.runCurrent()
            return saved
        }
    }

    private suspend fun TestScope.open(initial: List<CipherSnapshot> = listOf(second.at(2), first.at(1))) =
        Fixture(this, initial).also { it.open() }

    @Test
    fun changeToANonWinningSourceRequiresReviewAndResetsDestructiveConsent() = runTest {
        val f = open()
        val old = f.page
        f.form.selectPostAction(old, PostAction.TRASH)
        old.textFieldHandle("notes.note").onChange("mine")
        val revised = second.copy(name = "Changed")
        f.snapshots.value = listOf(revised.at(3), first.at(1))
        runCurrent()
        val review = assertNotNull(f.status.review)
        assertEquals(listOf(EditorChange(MERGE_SOURCES, elementId = "second")), review.incoming)
        review.open()
        assertFalse(f.editor.reviewDialog().items.single().canKeep)
        assertNull(f.submit())
        f.editor.acceptSaved()
        assertFalse(f.status.canSave)
        f.load()
        f.form.selectPostAction(old, PostAction.TRASH)
        assertEquals("Changed", f.form.pages.value.args.merge?.ciphers?.last()?.name)
        assertTrue(f.status.canSave)
        val request = assertNotNull(f.submit())
        assertNull(request.expectedVersion)
        assertEquals("mine", request.note)
        val merge = assertNotNull(request.merge)
        assertNull(merge.postAction)
        assertEquals(listOf("first", "second"), merge.sources.map { it.value.id })
        assertEquals(listOf(1L, 3L), merge.sources.map { it.version.counter })
    }

    @Test
    fun changesBeforeOpeningAndRepeatedUpdatesRejectAnObsoleteReview() = runTest {
        val f = open(listOf(first.copy(name = "pre-open").at(3), second.at(2)))
        val stale = assertNotNull(f.status.review)
        f.snapshots.value = listOf(first.copy(name = "latest", notes = "remote").at(4), second.at(2))
        f.page.textFieldHandle("notes.note").onChange("local")
        runCurrent()
        stale.open()
        assertEquals(first.name, f.form.capture().title)
        f.editor.acceptSaved()
        f.load()
        assertEquals("latest", f.form.capture().title)
        assertEquals("local", f.form.capture().notes)
        val conflict = assertNotNull(f.status.review)
        assertEquals(listOf(EditorChange("notes.note")), conflict.incoming)
        conflict.open()
        f.editor.reviewDialog().choose("notes.note", ConflictChoice.KeepMine)
        assertNotNull(f.editor.reviewDialog().apply)()
        f.form.selectPostAction(f.page, PostAction.ARCHIVE)
        val result = assertNotNull(f.submit())
        assertEquals(PostAction.ARCHIVE, result.merge?.postAction)
        assertEquals(4L, result.merge?.sources?.first()?.version?.counter)
        assertEquals("local", result.note)
    }

    @Test
    fun sourceRowIdsCannotSilentlyReplaceDraftRowsInANewItem() = runTest {
        val f = open()
        val key = "field.initial.0.text"
        f.page.textFieldHandle(key, "stored").onChange("mine")
        val updated = first.copy(fields = listOf(field.copy(value = "remote")))
        f.snapshots.value = listOf(updated.at(3), second.at(2))
        runCurrent()
        f.editor.acceptSaved()
        f.load()
        val seed = f.form.pages.value.args.initialValue?.fields?.single()
        assertEquals("stored", seed?.value)
        assertEquals("mine", f.page.textFieldHandle(key, "stored").sink.value.text)
        val conflict = assertNotNull(f.status.review)
        conflict.open()
        assertFalse(f.editor.reviewDialog().items.single().canKeep)
        assertFalse(f.status.canSave)
        f.editor.acceptSaved()
        f.load()
        assertEquals("remote", f.form.pages.value.args.initialValue?.fields?.single()?.value)
        assertTrue(f.status.canSave)
    }

    @Test
    fun metadataChangesAdvanceTheCheckedVersionsWithoutResettingTheDraft() = runTest {
        val f = open()
        f.form.selectPostAction(f.page, PostAction.ARCHIVE)
        f.snapshots.value = listOf(
            first.copy(synced = false, revisionDate = Instant.fromEpochSeconds(7), revision = 8L).at(8),
            createSecret("unrelated").at(3),
            second.at(2),
        )
        runCurrent()
        assertNull(f.status.review)
        assertTrue(f.status.canSave)
        val result = assertNotNull(f.submit()?.merge)
        assertEquals(PostAction.ARCHIVE, result.postAction)
        assertEquals(listOf(8L, 2L), result.sources.map { it.version.counter })
    }

    @Test
    fun missingTrashedMovedAndNewlyProtectedOriginalsBlockWriting() = runTest {
        val f = open()
        f.page.textFieldHandle("title").onChange("draft")
        val invalid = listOf(
            null,
            second.copy(deletedDate = Instant.fromEpochSeconds(1)),
            second.copy(accountId = "switched"),
            second.copy(organizationId = "org"),
            second.copy(reprompt = true),
            second.copy(type = DSecret.Type.Card),
        )
        invalid.forEachIndexed { index, item ->
            f.snapshots.value = listOfNotNull(first.at(1), item?.at(index + 3L))
            runCurrent()
            assertTrue(f.status.unavailable)
            assertNull(f.submit())
            assertEquals("draft", f.form.capture().title)
        }
        f.snapshots.value = listOf(first.at(1), second.at(99))
        runCurrent()
        assertTrue(f.status.canSave)
        assertEquals("draft", f.form.capture().title)
    }

    @Test
    fun lostWriteRaceReloadsTheWholeSelectionAndKeepsTheDraftOpen() = runTest {
        val f = open()
        f.page.textFieldHandle("title").onChange("mine")
        var released = false
        f.editor.submit(
            lease = { { released = true } },
            write = { _, _ ->
                f.snapshots.value = listOf(first.at(1), second.copy(notes = "elsewhere").at(4))
                throw StaleEditException()
            },
            onSaved = { error("Stale merge dismissed the editor") },
        )
        runCurrent()
        assertTrue(released)
        assertEquals("mine", f.form.capture().title)
        assertNotNull(f.status.review)
        assertFalse(f.status.canSave)
    }
}
