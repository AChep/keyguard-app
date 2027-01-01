package com.artemchep.keyguard.apple.model

import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentStatus
import com.artemchep.keyguard.feature.attachments.SelectableItemState
import com.artemchep.keyguard.feature.attachments.model.AttachmentItem
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.markdown.MarkdownParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DetailLiveRowsTest {
    @Test
    fun aQueuedUpdateCannotPublishAfterItsVersionRetires() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val next = CompletableDeferred<Unit>()
            val published = mutableListOf<String>()
            val updates = flow {
                var current = true
                emit(VersionedDetail("retired") { current })
                current = false
                next.await()
                emit(VersionedDetail("current") { true })
            }
            val collector = launch { updates.collectDetailOnMain { published += it } }
            runCurrent()
            assertTrue(published.isEmpty())
            next.complete(Unit)
            collector.join()
            assertEquals(listOf("current"), published)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun restorableEntriesObserveRowsAndMarkReadOnlyWhileVisible() = runTest {
        val visible = MutableStateFlow(false)
        val alive = MutableSharedFlow<Unit>()
        val rows = MutableStateFlow("original")
        var creates = 0
        val emitted = mutableListOf<String>()
        val collector = visibleDetailState(visible, alive, "loading") {
            creates++
            rows
        }.onEach { emitted += it }.launchIn(backgroundScope)
        runCurrent()
        assertEquals(0, creates)
        assertEquals(0, alive.subscriptionCount.value)
        visible.value = true
        runCurrent()
        assertEquals(1, alive.subscriptionCount.value)
        assertEquals(1, rows.subscriptionCount.value)
        visible.value = false
        runCurrent()
        assertEquals(0, alive.subscriptionCount.value)
        assertEquals(0, rows.subscriptionCount.value)
        rows.value = "changed"
        visible.value = true
        runCurrent()
        assertEquals(1, creates)
        assertEquals(listOf("loading", "original", "loading", "changed"), emitted)
        collector.cancel()
        runCurrent()
        assertEquals(0, alive.subscriptionCount.value)
        assertEquals(0, rows.subscriptionCount.value)
    }

    @Test
    fun coveringAnEntryDuringStartupDoesNotLeaveTwoAccessMonitors() = runTest {
        val visible = MutableStateFlow(true)
        val alive = MutableSharedFlow<Unit>()
        val ready = CompletableDeferred<Unit>()
        val rows = MutableStateFlow("ready")
        var creates = 0
        val emitted = mutableListOf<String>()
        val job = visibleDetailState(visible, alive, "loading") {
            creates++
            ready.await()
            rows
        }.onEach { emitted += it }.launchIn(backgroundScope)
        runCurrent()
        visible.value = false
        runCurrent()
        ready.complete(Unit)
        runCurrent()
        assertEquals(0, rows.subscriptionCount.value)
        assertEquals(0, alive.subscriptionCount.value)
        visible.value = true
        runCurrent()
        assertEquals(1, creates)
        assertEquals(listOf("loading", "ready"), emitted)
        job.cancel()
    }

    private fun attachment(
        status: MutableStateFlow<AttachmentItem.Status>,
        offline: MutableStateFlow<OfflineAttachmentStatus>,
        actions: MutableStateFlow<List<ContextItem>>,
    ) = AttachmentItem(
        key = "file",
        name = "file",
        extension = null,
        size = null,
        statusState = status,
        offlineState = offline,
        actionsState = actions,
        selectableState = MutableStateFlow(
            SelectableItemState(selecting = false, selected = false, onClick = null, onLongClick = null),
        ),
    )

    @Test
    fun onlyTheFileRowObservesByteProgress() = runTest {
        val status = MutableStateFlow<AttachmentItem.Status>(AttachmentItem.Status.Loading(0, 10))
        val offline = MutableStateFlow<OfflineAttachmentStatus>(OfflineAttachmentStatus.Saving(0, 10))
        val actions = MutableStateFlow<List<ContextItem>>(emptyList())
        val file = attachment(status, offline, actions)
        val rows = listOf(VaultViewItem.Attachment(id = "file", item = file))
        var snapshots = 0
        var handlers = emptyMap<String, () -> Unit>()
        val detail = combine(rows.detailItemStateFlows()) {
            val current = mutableMapOf<String, () -> Unit>()
            val snapshot = buildVaultItemSnapshots(
                items = rows,
                leContext = LeContext(),
                actionHandlers = current,
                attachmentScope = backgroundScope,
            ).single()
            snapshots++
            handlers = current
            snapshot
        }
        var latest: AttachmentProgressSource? = null
        val parent = detail.onEach { latest = it.attachment?.updates }.launchIn(backgroundScope)
        runCurrent()
        val progress = mutableListOf<AttachmentFieldSnapshot>()
        val row = assertNotNull(latest).updates().onEach { progress += it }.launchIn(backgroundScope)
        runCurrent()
        repeat(10) { index ->
            val bytes = (index + 1).toLong()
            status.value = AttachmentItem.Status.Loading(bytes, 10)
            offline.value = OfflineAttachmentStatus.Saving(bytes, 10)
            runCurrent()
        }
        assertEquals(1, snapshots)
        assertEquals(1f, progress.last().progress)
        assertEquals(1f, progress.last().offline?.progress)
        assertTrue(progress.size >= 11)
        status.value = AttachmentItem.Status.Downloaded("file:///fixture")
        offline.value = OfflineAttachmentStatus.Available
        var invoked = false
        actions.value = listOf(FlatItemAction(title = TextHolder.Value("Open"), onClick = { invoked = true }))
        runCurrent()
        assertTrue(snapshots > 1)
        assertNull(latest)
        handlers.values.single().invoke()
        assertTrue(invoked)
        row.cancel()
        parent.cancel()
        runCurrent()
        assertEquals(0, status.subscriptionCount.value)
        assertEquals(0, offline.subscriptionCount.value)
        assertEquals(0, actions.subscriptionCount.value)
    }

    @Test
    fun concealedNoteWithholdsEvenMarkdownUntilTheSharedGateAllowsIt() = runTest {
        var approve: (() -> Unit)? = null
        val note = VaultViewItem.Note(
            id = "note.text",
            content = VaultViewItem.Note.Content.of(MarkdownParser(), markdown = true, text = "**sample**"),
            visibility = Visibility(
                concealed = true,
                transformUserEvent = { show, set -> if (show) approve = { set(true) } },
            ),
        )
        val handlers = mutableMapOf<String, () -> Unit>()
        val reveals = DetailReveals(null)
        suspend fun project(row: VaultViewItem.Note) = buildVaultItemSnapshots(
            items = listOf(row),
            leContext = LeContext(),
            actionHandlers = handlers,
            reveals = reveals,
        ).single()
        val initial = project(note)
        assertNull(initial.text)
        assertFalse(initial.isVisible)
        val action = handlers.getValue(assertNotNull(initial.revealActionId))
        action()
        assertNull(project(note).text)
        assertNotNull(approve).invoke()
        val shown = project(note)
        assertTrue(shown.isVisible)
        assertTrue(shown.markdown)
        assertEquals("**sample**", shown.text)
        val locked = project(note.copy(visibility = Visibility(concealed = true, hidden = true)))
        assertNull(locked.text)
        assertNull(locked.revealActionId)
        action()
        assertNull(project(note).text)
    }
}
