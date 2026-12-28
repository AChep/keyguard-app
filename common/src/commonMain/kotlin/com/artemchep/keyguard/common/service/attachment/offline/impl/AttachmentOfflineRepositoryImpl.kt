package com.artemchep.keyguard.common.service.attachment.offline.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineKeptBy
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineRepository
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import com.artemchep.keyguard.common.util.sqldelight.flatMapQueryToList
import com.artemchep.keyguard.data.AttachmentOffline
import com.artemchep.keyguard.data.AttachmentOfflineQueries
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Suppress("TooManyFunctions") // The members of AttachmentOfflineRepository.
class AttachmentOfflineRepositoryImpl(
    private val databaseManager: VaultDatabaseManager,
    private val dispatcher: CoroutineDispatcher,
) : AttachmentOfflineRepository {
    companion object {
        private const val TAG = "AttachmentOfflineRepository"
    }

    override fun getAll(): IO<List<AttachmentOfflineEntity>> =
        daoEffect { dao ->
            dao.getAll()
                .executeAsList()
                .map(AttachmentOffline::toDomain)
        }

    override fun getAllFlow(): Flow<List<AttachmentOfflineEntity>> =
        daoEffect { dao ->
            dao.getAll()
        }
            .flatMapQueryToList(dispatcher)
            .map { entities ->
                entities.map(AttachmentOffline::toDomain)
            }

    override fun getByAccountId(
        accountId: String,
    ): IO<List<AttachmentOfflineEntity>> =
        daoEffect { dao ->
            dao.getByAccountId(accountId)
                .executeAsList()
                .map(AttachmentOffline::toDomain)
        }

    override fun getByTag(
        tag: AttachmentOfflineEntity.Tag,
    ): IO<AttachmentOfflineEntity?> =
        daoEffect { dao ->
            dao.getByTag(tag)?.toDomain()
        }

    override fun insertIfAbsent(
        model: AttachmentOfflineEntity,
    ): IO<Unit> =
        databaseManager.mutate(TAG) { db ->
            db.attachmentOfflineQueries.insertIfAbsent(model.toEntity())
        }

    override fun insertAllNew(
        pins: List<AttachmentOfflineEntity>,
    ): IO<Unit> =
        databaseManager.mutate(TAG) { db ->
            val dao = db.attachmentOfflineQueries
            dao.transaction {
                pins.forEach { pin ->
                    dao.insertNewIfAbsent(
                        localCipherId = pin.localCipherId,
                        attachmentId = pin.attachmentId,
                        accountId = pin.accountId,
                        pinId = pin.pinId,
                        keptBy = pin.keptBy,
                        createdAt = pin.createdAt,
                    )
                }
            }
        }

    override fun updateKeptBy(
        tag: AttachmentOfflineEntity.Tag,
        keptBy: AttachmentOfflineKeptBy,
    ): IO<Unit> =
        databaseManager.mutate(TAG) { db ->
            db.attachmentOfflineQueries.updateKeptBy(
                keptBy = keptBy,
                localCipherId = tag.localCipherId,
                attachmentId = tag.attachmentId,
            )
        }

    override fun updateCopy(
        tag: AttachmentOfflineEntity.Tag,
        pinId: String,
        copy: AttachmentOfflineEntity.Copy,
    ): IO<AttachmentOfflineEntity?> =
        databaseManager.mutate(TAG) { db ->
            val dao = db.attachmentOfflineQueries
            dao.transactionWithResult {
                val current = dao.getByTag(tag)
                    ?.toDomain()
                    // A copy made for another pin is of no
                    // use to the row, see the method's docs.
                    ?.takeIf { it.pinId == pinId }
                if (current != null) {
                    dao.updateCopy(
                        fileId = copy.fileId,
                        keyBase64 = copy.keyBase64,
                        fingerprint = copy.fingerprint,
                        plainSize = copy.plainSize,
                        cachedAt = copy.cachedAt,
                        localCipherId = tag.localCipherId,
                        attachmentId = tag.attachmentId,
                    )
                }
                current
            }
        }

    override fun updateError(
        tag: AttachmentOfflineEntity.Tag,
        pinId: String,
        error: DownloadInfoEntity.Error?,
    ): IO<Unit> =
        databaseManager.mutate(TAG) { db ->
            db.attachmentOfflineQueries.updateError(
                errorCode = error?.code?.toLong(),
                errorAttempt = error?.attempt?.toLong(),
                errorMessage = error?.message,
                localCipherId = tag.localCipherId,
                attachmentId = tag.attachmentId,
                pinId = pinId,
            )
        }

    override fun clearCopy(
        tag: AttachmentOfflineEntity.Tag,
        fileId: String,
    ): IO<Unit> =
        databaseManager.mutate(TAG) { db ->
            db.attachmentOfflineQueries.clearCopy(
                localCipherId = tag.localCipherId,
                attachmentId = tag.attachmentId,
                fileId = fileId,
            )
        }

    override fun removeByTag(
        tag: AttachmentOfflineEntity.Tag,
    ): IO<AttachmentOfflineEntity?> =
        databaseManager.mutate(TAG) { db ->
            val dao = db.attachmentOfflineQueries
            dao.transactionWithResult {
                val current = dao.getByTag(tag)?.toDomain()
                dao.deleteByTag(
                    localCipherId = tag.localCipherId,
                    attachmentId = tag.attachmentId,
                )
                current
            }
        }

    override fun removeByTagsIfKeptBy(
        tags: Collection<AttachmentOfflineEntity.Tag>,
        keptBy: AttachmentOfflineKeptBy,
    ): IO<List<AttachmentOfflineEntity>> =
        databaseManager.mutate(TAG) { db ->
            val dao = db.attachmentOfflineQueries
            dao.transactionWithResult {
                tags.mapNotNull { tag ->
                    val current = dao.getByTag(tag)
                        ?.toDomain()
                        ?.takeIf { it.keptBy == keptBy }
                        ?: return@mapNotNull null
                    dao.deleteByTagIfKeptBy(
                        localCipherId = tag.localCipherId,
                        attachmentId = tag.attachmentId,
                        keptBy = keptBy,
                    )
                    current
                }
            }
        }

    private inline fun <T> daoEffect(
        crossinline block: suspend (AttachmentOfflineQueries) -> T,
    ): IO<T> = databaseManager
        .get()
        .effectMap(dispatcher) { db ->
            block(db.attachmentOfflineQueries)
        }
}

