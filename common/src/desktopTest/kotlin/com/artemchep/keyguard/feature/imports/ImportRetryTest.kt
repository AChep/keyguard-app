package com.artemchep.keyguard.feature.imports

import com.artemchep.keyguard.common.service.backup.BackupStoreConfig
import com.artemchep.keyguard.common.service.imports.ImportFormat
import com.artemchep.keyguard.common.service.imports.ImportFormatId
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.platform.leParseUri
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** What the retry of a failed import runs. A desktop test, as an Android [LeContext] needs a context. */
class ImportRetryTest {
    private val format = ImportFormat(
        id = ImportFormatId.Firefox,
        title = "Firefox",
        extensions = listOf("csv"),
    )

    private val store = BackupStoreConfig.Local("/tmp/backup")

    private val snapshots = Step.Snapshots(
        source = ImportSourceRef.Backup(store),
        snapshots = listOf(
            Step.Snapshots.Snapshot(
                id = "new",
                createdAt = "Today",
                itemCount = 3,
                attachmentCount = 1,
            ),
        ),
        selectedId = "new",
    )

    @Test
    fun `a file error offers to pick another file`() {
        val file = FilePickerResult(leParseUri("file:///tmp/export.csv"), "export.csv", null)
        assertEquals(
            listOf<Pair<String, Any?>>("file" to format),
            callsOf(Retry.Pick(ImportSourceRef.File(format = format, file = file))),
        )
    }

    @Test
    fun `a retry repeats the step that failed`() {
        val calls = listOf(
            Retry.Transfer,
            Retry.Pick(ImportSourceRef.Backup(store)),
            Retry.ConfiguredBackup,
            Retry.Snapshots(snapshots),
        ).flatMap(::callsOf)
        assertEquals(
            listOf(
                "transfer" to null,
                "backup" to store,
                "configured backup" to null,
                "snapshots" to snapshots,
            ),
            calls,
        )
    }

    /** The actions that the [retry] of an error runs, each with what it was given. */
    private fun callsOf(retry: Retry): List<Pair<String, Any?>> {
        val calls = mutableListOf<Pair<String, Any?>>()
        val stage = Step.Error(
            message = "Failed",
            retry = retry,
        ).toTestStage(
            actions = importStageActions(
                onImport = { calls += "transfer" to null },
                onPickFile = { calls += "file" to it },
                onPickBackup = { calls += "backup" to it },
                onOpenConfiguredBackup = { calls += "configured backup" to null },
                onShowSnapshots = { calls += "snapshots" to it },
            ),
        )
        val error = assertIs<ImportState.Stage.Error>(stage)
        assertNotNull(error.onRetry).invoke(LeContext())
        return calls
    }
}
