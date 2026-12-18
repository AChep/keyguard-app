package com.artemchep.keyguard.feature.home.settings.backups

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.service.backup.BackupConfig
import com.artemchep.keyguard.common.service.backup.BackupDestinationReview
import com.artemchep.keyguard.common.service.backup.BackupEnrollment
import com.artemchep.keyguard.common.service.backup.BackupSetupDraft
import com.artemchep.keyguard.common.service.backup.BackupStoreConfig
import com.artemchep.keyguard.common.service.backup.BackupStoreKind
import com.artemchep.keyguard.common.service.backup.backupSetupErrorMessage
import com.artemchep.keyguard.common.service.backup.supportsEnrollment
import com.artemchep.keyguard.common.service.backup.verifyAndSaveBackupSetup
import com.artemchep.keyguard.util.s3.isValidS3AccessKeyId
import com.artemchep.keyguard.util.s3.isValidS3BucketName
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val defaultEnrollmentStore = BackupStoreConfig.WebDav()
private val enrollmentStoreKinds = listOf(defaultEnrollmentStore.kind, BackupStoreKind.S3)
private val installedStoreKinds = listOf(BackupStoreKind.Local) + enrollmentStoreKinds

internal enum class BackupSetupStep {
    Destination,
    Protection,
    Contents,
    Review,
}

internal data class BackupSetupData(
    val config: BackupConfig,
    val step: BackupSetupStep = BackupSetupStep.Destination,
    val confirmationPassword: String = "",
    val hasEdits: Boolean = false,
    val confirmingDiscard: Boolean = false,
    val isSaving: Boolean = false,
    val error: String? = null,
    val portable: Boolean = false,
    val isGoogleDriveAvailable: Boolean = false,
    val review: BackupDestinationReview? = null,
) {
    val isEditable: Boolean
        get() = !isSaving && !confirmingDiscard

    val passwordMatches: Boolean
        get() = config.password == null || config.password.value == confirmationPassword

    val showPasswordMismatch: Boolean
        get() = confirmationPassword.isNotEmpty() && !passwordMatches

    val storeKinds: List<BackupStoreKind>
        get() = when {
            portable -> enrollmentStoreKinds
            // Keep a saved Drive location visible in an installed build without Drive.
            isGoogleDriveAvailable || config.store is BackupStoreConfig.GoogleDrive -> BackupStoreKind.entries
            else -> installedStoreKinds
        }

    val destinationValid: Boolean
        get() = config.store.kind in storeKinds && when (val store = config.store) {
            is BackupStoreConfig.Local, is BackupStoreConfig.GoogleDrive -> store.isConfigured
            is BackupStoreConfig.WebDav -> store.supportsEnrollment
            is BackupStoreConfig.S3 -> store.isValidForSetup()
        }

    val canContinue: Boolean
        get() = isEditable && when (step) {
            BackupSetupStep.Destination -> destinationValid
            BackupSetupStep.Protection -> passwordMatches
            BackupSetupStep.Contents -> true
            BackupSetupStep.Review -> destinationValid && passwordMatches
        }
}

private fun BackupStoreConfig.S3.isValidForSetup(): Boolean {
    // The form uses a blank endpoint for Amazon S3. Stored configurations use null.
    val destination = if (endpoint != null && endpoint.isBlank()) copy(endpoint = null) else this
    return destination.supportsEnrollment &&
        isValidS3BucketName(bucket.orEmpty().trim(), pathStyle) &&
        isValidS3AccessKeyId(accessKeyId.orEmpty().trim())
}