private fun AttachmentOfflineQueries.getByTag(
    tag: AttachmentOfflineEntity.Tag,
) = getByTag(
    localCipherId = tag.localCipherId,
    attachmentId = tag.attachmentId,
).executeAsOneOrNull()

private fun AttachmentOffline.toDomain(): AttachmentOfflineEntity {
    // The copy columns are set together, see the table.
    val copy = run {
        AttachmentOfflineEntity.Copy(
            fileId = fileId ?: return@run null,
            keyBase64 = keyBase64 ?: return@run null,
            fingerprint = fingerprint ?: return@run null,
            plainSize = plainSize ?: return@run null,
            cachedAt = cachedAt ?: return@run null,
        )
    }
    val error = errorCode?.let { code ->
        DownloadInfoEntity.Error(
            code = code.toInt(),
            attempt = errorAttempt?.toInt() ?: 1,
            message = errorMessage,
        )
    }
    return AttachmentOfflineEntity(
        localCipherId = localCipherId,
        attachmentId = attachmentId,
        accountId = accountId,
        pinId = pinId,
        createdAt = createdAt,
        keptBy = keptBy,
        offlineCopy = copy,
        nativeBlobId = nativeBlobId?.let(Id::of),
        error = error,
    )
}

private fun AttachmentOfflineEntity.toEntity() = AttachmentOffline(
    localCipherId = localCipherId,
    attachmentId = attachmentId,
    accountId = accountId,
    pinId = pinId,
    keptBy = keptBy,
    fileId = offlineCopy?.fileId,
    nativeBlobId = nativeBlobId?.toByteArray(),
    keyBase64 = offlineCopy?.keyBase64,
    fingerprint = offlineCopy?.fingerprint,
    plainSize = offlineCopy?.plainSize,
    createdAt = createdAt,
    cachedAt = offlineCopy?.cachedAt,
    errorCode = error?.code?.toLong(),
    errorAttempt = error?.attempt?.toLong(),
    errorMessage = error?.message,
)
