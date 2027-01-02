package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.service.staging.StagingSpoolFactory
import com.artemchep.keyguard.common.service.webdav.WebDavClientFactory
import com.artemchep.keyguard.common.service.webdav.isFileResource
import com.artemchep.keyguard.common.service.webdav.takeFileResourceOrNull
import com.artemchep.keyguard.common.service.webdav.webDavAuthorizationOf
import com.artemchep.keyguard.util.io.spool.copyTo
import com.artemchep.keyguard.util.webdav.WebDavByteRange
import com.artemchep.keyguard.util.webdav.WebDavClient
import com.artemchep.keyguard.util.webdav.WebDavClientConfig
import com.artemchep.keyguard.util.webdav.WebDavException
import com.artemchep.keyguard.util.webdav.WebDavResource
import com.artemchep.keyguard.util.webdav.WebDavWriteMode
import com.artemchep.keyguard.util.webdav.WebDavWriteStrategy
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.buffered

class WebDavBackupObjectStore internal constructor(
    private val client: WebDavClient,
    private val stagingSpoolFactory: StagingSpoolFactory,
) : BackupObjectStore {
    override val capabilities: BackupObjectStoreCapabilities = BackupObjectStoreCapabilities(
        atomicWholeObjectWrite = true,
        atomicReplace = false,
        rangeRead = true,
        strongReadAfterWrite = true,
        strongListAfterWrite = true,
    )

    override suspend fun stat(
        key: BackupObjectKey,
    ): BackupObjectInfo? = translate(
        operation = BackupObjectStoreOperation.Stat,
        key = key,
    ) {
        client.stat(key.value)
            ?.takeFileResourceOrNull()
            ?.toBackupObjectInfo(key)
    }

    override suspend fun read(
        key: BackupObjectKey,
        range: BackupByteRange?,
    ): Source = translate(
        operation = BackupObjectStoreOperation.Read,
        key = key,
        range = range,
    ) {
        client.read(
            path = key.value,
            range = range?.toWebDavByteRange(),
        ).translateReadSource(
            operation = BackupObjectStoreOperation.Read,
            key = key,
            range = range,
        )
    }

    override suspend fun write(
        key: BackupObjectKey,
        mode: BackupWriteMode,
        write: suspend (Sink) -> Unit,
    ): BackupObjectInfo = translate(
        operation = BackupObjectStoreOperation.Write,
        key = key,
    ) {
        // Some servers reject a PUT without a Content-Length, so the object
        // is staged first to learn its size.
        stagingSpoolFactory.stageBackupObject("WebDAV upload", write).use { snapshot ->
            client.write(
                path = key.value,
                mode = mode.toWebDavWriteMode(),
                contentLength = snapshot.size,
            ) { sink ->
                snapshot.copyTo(sink)
            }.toBackupObjectInfo(key)
        }
    }

    override suspend fun isEmptyDestination(): Boolean = translate(
        operation = BackupObjectStoreOperation.List,
        key = null,
    ) {
        // The write probe may have left its empty collection behind.
        client.listChildren("").all { child ->
            child.isCollection &&
                child.path.trimEnd('/') == BACKUP_OBJECT_STORE_TEST_DIRECTORY &&
                client.listChildren(child.path).isEmpty()
        }
    }

    override suspend fun list(
        prefix: BackupObjectKeyPrefix,
        cursor: BackupListCursor?,
    ): BackupObjectListPage = translate(
        operation = BackupObjectStoreOperation.List,
        key = null,
    ) {
        BackupObjectListPage(
            items = client
                .list(prefix.value)
                .filter { resource -> resource.isFileResource }
                .map { resource ->
                    resource.toBackupObjectInfo(
                        key = BackupObjectKey(resource.path),
                    )
                }
                .sortedBy { info -> info.key.value },
        )
    }

    override suspend fun delete(
        key: BackupObjectKey,
    ) {
        translate(
            operation = BackupObjectStoreOperation.Delete,
            key = key,
        ) {
            client.delete(key.value)
        }
    }

    override suspend fun close() {
        translate(
            operation = BackupObjectStoreOperation.Close,
            key = null,
        ) {
            client.close()
        }
    }

    private inline fun <T> translate(
        operation: BackupObjectStoreOperation,
        key: BackupObjectKey?,
        range: BackupByteRange? = null,
        block: () -> T,
    ): T = try {
        block()
    } catch (e: WebDavException.NotFound) {
        throw key
            ?.let {
                BackupObjectStoreException.NotFound(
                    key = it,
                    operation = operation,
                    cause = e,
                )
            }
            ?: BackupObjectStoreException.PermissionDenied(
                operation = operation,
                cause = e,
            )
    } catch (e: WebDavException.AlreadyExists) {
        throw key
            ?.let {
                BackupObjectStoreException.AlreadyExists(
                    key = it,
                    cause = e,
                )
            }
            ?: BackupObjectStoreException.PermissionDenied(
                operation = operation,
                cause = e,
            )
    } catch (e: WebDavException.InvalidRange) {
        throw BackupObjectStoreException.InvalidRange(
            key = requireNotNull(key) {
                "Invalid range errors must be tied to a backup object key."
            },
            range = requireNotNull(range) {
                "Invalid range errors must include the requested range."
            },
            cause = e,
        )
    } catch (e: WebDavException.AuthenticationFailed) {
        throw BackupObjectStoreException.AuthenticationFailed(
            operation = operation,
            cause = e,
        )
    } catch (e: WebDavException.AtomicWriteUnsupported) {
        throw BackupObjectStoreException.AtomicWriteUnsupported(
            key = key,
            cause = e,
        )
    } catch (e: WebDavException.Transient) {
        throw BackupObjectStoreException.Transient(
            operation = operation,
            key = key,
            cause = e,
        )
    } catch (e: WebDavException.InsufficientStorage) {
        throw BackupObjectStoreException.InsufficientStorage(
            operation = operation,
            key = key,
            cause = e,
        )
    } catch (e: WebDavException) {
        if (e.retryable) {
            throw BackupObjectStoreException.Transient(
                operation = operation,
                key = key,
                cause = e,
            )
        }
        throw BackupObjectStoreException.PermissionDenied(
            operation = operation,
            key = key,
            cause = e,
        )
    }

    private fun BackupByteRange.toWebDavByteRange(): WebDavByteRange = WebDavByteRange(
        offset = offset,
        length = length,
    )

    private fun BackupWriteMode.toWebDavWriteMode(): WebDavWriteMode = when (this) {
        BackupWriteMode.Create -> WebDavWriteMode.Create
        BackupWriteMode.CreateOrReplace -> WebDavWriteMode.CreateOrReplace
    }

    private fun Source.translateReadSource(
        operation: BackupObjectStoreOperation,
        key: BackupObjectKey,
        range: BackupByteRange?,
    ): Source = object : TranslatingSource(this) {
        override fun <T> translate(
            block: () -> T,
        ): T = this@WebDavBackupObjectStore.translate(
            operation = operation,
            key = key,
            range = range,
            block = block,
        )
    }.buffered()
}

