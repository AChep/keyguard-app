package com.artemchep.keyguard.common.service.attachment.offline.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineKeptBy
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineRepository
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentFetcher
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentFileStore
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentNetworkGate
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentService
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentStatus
import com.artemchep.keyguard.common.service.attachment.offline.findOfflineAttachment
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.download.DownloadProgress
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenCipherRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.time.Instant

class OfflineAttachmentServiceImpl(
    /** The vault session's scope, which shares the pins between the statuses. */
    scope: CoroutineScope,
    private val repository: AttachmentOfflineRepository,
    private val cipherRepository: BitwardenCipherRepository,
    private val fileStore: OfflineAttachmentFileStore,
    private val fetcher: OfflineAttachmentFetcher,
    private val networkGate: OfflineAttachmentNetworkGate,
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
                newPin(
                    tag = tag,
                    accountId = cipher.accountId,
                    createdAt = Clock.System.now(),
                ),
            ).bind()
            // A pin the setting made becomes one by hand, so
            // turning the setting off keeps it.
            repository.updateKeptBy(tag, AttachmentOfflineKeptBy.PINNED).bind()
            fetcher.launch(tag)
        }
    }

    override fun pinByRule(
        accountIdsByTag: Map<AttachmentOfflineEntity.Tag, String>,
    ): IO<Unit> = ioEffect {
        mutex.withLock {
            val now = Clock.System.now()
            val pins = accountIdsByTag.map { (tag, accountId) ->
                newPin(
                    tag = tag,
                    accountId = accountId,
                    createdAt = now,
                    keptBy = AttachmentOfflineKeptBy.RULE,
                )
            }
            // An attachment that is pinned keeps its pin, with its id and reason.
            repository.insertAllNew(pins).bind()
        }
    }

    private fun newPin(
        tag: AttachmentOfflineEntity.Tag,
        accountId: String,
        createdAt: Instant,
        keptBy: AttachmentOfflineKeptBy = AttachmentOfflineKeptBy.PINNED,
    ) = AttachmentOfflineEntity(
        localCipherId = tag.localCipherId,
        attachmentId = tag.attachmentId,
        accountId = accountId,
        pinId = cryptoGenerator.uuid(),
        createdAt = createdAt,
        keptBy = keptBy,
    )

    override fun unpin(
        tag: AttachmentOfflineEntity.Tag,
    ): IO<Unit> = ioEffect {
        mutex.withLock {
            val pin = repository.removeByTag(tag).bind()
            discard(tag, pin)
        }
    }

    override fun unpinByRule(
        tags: Collection<AttachmentOfflineEntity.Tag>,
    ): IO<Unit> = ioEffect {
        mutex.withLock {
            // The caller read the pins before the lock, and a pin by
            // hand may have made one of them the user's since.
            val pins = repository.removeByTagsIfKeptBy(tags, AttachmentOfflineKeptBy.RULE).bind()
            // One copy that fails to go does not keep the others.
            val failure = pins
                .mapNotNull { pin ->
                    runCatchingUnlessCancelled { discard(pin.tag, pin) }
                        .exceptionOrNull()
                }
                .reduceOrNull { first, other -> first.apply { addSuppressed(other) } }
            if (failure != null) {
                throw failure
            }
        }
    }

    /**
     * Stops making the copy of the removed [pin] and deletes the copy.
     * Runs under the [mutex], after the pin is removed: a fetch that
     * commits from then on finds no pin and deletes the file it wrote.
     */
    private suspend fun discard(
        tag: AttachmentOfflineEntity.Tag,
        pin: AttachmentOfflineEntity?,
    ) {
        fetcher.cancel(tag)
        val copy = pin?.offlineCopy
            ?: return
        fileStore.delete(pin.accountId, copy.fileId)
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

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun status(
        tag: AttachmentOfflineEntity.Tag,
    ): Flow<OfflineAttachmentStatus> = combine(
        pinsByTag
            .map { pins -> pins[tag] },
        fetcher.progress
            .map { progress -> progress[tag] },
    ) { pin, progress ->
        pin to progress
    }
        .distinctUntilChanged()
        .flatMapLatest { (pin, progress) -> pin.toStatus(progress) }
        .distinctUntilChanged()

    /**
     * The status of the pin. Only a pin of the setting that waits for
     * its fetch watches the network: the other statuses do not.
     */
    private fun AttachmentOfflineEntity?.toStatus(
        progress: DownloadProgress.Loading?,
    ): Flow<OfflineAttachmentStatus> {
        val error = this?.error
        val copy = this?.offlineCopy
        return when {
            this == null -> flowOf(OfflineAttachmentStatus.None)
            progress != null -> flowOf(
                OfflineAttachmentStatus.Saving(
                    downloaded = progress.downloaded,
                    total = progress.total,
                ),
            )

            error != null -> flowOf(OfflineAttachmentStatus.Failed)

            copy != null || nativeBlobId != null -> flowOf(OfflineAttachmentStatus.Available)

            // Pinned by the setting, and the fetch waits for its
            // turn or for a network the setting allows.
            keptBy.followsNetworkGate -> networkGate.allowsRuleFetches.map { allowed ->
                if (allowed) OfflineAttachmentStatus.Saving() else OfflineAttachmentStatus.WaitingForNetwork
            }

            // Pinned, and the fetch waits for its turn.
            else -> flowOf(OfflineAttachmentStatus.Saving())
        }
    }
}
