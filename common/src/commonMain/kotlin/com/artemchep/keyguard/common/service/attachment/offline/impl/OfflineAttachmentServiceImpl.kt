package com.artemchep.keyguard.common.service.attachment.offline.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineRepository
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentFetcher
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentFileStore
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentService
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentStatus
import com.artemchep.keyguard.common.service.attachment.offline.findOfflineAttachment
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.download.DownloadProgress
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenCipherRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock

class OfflineAttachmentServiceImpl(
    /** The vault session's scope, which shares the pins between the statuses. */
    scope: CoroutineScope,
    private val repository: AttachmentOfflineRepository,
    private val cipherRepository: BitwardenCipherRepository,
    private val fileStore: OfflineAttachmentFileStore,
    private val fetcher: OfflineAttachmentFetcher,
    private val cryptoGenerator: CryptoGenerator,
) : OfflineAttachmentService {
    /**
     * The pins by attachment. Every status reads this one query, a status
     * per attachment row would query the whole table on each change.
     */
    private val pinsByTag = repository.getAllFlow()
        .map { pins -> pins.associateBy { it.tag } }
        // Drops the pins when no one listens, so a new
        // listener never starts with an old state.
        .shareIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0L), replay = 1)

    /**
     * Pins, unpins and retries go one at a time. An unpin stops the fetch
     * of the old pin before a pin that follows launches its own, or the new
     * pin would get the old fetch back and lose it to the unpin.
     *
     * Nothing waits for it under the lock: the fetches and the
     * reconciler, which unpins, never take it.
     */
    private val mutex = Mutex()

    override fun pin(
        tag: AttachmentOfflineEntity.Tag,
    ): IO<Unit> = ioEffect {
        mutex.withLock {
            val cipher = cipherRepository.getById(tag.localCipherId).bind()
            requireNotNull(cipher) {
                "The item of the attachment does not exist."
            }
            requireNotNull(cipher.findOfflineAttachment(tag.attachmentId)) {
                "Only a synced attachment can be available offline."
            }
            // Pinning twice keeps the first pin, with its id.
            repository.insertIfAbsent(
                AttachmentOfflineEntity(
                    localCipherId = tag.localCipherId,
                    attachmentId = tag.attachmentId,
                    accountId = cipher.accountId,
                    pinId = cryptoGenerator.uuid(),
                    createdAt = Clock.System.now(),
                ),
            ).bind()
            fetcher.launch(tag)
        }
    }

    override fun unpin(
        tag: AttachmentOfflineEntity.Tag,
    ): IO<Unit> = ioEffect {
        mutex.withLock {
            // Remove the pin first: a fetch that commits from now on finds
            // no pin and deletes the file it wrote.
            val pin = repository.removeByTag(tag).bind()
            fetcher.cancel(tag)
            val copy = pin?.offlineCopy
                ?: return@ioEffect
            fileStore.delete(pin.accountId, copy.fileId)
        }
    }

    override fun retry(
        tag: AttachmentOfflineEntity.Tag,
    ): IO<Unit> = ioEffect {
        mutex.withLock {
            val pin = repository.getByTag(tag).bind()
                ?: return@ioEffect
            repository.updateError(tag, pin.pinId, null).bind()
            fetcher.launch(tag)
        }
    }

    override fun status(
        tag: AttachmentOfflineEntity.Tag,
    ): Flow<OfflineAttachmentStatus> = combine(
        pinsByTag
            .map { pins -> pins[tag] },
        fetcher.progress
            .map { progress -> progress[tag] },
    ) { pin, progress ->
        pin.toStatus(progress)
    }.distinctUntilChanged()
}

private fun AttachmentOfflineEntity?.toStatus(
    progress: DownloadProgress.Loading?,
): OfflineAttachmentStatus {
    val error = this?.error
    val copy = this?.offlineCopy
    return when {
        this == null -> OfflineAttachmentStatus.None
        progress != null -> OfflineAttachmentStatus.Saving(
            downloaded = progress.downloaded,
            total = progress.total,
        )

        error != null -> OfflineAttachmentStatus.Failed

        copy != null -> OfflineAttachmentStatus.Available

        // Pinned, and the fetch waits for its turn.
        else -> OfflineAttachmentStatus.Saving()
    }
}
