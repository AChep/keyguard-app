package com.artemchep.keyguard.common.service.attachment.offline.impl

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.DownloadAttachmentRequest
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentFetch
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineRepository
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentFetcher
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentFileStore
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentNetworkGate
import com.artemchep.keyguard.common.service.attachment.offline.deleteQuietly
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
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenCipherRepository
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeAttachmentStore
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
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
    private val native: NativeAttachmentStore,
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

    private suspend fun fetch(tag: AttachmentOfflineEntity.Tag) {
        semaphore.withPermit {
            var pin = repository.getByTag(tag).bind() ?: return@withPermit
            // A concurrent request joins this job. Recheck the latest pin and attachment
            // after each attempt, including promotion from an automatic to a manual pin.
            repeat(MAX_FETCH_ROUNDS) {
                val attempt = runCatchingUnlessCancelled { fetchCopy(pin) }
                val latest = repository.getByTag(tag).bind()
                    ?.takeIf { it.pinId == pin.pinId } ?: return@withPermit
                if (latest.keptBy == pin.keptBy) {
                    attempt.onFailure { recordFailure(pin, it) }
                    if (!attempt.getOrDefault(false)) return@withPermit
                }
                pin = latest
            }
        }
    }

    override suspend fun needsFetch(
        pin: AttachmentOfflineEntity,
        attachment: BitwardenCipher.Attachment.Remote,
        ruleFetchesAllowed: Boolean,
    ): Boolean = plan(pin, attachment, nativeBlobIdOf(attachment.url), ruleFetchesAllowed) != null

    /** Reconciliation supplies one network snapshot for the batch. A queued job checks again at its turn. */
    private suspend fun plan(
        pin: AttachmentOfflineEntity,
        attachment: BitwardenCipher.Attachment.Remote,
        nativeId: Id?,
        ruleFetchesAllowed: Boolean? = null,
    ): AttachmentFetch? {
        if (nativeId != null && native.checkHeld(pin, nativeId)) {
            return AttachmentFetch.LocalOnly.takeUnless { pin.nativeBlobId == nativeId }
        }
        val download = when {
            !pin.keptBy.followsNetworkGate -> AttachmentFetch.Manual
            ruleFetchesAllowed ?: networkGate.allowsRuleFetches.first() -> AttachmentFetch.Rule
            else -> null
        }
        return download?.takeUnless { nativeId == null && fileStore.hasCurrentCopy(pin, attachment) }
    }

    /** Returns whether a transfer or local retention was attempted. */
    private suspend fun fetchCopy(pin: AttachmentOfflineEntity): Boolean {
        val cipher = cipherRepository.getById(pin.localCipherId).bind()
            ?.takeUnless { it.service.deleted }
        val attachment = cipher?.findOfflineAttachment(pin.attachmentId)
        val nativeId = nativeBlobIdOf(attachment?.url)
        val fetch = attachment?.let { plan(pin, it, nativeId) } ?: return false
        val tag = pin.tag
        fun publish(progress: DownloadProgress) {
            if (progress !is DownloadProgress.Loading) return
            mutableProgress.update { state ->
                if (progress.isStepFrom(state[tag])) state + (tag to progress) else state
            }
        }
        mutableProgress.update { state -> state + (tag to DownloadProgress.Loading()) }
        try {
            if (nativeId != null) {
                val old = downloadIfAllowed(pin, fetch) {
                    native.retain(pin, attachment, nativeId, fetch) { read, size ->
                        publish(DownloadProgress.Loading(downloaded = read, total = size))
                    }
                }
                if (old != null) fileStore.deleteQuietly(pin.accountId, old, logRepository)
            } else {
                val request = DownloadAttachmentRequest.ByLocalCipherAttachment(
                    localCipherId = cipher.cipherId,
                    remoteCipherId = cipher.service.remote?.id,
                    attachmentId = attachment.id,
                )
                val copy = downloadIfAllowed(pin, fetch) {
                    download(pin, request, offlineAttachmentFingerprint(attachment), ::publish)
                }
                // Once published, the file needs an owner even if the fetch was cancelled.
                if (copy != null) withContext(NonCancellable) { commit(pin, copy) }
            }
            return true
        } finally {
            mutableProgress.update { state -> state - tag }
        }
    }

    /** Local retention and manual requests do not depend on the network setting. */
    private suspend fun <T> downloadIfAllowed(
        pin: AttachmentOfflineEntity,
        fetch: AttachmentFetch,
        download: suspend () -> T,
    ): T? = coroutineScope {
        if (fetch != AttachmentFetch.Rule) return@coroutineScope download()
        val downloading = async { download() }
        val stopping = async {
            // A pin made by hand since the download started can continue on any network.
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
        // A download that is done wins: its copy is committed.
        select<T?> {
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
     * Writes a new copy under a new key and returns it, not committed yet.
     */
    private suspend fun download(
        pin: AttachmentOfflineEntity,
        request: DownloadAttachmentRequest,
        fingerprint: String,
        publish: (DownloadProgress) -> Unit,
    ): AttachmentOfflineEntity.Copy = withContext(Dispatchers.IO) {
        val metadata = downloadAttachmentMetadata(request).bind()
        // The loader verifies the content (the Bitwarden MAC, the KeePass
        // hash) and writes it straight into the sealed file under a new
        // key, which publishes nothing unless all of it is written.
        fileStore.newCopy(pin.accountId).use { copy ->
            sourceLoader.fileLoader(metadata, copy.writer)
                .onEach { publish(it) }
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
            fileStore.deleteQuietly(pin.accountId, copy.fileId, logRepository)
        } else {
            val previousFileId = previous.offlineCopy?.fileId
            if (previousFileId != null && previousFileId != copy.fileId) {
                fileStore.deleteQuietly(previous.accountId, previousFileId, logRepository)
            }
        }
        result.getOrThrow()
    }

    private suspend fun recordFailure(
        pin: AttachmentOfflineEntity,
        failure: Throwable,
    ) {
        // Keep a readable legacy copy available even when its migration fails.
        val readable = pin.offlineCopy != null && runCatchingUnlessCancelled {
            val attachment = cipherRepository.getById(pin.localCipherId).bind()?.findOfflineAttachment(pin.attachmentId)
            attachment != null && nativeBlobIdOf(attachment.url) != null && fileStore.hasCurrentCopy(pin, attachment)
        }.onFailure(failure::addSuppressed).getOrDefault(false)
        if (readable) {
            logRepository.postFailure(TAG, "Failed to migrate an offline attachment", failure)
            return
        }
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