/** A memory-only editor. The owner confines actions to the UI dispatcher. */
internal class AutomaticBackupsSetupEditor(
    initial: BackupConfig,
    private val scope: CoroutineScope,
    private val verify: suspend (BackupConfig) -> Unit,
    private val save: suspend (BackupConfig) -> Unit,
    private val onClose: () -> Unit,
    private val workerDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val enrollment: BackupEnrollment? = null,
    isGoogleDriveAvailable: Boolean = false,
) {
    private val saved = if (enrollment != null && !initial.isEnrolled) {
        BackupConfig(store = defaultEnrollmentStore)
    } else {
        initial
    }
    private val draft = BackupSetupDraft(saved)
    private val sink = MutableStateFlow(
        BackupSetupData(
            config = saved,
            portable = enrollment != null,
            isGoogleDriveAvailable = isGoogleDriveAvailable,
        ),
    )
    val state = sink.asStateFlow()
    private var closed = false
    private var destinationRevision = 0L

    private val active: Boolean get() = !closed && scope.isActive
    private val editable: Boolean get() = active && sink.value.isEditable

    private fun edit(block: BackupSetupDraft.() -> Unit) {
        if (!editable) return
        draft.block()
        if (draft.config == sink.value.config) return
        sink.value = sink.value.copy(config = draft.config, hasEdits = true, error = null, review = null)
    }

    fun selectStore(kind: BackupStoreKind) {
        if (!editable || kind !in sink.value.storeKinds) return
        destinationRevision += 1
        edit { setStoreKind(kind) }
    }

    /** Each picker request belongs to one destination selection and one live editor. */
    fun destinationReceiver(): (BackupStoreConfig?) -> Unit {
        val revision = ++destinationRevision
        val kind = draft.config.store.kind
        return receive@ { store ->
            if (!editable || revision != destinationRevision) return@receive
            destinationRevision += 1
            if (store != null && store.kind == kind) {
                edit { setStore(store) }
            }
        }
    }

    fun setPassword(value: String) = edit { setPassword(value) }

    fun setConfirmationPassword(value: String) {
        if (!editable || sink.value.confirmationPassword == value) return
        sink.value = sink.value.copy(confirmationPassword = value, hasEdits = true, error = null)
    }

    fun setIncludeAttachments(value: Boolean) = edit { setIncludeAttachments(value) }

    fun setRetention(value: Int) = edit { setRetention(value) }

    fun back() {
        if (!editable) return
        val current = sink.value
        if (current.step != BackupSetupStep.Destination) {
            sink.value = current.copy(step = BackupSetupStep.entries[current.step.ordinal - 1], review = null)
        } else if (current.hasEdits) {
            sink.value = current.copy(confirmingDiscard = true)
        } else {
            close()
        }
    }

    fun confirmDiscard(confirmed: Boolean) {
        if (!active || !sink.value.confirmingDiscard) return
        if (confirmed) {
            close()
        } else {
            sink.value = sink.value.copy(confirmingDiscard = false)
        }
    }

    fun next() {
        if (!editable || !sink.value.canContinue) return
        val current = sink.value
        if (current.step != BackupSetupStep.Review) {
            sink.value = current.copy(step = BackupSetupStep.entries[current.step.ordinal + 1])
            return
        }
        val candidate = draft.candidate
        suspend fun verified(input: BackupConfig): BackupConfig {
            if (enrollment != null) return enrollment.confirm(input, requireNotNull(current.review))
            verify(input)
            return input
        }

        sink.value = current.copy(isSaving = true, error = null)
        scope.launch {
            try {
                runCatchingNonFatal {
                    if (enrollment != null && current.review == null) {
                        val review = withContext(workerDispatcher) { enrollment.inspect(candidate) }
                        if (active) sink.value = sink.value.copy(review = review)
                        return@runCatchingNonFatal
                    }
                    val committed = verifyAndSaveBackupSetup(
                        config = candidate,
                        verify = ::verified,
                        save = save,
                        isCurrent = { active },
                        dispatcher = workerDispatcher,
                    )
                    if (committed) close()
                }.onFailure { e ->
                    if (active) {
                        val message = e.backupSetupErrorMessage(hideDetails = enrollment != null)
                        sink.value = sink.value.copy(error = message, review = null)
                    }
                }
            } finally {
                if (active) sink.value = sink.value.copy(isSaving = false)
            }
        }
    }

    private fun close() {
        closed = true
        onClose()
    }
}
