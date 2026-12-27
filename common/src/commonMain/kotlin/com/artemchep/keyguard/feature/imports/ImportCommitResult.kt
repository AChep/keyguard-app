package com.artemchep.keyguard.feature.imports

import com.artemchep.keyguard.common.exception.NativeFileTooLargeException
import com.artemchep.keyguard.common.exception.NativeFileUnreadableException
import com.artemchep.keyguard.common.exception.NativeSaveException
import com.artemchep.keyguard.common.exception.NativeSaveRefusedException
import com.artemchep.keyguard.common.exception.PremiumException
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.imports.impl.ImportTooLargeException
import com.artemchep.keyguard.common.usecase.CommitImportPlanResult
import com.artemchep.keyguard.common.usecase.ImportCommitStage
import com.artemchep.keyguard.feature.loading.LoadingTask
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource

internal fun RememberStateFlowScope.executeImportCommit(
    steps: ImportSteps,
    claim: ImportCommitClaim,
    executor: LoadingTask,
    commit: suspend (ImportCommitProgress) -> CommitImportPlanResult,
) {
    val (review, lease) = claim
    val io = ioEffect {
        val progress = ImportCommitProgress()
        val step = try {
            runCatchingUnlessCancelled {
                val result = commit(progress)
                Step.Done(result.itemCount, result.folderCount, result.skipped)
            }.getOrElse { e ->
                val failedItem = progress.failedItemIndex?.let(review::failedItem)
                Step.Error(
                    message = translate(e.commitErrorTitle(progress.stage, hasItem = failedItem != null)),
                    retry = null,
                    failedItem = failedItem,
                )
            }
        } catch (e: CancellationException) {
            // The task itself stopped. Its source is spent and it may already
            // have committed, so never offer the same review for retry.
            steps.move(review, Step.Start)
            throw e
        }
        steps.move(review, step)
        if (!screenScope.isActive) showClosedScreenCommitResult(step)
    }
    executor.execute(io, onCompletion = {
        lease.release()
        // A refusal or cancellation before launch skips the body entirely.
        // A closed screen has already given up its claim.
        if (steps.value === review) {
            screenScope.launch {
                val error = Step.Error(message = translate(Res.string.import_error_start), retry = null)
                steps.move(review, error)
            }
        }
    })
}

// Exception messages can contain fields, file paths or entire records. Only
// show a known safe reason, otherwise describe where the import stopped.
internal fun Throwable.commitErrorTitle(
    stage: ImportCommitStage? = null,
    hasItem: Boolean = false,
): TextHolder = when (this) {
    is NativeFileTooLargeException -> title
    is NativeSaveException -> title
    else -> TextHolder.Res(commitErrorRes(stage, hasItem))
}

internal fun Throwable.commitErrorRes(
    stage: ImportCommitStage? = null,
    hasItem: Boolean = false,
): StringResource = when (this) {
    is NativeSaveRefusedException -> title.data
    is NativeFileUnreadableException -> Res.string.import_error_attachment_unreadable
    is PremiumException -> Res.string.import_error_premium
    is ImportTooLargeException -> Res.string.import_error_attachment_too_large
    else -> when (stage) {
        ImportCommitStage.Destination -> Res.string.import_error_destination
        ImportCommitStage.Attachments -> Res.string.import_error_attachment_unreadable
        ImportCommitStage.Prepare -> if (hasItem) {
            Res.string.import_error_prepare_item
        } else {
            Res.string.import_error_prepare
        }
        ImportCommitStage.Folders -> Res.string.import_error_folders
        ImportCommitStage.Save, null -> Res.string.import_error_save_unconfirmed
    }
}

/**
 * Tells the result of a commit whose screen closed before it finished, as the
 * step that would have shown it is gone with the screen.
 */
internal suspend fun RememberStateFlowScope.showClosedScreenCommitResult(
    step: Step,
) {
    val message = when (step) {
        is Step.Done -> ToastMessage(
            type = ToastMessage.Type.SUCCESS,
            title = translate(Res.string.import_success_title),
            text = listOfNotNull(
                translate(
                    Res.plurals.import_success_text,
                    step.itemCount,
                    step.itemCount,
                ),
                step.skipped?.let { skipped ->
                    val line = skippedCountLine(skipped)
                    translate(line.res, line.count, line.count)
                },
            ).joinToString(separator = "\n"),
        )

        // The item title belongs only on the unlocked import screen.
        is Step.Error -> ToastMessage(
            type = ToastMessage.Type.ERROR,
            title = step.message,
        )

        else -> return
    }
    message(message)
}