private fun WebDavResource.toBackupObjectInfo(
    key: BackupObjectKey,
): BackupObjectInfo = BackupObjectInfo(
    key = key,
    size = size,
    updatedAt = lastModified,
)

class WebDavBackupObjectStoreFactory internal constructor(
    private val webDavClientFactory: WebDavClientFactory,
    private val stagingSpoolFactory: StagingSpoolFactory,
) : BackupObjectStoreFactory {
    override suspend fun open(
        store: BackupStoreConfig,
    ): BackupObjectStore {
        val webDavStore = requireNotNull(store as? BackupStoreConfig.WebDav) {
            "Backup WebDAV store configuration is required."
        }
        val repositoryPath = requireNotNull(webDavStore.url) {
            "Backup WebDAV repository URL is not configured."
        }
        val client = webDavClientFactory.create(
            WebDavClientConfig(
                baseUrl = repositoryPath,
                authorization = webDavAuthorizationOf(
                    username = webDavStore.username,
                    password = webDavStore.password,
                ),
                writeStrategy = WebDavWriteStrategy.RequireAtomic,
            ),
        )
        try {
            client.open()
            return WebDavBackupObjectStore(client, stagingSpoolFactory)
        } catch (e: WebDavException) {
            throw e.toBackupOpenException()
        }
    }

    private fun WebDavException.toBackupOpenException(): BackupObjectStoreException = when (this) {
        is WebDavException.AuthenticationFailed -> BackupObjectStoreException.AuthenticationFailed(
            operation = BackupObjectStoreOperation.Open,
            cause = this,
        )

        is WebDavException.Transient -> BackupObjectStoreException.Transient(
            operation = BackupObjectStoreOperation.Open,
            cause = this,
        )

        is WebDavException.InsufficientStorage -> BackupObjectStoreException.InsufficientStorage(
            operation = BackupObjectStoreOperation.Open,
            cause = this,
        )

        else -> BackupObjectStoreException.PermissionDenied(
            operation = BackupObjectStoreOperation.Open,
            cause = this,
        )
    }
}
