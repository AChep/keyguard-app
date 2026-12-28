package com.artemchep.keyguard.feature.imports

import com.artemchep.keyguard.common.usecase.CommitImportPlanResult
import com.artemchep.keyguard.common.usecase.ImportCommitStage
import com.artemchep.keyguard.feature.loading.LoadingTask
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.import_error_prepare_item
import com.artemchep.keyguard.res.import_error_start
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class ImportSourceLeaseTest {
    @Test
    fun `the failure screen uses the last stage without leaking the cause or reusing the source`() = runTest {
        val fixture = ImportFlowTestSupport(this)
        val claim = fixture.claimFile()
        val executor = LoadingTask(fixture.scope, this)
        fixture.scope.executeImportCommit(fixture.steps, claim, executor) { progress ->
            progress.stage = ImportCommitStage.Attachments
            progress.stage = ImportCommitStage.Prepare
            progress.failedItemIndex = 0
            error("sensitive field value")
        }
        advanceUntilIdle()

        val failure = assertIs<Step.Error>(fixture.steps.value)
        assertEquals(Res.string.import_error_prepare_item, fixture.translations.last())
        assertEquals("Translated", failure.message)
        assertEquals("Item", failure.failedItem?.item?.title)
        assertEquals(1, failure.failedItem?.position)
        fixture.scope.showClosedScreenCommitResult(failure)
        assertEquals("Translated", fixture.messages.single().title)
        assertNull(fixture.messages.single().text)
        assertNull(failure.retry)
        assertEquals(listOf("file:///tmp/export.json"), fixture.deletedFiles)
    }

    @Test
    fun `an independently cancelled commit ends the review and releases its source`() = runTest {
        val fixture = ImportFlowTestSupport(this)
        val claim = fixture.claimFile()
        val executor = LoadingTask(fixture.scope, this)
        fixture.scope.executeImportCommit(fixture.steps, claim, executor) {
            throw CancellationException("Read cancelled")
        }
        advanceUntilIdle()

        assertIs<Step.Error>(fixture.steps.value)
        assertFalse(executor.isExecutingFlow.value)
        assertEquals(listOf("file:///tmp/export.json"), fixture.deletedFiles)
    }

    @Test
    fun `cancelling just the running task clears the spinner without restoring a spent review`() = runTest {
        val fixture = ImportFlowTestSupport(this)
        val claim = fixture.claimFile()
        val executor = LoadingTask(fixture.scope, this)
        lateinit var task: Job
        fixture.scope.executeImportCommit(fixture.steps, claim, executor) {
            task = currentCoroutineContext().job
            awaitCancellation()
        }
        runCurrent()
        assertTrue(executor.isExecutingFlow.value)
        task.cancel()
        advanceUntilIdle()

        assertFalse(executor.isExecutingFlow.value)
        assertEquals(Step.Start, fixture.steps.value)
        assertEquals(listOf("file:///tmp/export.json"), fixture.deletedFiles)
    }

    @Test
    fun `cancelling the queued task before it starts ends a still visible review`() = runTest {
        val owner = CoroutineScope(coroutineContext + Job())
        try {
            val fixture = ImportFlowTestSupport(owner)
            val claim = fixture.claimFile()
            val executor = LoadingTask(fixture.scope, owner)
            var started = false
            fixture.scope.executeImportCommit(fixture.steps, claim, executor) {
                started = true
                CommitImportPlanResult(1, 0)
            }
            owner.coroutineContext.job.children.single().cancel()
            advanceUntilIdle()

            assertFalse(started)
            assertFalse(executor.isExecutingFlow.value)
            assertIs<Step.Error>(fixture.steps.value)
            assertEquals(Res.string.import_error_start, fixture.translations.last())
            assertEquals(listOf("file:///tmp/export.json"), fixture.deletedFiles)
        } finally {
            owner.cancel()
        }
    }

    @Test
    fun `locking before a commit starts releases the file and closes the backup`() = runTest {
        val owner = CoroutineScope(coroutineContext + Job())
        val fixture = ImportFlowTestSupport(owner)
        val backup = fixture.TestBackup()
        val claim = fixture.claimFile(backup)
        val executor = LoadingTask(fixture.scope, owner)
        var started = false
        fixture.scope.executeImportCommit(fixture.steps, claim, executor) {
            started = true
            CommitImportPlanResult(1, 0)
        }
        owner.cancel()
        advanceUntilIdle()

        assertFalse(started)
        assertFalse(executor.isExecutingFlow.value)
        assertEquals(Step.Start, fixture.steps.value)
        assertTrue(backup.closed)
        assertEquals(listOf("file:///tmp/export.json"), fixture.deletedFiles)
    }

    private fun ImportFlowTestSupport.claimFile(
        backup: ImportFlowTestSupport.TestBackup = TestBackup(),
    ): ImportCommitClaim {
        val review = Step.Review(
            plan = attachmentResult.plan,
            sourcePackageName = null,
            untitledLabel = "Untitled",
            held = setOf(Held.Source(backup), Held.FileCopy("file:///tmp/export.json")),
        )
        steps.set(review)
        return assertNotNull(steps.claimCommit(review))
    }

    @Test
    fun `a claimed file outlives the steps`() = runTest {
        val fixture = ImportFlowTestSupport(backgroundScope)
        val prompt = fixture.filePrompt()
        fixture.steps.set(prompt)
        fixture.sources.confirmPassword(prompt)
        runCurrent()
        fixture.requests.single().complete(fixture.attachmentResult)
        runCurrent()
        val review = assertIs<Step.Review>(fixture.steps.value)

        val lease = assertNotNull(fixture.steps.claimCommit(review)).lease
        assertNotNull(lease.source)
        // What the screen does as it closes mid-commit.
        fixture.steps.close()
        assertTrue(fixture.deletedFiles.isEmpty())
        assertNull(fixture.steps.claimCommit(review))

        lease.release()
        assertEquals(listOf(fixture.uriOf(prompt)), fixture.deletedFiles)
    }

    @Test
    fun `a file without attachments leaves nothing to claim`() = runTest {
        val fixture = ImportFlowTestSupport(backgroundScope)
        val prompt = fixture.filePrompt()
        fixture.steps.set(prompt)
        fixture.sources.confirmPassword(prompt)
        runCurrent()
        fixture.requests.single().complete(fixture.result)
        runCurrent()
        val review = assertIs<Step.Review>(fixture.steps.value)
        assertEquals(listOf(fixture.uriOf(prompt)), fixture.deletedFiles)

        val lease = assertNotNull(fixture.steps.claimCommit(review)).lease
        assertNull(lease.source)
        lease.release()
        assertEquals(listOf(fixture.uriOf(prompt)), fixture.deletedFiles)
    }

    @Test
    fun `a claimed backup outlives the steps`() = runTest {
        val fixture = ImportFlowTestSupport(backgroundScope)
        val prompt = fixture.backupPrompt()
        fixture.steps.set(prompt)
        fixture.sources.confirmPassword(prompt)
        runCurrent()
        fixture.sources.importSnapshot(assertIs<Step.Snapshots>(fixture.steps.value))
        runCurrent()
        fixture.requests.single().complete(fixture.attachmentResult)
        runCurrent()
        val review = assertIs<Step.Review>(fixture.steps.value)

        val lease = assertNotNull(fixture.steps.claimCommit(review)).lease
        // What the screen does as it closes mid-commit.
        fixture.steps.close()
        runCurrent()
        val backup = fixture.opened.single()
        assertFalse(backup.closed)
        assertNull(fixture.steps.claimCommit(review))

        lease.release()
        runCurrent()
        assertTrue(backup.closed)
    }

    @Test
    fun `an error that returns to the snapshots keeps the backup open`() = runTest {
        val fixture = ImportFlowTestSupport(backgroundScope)
        val prompt = fixture.backupPrompt()
        fixture.steps.set(prompt)
        fixture.sources.confirmPassword(prompt)
        runCurrent()
        val snapshots = assertIs<Step.Snapshots>(fixture.steps.value)
        fixture.sources.importSnapshot(snapshots)
        runCurrent()
        fixture.requests.single().complete(fixture.unreadable)
        runCurrent()
        val error = assertIs<Step.Error>(fixture.steps.value)
        assertEquals(Retry.Snapshots(snapshots), error.retry)
        runCurrent()
        val backup = fixture.opened.single()
        assertFalse(backup.closed)

        assertTrue(fixture.steps.move(error, snapshots))
        runCurrent()
        assertFalse(backup.closed)

        fixture.sources.cancel()
        runCurrent()
        assertTrue(backup.closed)
    }
}
