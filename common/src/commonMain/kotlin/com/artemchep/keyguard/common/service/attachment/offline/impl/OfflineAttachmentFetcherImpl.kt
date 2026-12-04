package com.artemchep.keyguard.common.service.attachment.offline.impl

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.DownloadAttachmentRequest
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineRepository
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentFetcher
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentFileStore
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentNetworkGate
import com.artemchep.keyguard.common.service.attachment.offline.findOfflineAttachment
import com.artemchep.keyguard.common.service.attachment.offline.hasCurrentCopy
import com.artemchep.keyguard.common.service.attachment.offline.offlineAttachmentFingerprint
import com.artemchep.keyguard.common.service.download.DownloadAttachmentSourceLoader
import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import com.artemchep.keyguard.common.service.download.DownloadProgress
import com.artemchep.keyguard.common.service.download.awaitCompleteResult
import com.artemchep.keyguard.common.service.download.isStepFrom
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.logging.postFailure
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.usecase.DownloadAttachmentMetadata
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenCipherRepository
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.time.Clock

class OfflineAttachmentFetcherImpl internal constructor(
    /** The vault session's scope: locking the vault cancels the fetches. */
    private val scope: CoroutineScope,
    private val repository: AttachmentOfflineRepository,
    private val cipherRepository: BitwardenCipherRepository,
    /**
     * Resolves the attachment at its real source. Never the offline-first
     * decorator: a fetch must not read back the copy it replaces.
     */
    private val downloadAttachmentMetadata: DownloadAttachmentMetadata,
    private val sourceLoader: DownloadAttachmentSourceLoader,
    private val fileStore: OfflineAttachmentFileStore,
    private val base64Service: Base64Service,
    /** Holds the copies of the setting that keeps every attachment offline. */
    private val networkGate: OfflineAttachmentNetworkGate,
    private val logRepository: LogRepository,
) : OfflineAttachmentFetcher {
    companion object {
        private const val TAG = "OfflineAttachmentFetcher"

        private const val MAX_CONCURRENT_FETCHES = 2

        /**
         * The copies a fetch makes at most while the attachment keeps
         * changing under it. The next reconcile catches up with the rest.
         */
        private const val MAX_FETCH_ROUNDS = 3
    }

    private val mutableProgress =
        MutableStateFlow(emptyMap<AttachmentOfflineEntity.Tag, DownloadProgress.Loading>())

    override val progress: StateFlow<Map<AttachmentOfflineEntity.Tag, DownloadProgress.Loading>> =
        mutableProgress.asStateFlow()

    private val semaphore = Semaphore(MAX_CONCURRENT_FETCHES)

    private val jobsLock = SynchronizedObject()

    /** The latest fetch of each attachment, one live fetch at a time. */
    private val jobsByTag = mutableMapOf<AttachmentOfflineEntity.Tag, Job>()

    override fun launch(
        tag: AttachmentOfflineEntity.Tag,
    ): Job {
        val (job, isRunning) = synchronized(jobsLock) {
            val previous = jobsByTag[tag]
            // A fetch that is being cancelled does not count, so pinning
            // again right after unpinning starts a new one.
            if (previous != null && !previous.isCancelled && !previous.isCompleted) {
                return@synchronized previous to true
            }
            val job = scope.launch(start = CoroutineStart.LAZY) {
                // The new fetch starts once the cancelled one has stopped, so
                // the fetches of an attachment never overlap. Waiting is not
                // cancellable: a job ends only after the ones before it.
                if (previous != null) {
                    withContext(NonCancellable) { previous.join() }
                }
                runCatchingUnlessCancelled { fetch(tag) }
                    .onFailure { e ->
                        logRepository.postFailure(
                            tag = TAG,
                            message = "Failed to fetch an offline attachment",
                            failure = e,
                        )
                    }
            }
            jobsByTag[tag] = job
            job to false
        }
        if (isRunning) {
            return job
        }
        job.invokeOnCompletion {
            synchronized(jobsLock) {
                if (jobsByTag[tag] === job) {
                    jobsByTag.remove(tag)
                }
            }
        }
        job.start()
        return job
    }

    override suspend fun cancel(
        tag: AttachmentOfflineEntity.Tag,
    ) {
        val job = synchronized(jobsLock) { jobsByTag[tag] }
            ?: return
        job.cancelAndJoin()
    }

    private suspend fun fetch(
        tag: AttachmentOfflineEntity.Tag,
    ) {
        semaphore.withPermit {
            // The attachment may change while its copy is made, and a
            // reconcile that asks for the new copy gets this fetch back:
            // the fetch goes on while the copy it made is out of date.
            // A failed check fails the fetch, not the pin.
            var pin = repository.getByTag(tag).bind()
            var round = 0
            while (pin != null && round < MAX_FETCH_ROUNDS) {
                // The network may change while the fetch waits for its turn
                // or downloads. A pin of the setting ends here while the gate
                // is closed, with no error: the reconciler starts it again.
                if (pin.keptBy.followsNetworkGate && !networkGate.allowsRuleFetches.first()) {
                    break
                }
                round += 1
                val current = pin
                pin = runCatchingUnlessCancelled { fetchCopy(current) }
                    .onFailure { e -> recordFailure(current, e) }
                    .map { outdatedPinOrNull(current) }
                    .getOrNull()
            }
        }
    }

    private suspend fun fetchCopy(
        pin: AttachmentOfflineEntity,
    ) {
        val cipher = cipherRepository.getById(pin.localCipherId).bind()
            // An item deleted on this device has nothing to fetch either.
            ?.takeUnless { it.service.deleted }
        // An attachment that is gone has nothing to fetch,
        // the reconciler removes its pin.
        val attachment = cipher?.findOfflineAttachment(pin.attachmentId)
            ?: return
        if (fileStore.hasCurrentCopy(pin, attachment)) {
            return
        }
        // The attachment as it is now. If it changes during
        // the fetch, the fetch makes another copy.
        val fingerprint = offlineAttachmentFingerprint(attachment)

        val tag = pin.tag
        mutableProgress.update { state -> state + (tag to DownloadProgress.Loading()) }
        try {
            val request = DownloadAttachmentRequest.ByLocalCipherAttachment(
                localCipherId = cipher.cipherId,
                remoteCipherId = cipher.service.remote?.id,
                attachmentId = attachment.id,
            )
            val copy = if (pin.keptBy.followsNetworkGate) {
                downloadUntilNetworkStop(pin, request, fingerprint)
            } else {
                download(pin, request, fingerprint)
            }
            // The file exists now: committing it must not be cut
            // short, or it would belong to no one.
            if (copy != null) {
                withContext(NonCancellable) {
                    commit(pin, copy)
                }
            }
        } finally {
            mutableProgress.update { state -> state - tag }
        }
    }

    /**
     * Returns the pin, as it is now, if its copy is not of the attachment
     * as it is now. Returns `null` if the pin is gone or is another one,
     * which has a fetch of its own, or if the attachment is gone.
     */
    private suspend fun outdatedPinOrNull(
        pin: AttachmentOfflineEntity,
    ): AttachmentOfflineEntity? {
        val latest = repository.getByTag(pin.tag).bind()
            ?.takeIf { it.pinId == pin.pinId }
            ?: return null
        val attachment = cipherRepository.getById(pin.localCipherId).bind()
            ?.findOfflineAttachment(pin.attachmentId)
        val isOutdated = attachment != null &&
            !fileStore.hasCurrentCopy(latest, attachment)
        return latest.takeIf { isOutdated }
    }

    /**
     * Downloads as [download] does, but stops once the network gate closes
     * while the [pin] is still the same pin of the setting. Returns `null`
     * if it stopped: the stop is no failure, and leaves no file.
     */
    private suspend fun downloadUntilNetworkStop(
        pin: AttachmentOfflineEntity,
        request: DownloadAttachmentRequest,
        fingerprint: String,
    ): AttachmentOfflineEntity.Copy? = coroutineScope {
        val downloading = async { download(pin, request, fingerprint) }
        val stopping = async { awaitNetworkStop(pin) }
        // A download that is done wins: its copy is committed.
        select {
            downloading.onAwait { copy ->
                stopping.cancel()
                copy
            }
            stopping.onAwait {
                downloading.cancel()
                null
            }
        }
    }

    /**
     * Returns once the network gate closes while the [pin] is still the
     * same pin of the setting. A pin made by hand since downloads on any
     * network.
     */
    private suspend fun awaitNetworkStop(
        pin: AttachmentOfflineEntity,
    ) {
        networkGate.allowsRuleFetches.first { allowed ->
            if (allowed) {
                return@first false
            }
            // A pin that fails to read goes on downloading.
            val latest = runCatchingUnlessCancelled { repository.getByTag(pin.tag).bind() }
                .getOrNull()
            latest != null &&
                latest.pinId == pin.pinId &&
                latest.keptBy.followsNetworkGate
        }
    }

    /**
     * Writes a new copy under a new key and returns it, not committed yet.
     */
    private suspend fun download(
        pin: AttachmentOfflineEntity,
        request: DownloadAttachmentRequest,
        fingerprint: String,
    ): AttachmentOfflineEntity.Copy = withContext(Dispatchers.IO) {
        val metadata = downloadAttachmentMetadata(request).bind()
        // The loader verifies the content (the Bitwarden MAC, the KeePass
        // hash) and writes it straight into the sealed file under a new
        // key, which publishes nothing unless all of it is written.
        fileStore.newCopy(pin.accountId).use { copy ->
            var published: DownloadProgress.Loading? = null
            sourceLoader.fileLoader(metadata, copy.writer)
                .onEach { progress ->
                    if (progress is DownloadProgress.Loading && progress.isStepFrom(published)) {
                        published = progress
                        mutableProgress.update { state -> state + (pin.tag to progress) }
                    }
                }
                .awaitCompleteResult()
                .onLeft { throw it }
            val plainSize = checkNotNull(copy.writer.plainSize) {
                "The loader completed without writing the copy."
            }
            AttachmentOfflineEntity.Copy(
                fileId = copy.fileId,
                keyBase64 = base64Service.encodeToString(copy.key),
                fingerprint = fingerprint,
                plainSize = plainSize,
                cachedAt = Clock.System.now(),
            )
        }
    }

    private suspend fun commit(
        pin: AttachmentOfflineEntity,
        copy: AttachmentOfflineEntity.Copy,
    ) {
        val result = runCatchingNonFatal {
            repository.updateCopy(pin.tag, pin.pinId, copy).bind()
        }
        val previous = result.getOrNull()
        if (previous == null) {
            // Unpinned during the fetch, pinned again, or the
            // commit failed: the new file belongs to no one.
            deleteQuietly(pin.accountId, copy.fileId)
        } else {
            val previousFileId = previous.offlineCopy?.fileId
            if (previousFileId != null && previousFileId != copy.fileId) {
                deleteQuietly(previous.accountId, previousFileId)
            }
        }
        result.getOrThrow()
    }

    private suspend fun deleteQuietly(
        accountId: String,
        fileId: String,
    ) {
        // A file left behind is removed by the next sweep.
        runCatchingNonFatal { fileStore.delete(accountId, fileId) }
            .onFailure { e ->
                logRepository.postFailure(
                    tag = TAG,
                    message = "Failed to delete an offline attachment copy",
                    failure = e,
                )
            }
    }

    private suspend fun recordFailure(
        pin: AttachmentOfflineEntity,
        failure: Throwable,
    ) {
        val error = DownloadInfoEntity.Error.of(
            failure = failure,
            attempt = pin.error?.attempt ?: 0,
        )
        runCatchingNonFatal { repository.updateError(pin.tag, pin.pinId, error).bind() }
            .onFailure(failure::addSuppressed)
        logRepository.postFailure(
            tag = TAG,
            message = "Failed to save an attachment offline",
            failure = failure,
        )
    }
}
