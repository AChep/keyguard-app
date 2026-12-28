package com.artemchep.keyguard.provider.nativeaccount.blob

import com.artemchep.keyguard.common.exception.NativeAttachmentElsewhereException
import com.artemchep.keyguard.common.exception.NativeAttachmentUnreadableException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentFetch
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity
import com.artemchep.keyguard.common.service.attachment.offline.findOfflineAttachment
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.logging.postFailure
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.store.NativeBlobState
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeBlobOnDemand
import com.artemchep.keyguard.util.io.consumeWithErasedBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.io.Source

/** Opens and offline pins share one verified blob, held until the reader and any pin commit finish. */
internal class NativeAttachmentStore(
    private val db: VaultDatabaseManager,
    private val blobs: NativeBlobStore,
    private val onDemand: NativeBlobOnDemand,
    private val logRepository: LogRepository,
) {
    private companion object {
        const val TAG = "NativeAttachmentStore"
    }

    /** Snapshot the identity before a transfer, without keeping the attachment key while waiting. */
    private class Target(
        val accountId: String,
        val tag: AttachmentOfflineEntity.Tag,
        val id: Id,
        val pinId: String?,
    )

    /** Also clear the binding when its file disappeared while the vault was locked. */
    suspend fun checkHeld(
        pin: AttachmentOfflineEntity,
        id: Id,
    ): Boolean {
        val held = blobs.isHeld(pin.accountId, id)
        if (!held && pin.nativeBlobId == id) blobs.invalidateIfMissing(pin.accountId, id)
        return held
    }

    /** The reader consumes the authenticated stream to the end and returns the plaintext byte count. */
    suspend fun open(
        tag: AttachmentOfflineEntity.Tag,
        id: Id,
        onProgress: (Long, Long) -> Unit,
        read: (Source) -> Long,
    ) {
        val target = db.mutate(TAG) { database ->
            val cipher = database.cipherQueries.getByCipherId(tag.localCipherId).executeAsOneOrNull()
                ?: throw NativeAttachmentUnreadableException()
            val pin = database.attachmentOfflineQueries
                .getByTag(tag.localCipherId, tag.attachmentId)
                .executeAsOneOrNull()
            val location = Target(cipher.accountId, tag, id, pin?.takeIf { it.fileId == null }?.pinId)
            // Reject a stale request before asking any peer. Resolve the key again after the wait.
            val attachment = database.resolve(location, cipher.data_) ?: throw NativeAttachmentUnreadableException()
            nativeAttachmentKey(attachment.keyBase64).fill(0)
            location
        }.bind()
        readVerified(target, AttachmentFetch.Manual, onProgress, expected = null, consume = read)
    }

    /** Verify the whole stream before replacing a legacy copy. Return its file id only after commit. */
    suspend fun retain(
        pin: AttachmentOfflineEntity,
        attachment: BitwardenCipher.Attachment.Remote,
        id: Id,
        fetch: AttachmentFetch,
        onProgress: (Long, Long) -> Unit,
    ): String? {
        val target = Target(pin.accountId, pin.tag, id, pin.pinId)
        return readVerified(target, fetch, onProgress, expected = attachment) { source ->
            val context = currentCoroutineContext()
            var size = 0L
            source.consumeWithErasedBuffer(checkCancellation = context::ensureActive) { _, count -> size += count }
            if (size != attachment.size) throw NativeAttachmentUnreadableException()
            size
        }
    }

    /** A pin expects a specific revision. An open resolves the current key after the transfer. */
    private suspend fun readVerified(
        target: Target,
        fetch: AttachmentFetch,
        onProgress: (Long, Long) -> Unit,
        expected: BitwardenCipher.Attachment.Remote?,
        consume: suspend (Source) -> Long,
    ): String? = withContext(Dispatchers.IO) {
        val accountId = target.accountId
        val id = target.id
        blobs.withHold(accountId, id) {
            if (expected != null && db.mutate(TAG) { it.resolve(target) }.bind() != expected) return@withContext null
            if (!blobs.isHeld(accountId, id)) {
                // A file that vanished after planning cannot turn a local operation into a download.
                if (fetch == AttachmentFetch.LocalOnly) return@withContext null
                val fetched = onDemand.fetch(accountId, id, fetch == AttachmentFetch.Rule, onProgress)
                if (!fetched) throw NativeAttachmentElsewhereException()
            }
            val attachment = expected ?: db.mutate(TAG) { it.resolve(target) }.bind()
                ?: throw NativeAttachmentUnreadableException()
            val size = blobs.readAttachment(accountId, id, nativeAttachmentKey(attachment.keyBase64), consume)
            if (expected != null) return@withContext bindVerified(target, attachment, replaceCopy = true)

            // An ordinary open can restore a lost pin. Failure here must not fail an already published download.
            if (target.pinId != null && size == attachment.size) {
                runCatchingUnlessCancelled { bindVerified(target, attachment, replaceCopy = false) }
                    .onFailure { logRepository.postFailure(TAG, "Failed to restore an offline attachment", it) }
            }
            null
        }
    }

    private fun Database.resolve(
        target: Target,
        cipher: BitwardenCipher? = cipherQueries.getByCipherId(target.tag.localCipherId).executeAsOneOrNull()?.data_,
    ): BitwardenCipher.Attachment.Remote? {
        if (cipher == null || cipher.service.deleted || cipher.accountId != target.accountId) return null
        // A newer vault format still allows local reads. The transfer path separately
        // checks the supported format before asking peers for a missing file.
        val token = accountQueries.getByAccountId(target.accountId).executeAsOneOrNull()?.data_
        return cipher.findOfflineAttachment(target.tag.attachmentId)?.takeIf {
            token is NativeAccountToken && nativeBlobIdOf(it.url) == target.id
        }
    }

    private suspend fun bindVerified(
        target: Target,
        attachment: BitwardenCipher.Attachment.Remote,
        replaceCopy: Boolean,
    ): String? = db.mutate(TAG) { database ->
        database.transactionWithResult {
            val (cipherId, attachmentId) = target.tag
            val dao = database.attachmentOfflineQueries
            val old = dao.getByTag(cipherId, attachmentId).executeAsOneOrNull() ?: return@transactionWithResult null
            if (old.pinId != target.pinId || old.accountId != target.accountId) return@transactionWithResult null
            val bytes = target.id.toByteArray()
            val current = old.nativeBlobId.contentEquals(bytes) && old.errorCode == null
            if (!replaceCopy && (old.fileId != null || current)) {
                return@transactionWithResult null
            }
            if (database.resolve(target) != attachment) return@transactionWithResult null
            val row = database.nativeBlobQueries.getByBlobId(target.accountId, bytes).executeAsOneOrNull()
            check(row?.state == NativeBlobState.HELD)
            dao.bindNativeBlob(bytes, cipherId, attachmentId, old.pinId)
            old.fileId
        }
    }.bind()
}
