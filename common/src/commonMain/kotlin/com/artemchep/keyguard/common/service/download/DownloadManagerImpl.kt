package com.artemchep.keyguard.common.service.download

import arrow.core.Either
import arrow.core.flatMap
import arrow.core.left
import arrow.core.right
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.model.DownloadAttachmentRequestData
import com.artemchep.keyguard.common.service.attachment.offline.isOfflineAttachmentUrl
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.download.scheduler.DownloadBackgroundScheduler
import com.artemchep.keyguard.common.service.download.store.DownloadFileStore
import com.artemchep.keyguard.common.service.keepass.isKeePassAttachmentUrl
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.common.util.catch
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadManagerImpl(
    private val windowCoroutineScope: WindowCoroutineScope,
    private val downloadRepository: DownloadRepository,
    private val sourceLoader: DownloadAttachmentSourceLoader,
    private val downloadFileStore: DownloadFileStore,
    private val downloadBackgroundScheduler: DownloadBackgroundScheduler,
    private val base64Service: Base64Service,
    private val cryptoGenerator: CryptoGenerator,
) : DownloadManager {
    private val downloadInfoRepositoryController = DownloadInfoRepositoryController(
        downloadRepository = downloadRepository,
        base64Service = base64Service,
        cryptoGenerator = cryptoGenerator,
    )

    private val progressById = MutableStateFlow(emptyMap<String, DownloadProgress>())

    private val progressByTag =
        MutableStateFlow(emptyMap<DownloadInfoEntity.AttachmentDownloadTag, DownloadProgress>())

    // Protect only the lock registry. Writer cleanup and file I/O hold the attachment's
    // lock, so operations for other attachments can proceed independently.
    private val operationsMutex = Mutex()

    private val operationsByTag =
        mutableMapOf<DownloadInfoEntity.AttachmentDownloadTag, AttachmentOperation>()

    private class AttachmentOperation {
        val mutex = Mutex()

        // Includes waiters: removing an entry while someone waits would allow a
        // second mutex for the same attachment to be created.
        var users = 0
    }

    private val activeScopesMutex = Mutex()

    private val activeScopesByDownloadId = mutableMapOf<String, CoroutineScope>()

    override fun statusByDownloadId2(downloadId: String): Flow<DownloadProgress> = progressById
        .map { state -> state[downloadId] }
        .distinctUntilChanged()
        .flatMapLatest { live ->
            live?.let(::flowOf)
                ?: downloadRepository
                    .getByIdFlow(downloadId)
                    .map { info -> info?.toStoredProgress() ?: DownloadProgress.None }
        }

    override fun statusByTag(
        tag: DownloadInfoEntity.AttachmentDownloadTag,
    ): Flow<DownloadProgress> = progressByTag
        .map { state -> state[tag] }
        .distinctUntilChanged()
        .flatMapLatest { live ->
            live?.let(::flowOf)
                ?: downloadRepository
                    .getByTagFlow(tag)
                    .map { info -> info?.toStoredProgress() ?: DownloadProgress.None }
        }

    override suspend fun queue(
        downloadInfo: DownloadInfoEntity,
    ): DownloadManager.QueueResult = queue(
        DownloadQueueRequest(
            tag = downloadInfo.downloadTag(),
            source = when {
                downloadInfo.url.isKeePassAttachmentUrl() -> DownloadQueueRequest.Source.KeePass(
                    url = downloadInfo.url,
                    expectedSize = null,
                )

                downloadInfo.url.isOfflineAttachmentUrl() -> DownloadQueueRequest.Source.Offline(
                    url = downloadInfo.url,
                )

                nativeBlobIdOf(downloadInfo.url) != null -> DownloadQueueRequest.Source.Native(
                    url = downloadInfo.url,
                    expectedSize = null,
                )

                else -> DownloadQueueRequest.Source.Url(
                    url = downloadInfo.url,
                    urlIsOneTime = downloadInfo.urlIsOneTime,
                )
            },
            name = downloadInfo.name,
            key = downloadInfo.encryptionKeyBase64?.let(base64Service::decode),
            attempt = downloadInfo.error?.attempt ?: 0,
        ),
    )

    override suspend fun queue(
        request: DownloadQueueRequest,
    ): DownloadManager.QueueResult = withAttachmentLock(request.tag) {
        downloadRepository.getByTag(request.tag).bind()?.let { info ->
            stopActiveDownloadScope(info.id)
        }

        val source = request.source
        val info = downloadInfoRepositoryController.getOrPutDownloadFileEntity(
            url = source.url,
            urlIsOneTime = source.urlIsOneTime,
            name = request.name,
            tag = request.tag,
            encryptionKey = request.key,
            error = null,
        )
        val flow = if (downloadFileStore.exists(info)) {
            existingFileFlow(info)
        } else {
            sourceLoader.fileLoader(
                request = request.toAttachmentRequestData(),
                writer = downloadFileStore.writer(info),
            )
        }

        val downloadScope = windowCoroutineScope + SupervisorJob()
        val loading = DownloadProgress.Loading()
        activeScopesMutex.withLock {
            activeScopesByDownloadId[info.id] = downloadScope
            progressById.update { it + (info.id to loading) }
            progressByTag.update { it + (request.tag to loading) }
        }
        // The worker may outlive the writer. Keep its terminal result even
        // if cancellation happens before collection starts or a subscriber joins.
        val progress = MutableStateFlow<DownloadProgress>(loading)
        downloadScope.launch(start = CoroutineStart.ATOMIC) {
            collectDownload(downloadScope, request, info, flow, progress)
        }
        val queueFlow = progress.transformWhile { value ->
            emit(value)
            value is DownloadProgress.Loading
        }

        if (request.scheduleBackground) {
            downloadBackgroundScheduler.enqueue(info.id)
        }

        DownloadManager.QueueResult(
            info = info,
            flow = queueFlow,
        )
    }

    override suspend fun removeByDownloadId(downloadId: String) {
        val info = downloadRepository.getById(downloadId).bind() ?: return
        withAttachmentLock(info.downloadTag()) {
            // The row may have been removed and a new ID queued while we waited.
            val current = downloadRepository.getById(downloadId).bind()
                ?: return@withAttachmentLock
            removeDownload(current)
        }
    }

    override suspend fun removeByTag(
        tag: DownloadInfoEntity.AttachmentDownloadTag,
    ) = withAttachmentLock(tag) {
        val info = downloadRepository.getByTag(tag).bind() ?: return@withAttachmentLock
        removeDownload(info)
    }

    // The caller holds the attachment lock. Completion must remain independent of
    // that lock, and joining must stay outside the registry/repository locks.
    private suspend fun removeDownload(info: DownloadInfoEntity) {
        stopActiveDownloadScope(info.id)
        downloadFileStore.delete(info)
        downloadInfoRepositoryController.removeByDownloadId(info.id)
        downloadBackgroundScheduler.cancel(info.id)
    }

    private suspend fun <T> withAttachmentLock(
        tag: DownloadInfoEntity.AttachmentDownloadTag,
        block: suspend () -> T,
    ): T {
        val operation = operationsMutex.withLock {
            operationsByTag.getOrPut(tag, ::AttachmentOperation).also { it.users++ }
        }
        try {
            return operation.mutex.withLock { block() }
        } finally {
            // A cancelled waiter or holder must release its registry reference too.
            withContext(NonCancellable) {
                operationsMutex.withLock {
                    if (--operation.users == 0) {
                        operationsByTag.remove(tag)
                    }
                }
            }
        }
    }

    private fun existingFileFlow(
        info: DownloadInfoEntity,
    ): Flow<DownloadProgress> = flow {
        emit(DownloadProgress.Loading())
        emit(DownloadProgress.Complete(downloadFileStore.uri(info).right()))
    }

    @Suppress("TooGenericExceptionCaught") // Release subscribers before propagating cancellation or fatal errors.
    private suspend fun collectDownload(
        downloadScope: CoroutineScope,
        request: DownloadQueueRequest,
        info: DownloadInfoEntity,
        flow: Flow<DownloadProgress>,
        progress: MutableStateFlow<DownloadProgress>,
    ) {
        try {
            downloadScope.ensureActive()
            trackProgress(request.attempt, info, request.tag, flow).collect { progress.value = it }
            check(progress.value !is DownloadProgress.Loading) { "Download did not complete." }
        } catch (e: Throwable) {
            if (progress.value is DownloadProgress.Loading) {
                progress.value = DownloadProgress.Complete(e.left())
            }
            e.throwIfFatalOrCancellation()
        } finally {
            withContext(NonCancellable) {
                clearActiveDownloadScope(info.id, request.tag, downloadScope)
                downloadScope.cancel()
            }
        }
    }

    private fun trackProgress(
        attempt: Int,
        info: DownloadInfoEntity,
        tag: DownloadInfoEntity.AttachmentDownloadTag,
        flow: Flow<DownloadProgress>,
    ): Flow<DownloadProgress> = flow
        .catch { error ->
            error.throwIfFatalOrCancellation()
            emit(DownloadProgress.Complete(error.left()))
        }
        .map { progress ->
            if (progress !is DownloadProgress.Complete) {
                return@map progress
            }
            val result = progress.result.flatMap { writerUri ->
                Either.catch {
                    // Pick up an attachment renamed while it was downloading.
                    val current = downloadRepository.getById(info.id).bind() ?: info
                    downloadFileStore.completedUri(current, writerUri)
                }
            }
            progress.copy(result = result)
        }
        .onEach { progress ->
            progressById.update { state -> state + (info.id to progress) }
            progressByTag.update { state -> state + (tag to progress) }
            if (progress is DownloadProgress.Complete) {
                progress.result.fold(
                    ifLeft = { e ->
                        downloadInfoRepositoryController.replaceDownloadFileEntity(
                            id = info.id,
                            error = DownloadInfoEntity.Error.of(e, attempt),
                        )
                    },
                    ifRight = {
                        downloadInfoRepositoryController.replaceDownloadFileEntity(
                            id = info.id,
                            error = null,
                        )
                    },
                )
            }
        }

    private suspend fun stopActiveDownloadScope(
        downloadId: String,
    ) {
        val scope = activeScopesMutex.withLock {
            activeScopesByDownloadId[downloadId]
        }
        scope?.coroutineContext?.get(Job)?.cancelAndJoin()
    }

    private suspend fun clearActiveDownloadScope(
        downloadId: String,
        tag: DownloadInfoEntity.AttachmentDownloadTag,
        scope: CoroutineScope,
    ): Unit = activeScopesMutex.withLock {
        if (activeScopesByDownloadId[downloadId] !== scope) {
            return@withLock
        }
        // Clear progress before another scope can register under the same ID.
        progressById.update { state -> state - downloadId }
        progressByTag.update { state -> state - tag }
        activeScopesByDownloadId.remove(downloadId)
    }

    private suspend fun DownloadInfoEntity.toStoredProgress(): DownloadProgress =
        toStoredDownloadProgress(
            uri = downloadFileStore.uri(this),
            fileExists = downloadFileStore.exists(this),
        )
}

private fun DownloadQueueRequest.toAttachmentRequestData() = DownloadAttachmentRequestData(
    localCipherId = tag.localCipherId,
    remoteCipherId = tag.remoteCipherId,
    attachmentId = tag.attachmentId,
    source = when (val source = source) {
        is DownloadQueueRequest.Source.Direct ->
            DownloadAttachmentRequestData.DirectSource(source.data)

        is DownloadQueueRequest.Source.Url ->
            DownloadAttachmentRequestData.UrlSource(
                url = source.url,
                urlIsOneTime = source.urlIsOneTime,
            )

        is DownloadQueueRequest.Source.KeePass ->
            DownloadAttachmentRequestData.KeePassSource(
                hashRef = source.url,
                expectedSize = source.expectedSize,
            )

        // The URL only names the attachment, the tag already does that.
        is DownloadQueueRequest.Source.Offline ->
            DownloadAttachmentRequestData.OfflineCopySource

        is DownloadQueueRequest.Source.Native ->
            DownloadAttachmentRequestData.NativeSource(
                blobId = checkNotNull(nativeBlobIdOf(source.url)) { "The url names no blob." }.toString(),
                expectedSize = source.expectedSize,
            )
    },
    name = name,
    encryptionKey = key,
)
