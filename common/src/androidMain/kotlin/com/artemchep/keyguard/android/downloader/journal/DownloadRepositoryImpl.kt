package com.artemchep.keyguard.android.downloader.journal

import com.artemchep.keyguard.android.downloader.journal.database.DownloadDatabaseManager
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import com.artemchep.keyguard.common.service.download.DownloadRepository
import com.artemchep.keyguard.common.util.sqldelight.flatMapQueryToList
import com.artemchep.keyguard.common.util.sqldelight.flatMapQueryToOneOrNull
import com.artemchep.keyguard.datadownload.DownloadInfo
import com.artemchep.keyguard.datadownload.DownloadInfoQueries
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class DownloadRepositoryImpl(
    private val databaseManager: DownloadDatabaseManager,
) : DownloadRepository {

    override fun getById(id: String): IO<DownloadInfoEntity?> =
        queriesEffect { queries ->
            queries.getById(id = id)
                .executeAsOneOrNull()
                ?.toDomain()
        }

    override fun getByIdFlow(id: String): Flow<DownloadInfoEntity?> =
        queriesEffect { queries ->
            queries.getById(id = id)
        }
            .flatMapQueryToOneOrNull(Dispatchers.IO)
            .map { it?.toDomain() }

    override fun getByTag(
        tag: DownloadInfoEntity.AttachmentDownloadTag,
    ): IO<DownloadInfoEntity?> = queriesEffect { queries ->
        queries.getByTag(tag)
            .executeAsOneOrNull()
            ?.toDomain()
    }

    override fun getByTagFlow(
        tag: DownloadInfoEntity.AttachmentDownloadTag,
    ): Flow<DownloadInfoEntity?> =
        queriesEffect { queries ->
            queries.getByTag(tag)
        }
            .flatMapQueryToOneOrNull(Dispatchers.IO)
            .map { it?.toDomain() }

    override fun removeById(id: String): IO<Unit> = queriesEffect { queries ->
        queries.deleteById(id = id)
    }

    override fun removeByTag(
        tag: DownloadInfoEntity.AttachmentDownloadTag,
    ): IO<Unit> = queriesEffect { queries ->
        queries.deleteByTag(tag)
    }

    override fun get(): Flow<List<DownloadInfoEntity>> =
        queriesEffect { queries ->
            queries.getAll()
        }
            .flatMapQueryToList(Dispatchers.IO)
            .map { rows ->
                rows.map { it.toDomain() }
            }

    override fun put(model: DownloadInfoEntity): IO<Unit> =
        queriesEffect { queries ->
            queries.upsert(model.toRow().withoutNativeName())
        }

    /**
     * The journal is a database outside the vault: for an attachment of a native account, whose
     * `url` names a blob, it keeps no file name. A reader of an empty name
     * shows what it shows for a download with no name.
     */
    private fun DownloadInfo.withoutNativeName(): DownloadInfo =
        if (nativeBlobIdOf(url) != null) copy(name = "") else this

    private inline fun <T> queriesEffect(
        crossinline block: suspend (DownloadInfoQueries) -> T,
    ): IO<T> = databaseManager
        .get()
        .effectMap(Dispatchers.IO) { db ->
            block(db.downloadInfoQueries)
        }
}

private fun DownloadInfoQueries.getByTag(
    tag: DownloadInfoEntity.AttachmentDownloadTag,
) = getByTag(
    localCipherId = tag.localCipherId,
    remoteCipherId = tag.remoteCipherId,
    attachmentId = tag.attachmentId,
)

private fun DownloadInfoQueries.deleteByTag(
    tag: DownloadInfoEntity.AttachmentDownloadTag,
) = deleteByTag(
    localCipherId = tag.localCipherId,
    remoteCipherId = tag.remoteCipherId,
    attachmentId = tag.attachmentId,
)

internal fun DownloadInfoEntity.toRow() = DownloadInfo(
    id = id,
    localCipherId = localCipherId,
    remoteCipherId = remoteCipherId,
    attachmentId = attachmentId,
    url = url,
    urlIsOneTime = urlIsOneTime,
    name = name,
    createdDate = createdDate,
    revisionDate = revisionDate,
    encryptionKeyBase64 = encryptionKeyBase64,
    code = error?.code?.toLong(),
    attempt = error?.attempt?.toLong(),
    message = error?.message,
)

internal fun DownloadInfo.toDomain() = DownloadInfoEntity(
    id = id,
    localCipherId = localCipherId,
    remoteCipherId = remoteCipherId,
    attachmentId = attachmentId,
    url = url,
    urlIsOneTime = urlIsOneTime,
    name = name,
    createdDate = createdDate,
    revisionDate = revisionDate,
    encryptionKeyBase64 = encryptionKeyBase64,
    error = code?.let { code ->
        DownloadInfoEntity.Error(
            code = code.toInt(),
            attempt = attempt?.toInt() ?: 1,
            message = message,
        )
    },
)
