package com.artemchep.keyguard.common.service.attachment.offline.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineRepository
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentFetcher
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentFileStore
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentReconciler
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentService
import com.artemchep.keyguard.common.service.attachment.offline.findOfflineAttachment
import com.artemchep.keyguard.common.service.attachment.offline.hasCurrentCopy
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.logging.postFailure
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenCipherRepository
import com.artemchep.keyguard.provider.bitwarden.repository.ServiceTokenRepository
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class OfflineAttachmentReconcilerImpl(
    private val repository: AttachmentOfflineRepository,
    private val cipherRepository: BitwardenCipherRepository,
    private val tokenRepository: ServiceTokenRepository,
    private val fileStore: OfflineAttachmentFileStore,
    private val fetcher: OfflineAttachmentFetcher,
    private val service: OfflineAttachmentService,
    private val logRepository: LogRepository,
) : OfflineAttachmentReconciler {
    companion object {
        private const val TAG = "OfflineAttachmentReconciler"
    }

    private val mutex = Mutex()

    private val reconciledOnStart = atomic(false)

    override fun launch(
        scope: CoroutineScope,
    ): Job = scope.launch {
        if (reconciledOnStart.value) {
            return@launch
        }
        reconcile().bind()
        reconciledOnStart.value = true
    }

    override fun reconcile(
        accountId: String?,
        resetAttempts: Boolean,
    ): IO<Unit> = ioEffect {
        mutex.withLock {
            runCatchingUnlessCancelled { reconcileNow(accountId, resetAttempts) }
                .onFailure { e -> logFailure("Failed to reconcile offline attachments", e) }
        }
    }

    override fun purge(
        accountId: String,
    ): IO<Unit> = ioEffect {
        runCatchingUnlessCancelled { fileStore.purge(accountId) }
            .onFailure { e -> logFailure("Failed to delete the offline attachments of an account", e) }
    }

    private suspend fun reconcileNow(
        accountId: String?,
        resetAttempts: Boolean,
    ) {
        // A full run lists the directories before the vault is read: a directory
        // is purged only if its account was already gone when the vault was read.
        val directoryAccountIds = accountId?.let { setOf(it) }
            ?: fileStore.accountIds()
        val pins = (accountId?.let(repository::getByAccountId) ?: repository.getAll())
            .bind()
            .filter { pin ->
                runCatchingUnlessCancelled { reconcilePin(pin, resetAttempts) }
                    .onFailure { e -> logFailure("Failed to reconcile an offline attachment", e) }
                    .getOrDefault(true)
            }
        directoryAccountIds.forEach { directoryAccountId ->
            runCatchingUnlessCancelled {
                // Read the table itself: the shared flow of accounts may replay an
                // old list, and purging the copies of a new account is not undone.
                val isAccountKnown = tokenRepository.getById(AccountId(directoryAccountId)).bind() != null
                if (isAccountKnown) {
                    val referencedFileIds = pins
                        .filter { it.accountId == directoryAccountId }
                        .mapNotNullTo(mutableSetOf()) { it.offlineCopy?.fileId }
                    fileStore.sweep(directoryAccountId, referencedFileIds)
                } else if (accountId == null) {
                    // The account is gone, or the vault was created anew
                    // and the keys of these copies went with it.
                    fileStore.purge(directoryAccountId)
                }
            }.onFailure { e -> logFailure("Failed to clean up offline attachments", e) }
        }
    }

    /**
     * Returns `true` if the pin stays.
     */
    private suspend fun reconcilePin(
        pin: AttachmentOfflineEntity,
        resetAttempts: Boolean,
    ): Boolean {
        val attachment = cipherRepository.getById(pin.localCipherId).bind()
            // An item in the trash keeps its copies, only
            // the permanent deletion removes them.
            ?.takeUnless { it.service.deleted }
            ?.findOfflineAttachment(pin.attachmentId)
        if (attachment == null) {
            service.unpin(pin.tag).bind()
            return false
        }
        if (!fileStore.hasCurrentCopy(pin, attachment)) {
            fetchIfRetryable(pin, resetAttempts)
        }
        return true
    }

    private suspend fun fetchIfRetryable(
        pin: AttachmentOfflineEntity,
        resetAttempts: Boolean,
    ) {
        val error = pin.error
        if (error != null && resetAttempts) {
            // A sync starts the count of attempts anew.
            repository.updateError(pin.tag, pin.pinId, null).bind()
        }
        if (error == null || resetAttempts || error.canRetry()) {
            fetcher.launch(pin.tag)
        }
    }

    private fun logFailure(
        message: String,
        failure: Throwable,
    ) = logRepository.postFailure(
        tag = TAG,
        message = message,
        failure = failure,
    )
}
