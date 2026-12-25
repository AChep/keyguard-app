package com.artemchep.keyguard.common.service.download

import com.artemchep.keyguard.common.service.session.BitwardenAttachmentSessionAccess
import arrow.core.left
import arrow.core.right
import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.model.DownloadAttachmentRequestData
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.keepass.DefaultKeePassAttachmentStorageFactory
import com.artemchep.keyguard.common.service.keepass.KeePassAttachmentReader
import com.artemchep.keyguard.common.service.session.AttachmentSessionAccess
import com.artemchep.keyguard.common.service.session.NativeAttachmentSessionAccess
import com.artemchep.keyguard.common.service.session.OfflineAttachmentSessionAccess
import com.artemchep.keyguard.common.service.staging.StagingSpoolFactory
import com.artemchep.keyguard.common.service.text.Base32Service
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenCipherRepository
import com.artemchep.keyguard.provider.bitwarden.repository.ServiceTokenRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

interface DownloadAttachmentSourceLoader {
    fun fileLoader(
        request: DownloadAttachmentRequestData,
        writer: DownloadWriter,
    ): Flow<DownloadProgress>
}

internal class DownloadAttachmentSessionUnavailableException : IllegalStateException(
    "The vault session is not available.",
)

class DownloadAttachmentSourceLoaderImpl internal constructor(
    private val downloadTask: DownloadTask,
    private val getVaultSession: GetVaultSession,
    private val sessionAccess: AttachmentSessionAccess,
    private val bitwardenSessionAccess: BitwardenAttachmentSessionAccess,
    private val offlineSessionAccess: OfflineAttachmentSessionAccess,
    private val nativeSessionAccess: NativeAttachmentSessionAccess,
) : DownloadAttachmentSourceLoader {
    override fun fileLoader(
        request: DownloadAttachmentRequestData,
        writer: DownloadWriter,
    ): Flow<DownloadProgress> = when (val source = request.source) {
        is DownloadAttachmentRequestData.DirectSource -> downloadTask.fileLoader(
            data = source.data,
            key = request.encryptionKey,
            writer = writer,
        )

        is DownloadAttachmentRequestData.UrlSource ->
            withSessionLoader(bitwardenSessionAccess::invoke) { loader ->
                loader.fileLoader(request, source, writer)
            }

        is DownloadAttachmentRequestData.KeePassSource ->
            withSessionLoader(sessionAccess::invoke) { loader ->
                loader.fileLoader(request, source, writer)
            }

        // The key of the copy lives in the vault, so
        // only an unlocked vault can read it.
        is DownloadAttachmentRequestData.OfflineCopySource ->
            withSessionLoader(offlineSessionAccess::invoke) { reader ->
                reader.fileLoader(request, writer)
            }

        is DownloadAttachmentRequestData.NativeSource ->
            withSessionLoader(nativeSessionAccess::invoke) { loader ->
                loader.fileLoader(request, source, writer)
            }
    }

    /**
     * Loads with what the unlocked vault session provides, or completes with
     * [DownloadAttachmentSessionUnavailableException] if there is none.
     */
    private fun <T : Any> withSessionLoader(
        access: (MasterSession.Key) -> T?,
        load: (T) -> Flow<DownloadProgress>,
    ): Flow<DownloadProgress> = flow {
        val loader = (getVaultSession().first() as? MasterSession.Key)
            ?.let(access)
        if (loader != null) {
            emitAll(load(loader))
        } else {
            emit(DownloadProgress.Loading())
            emit(DownloadProgress.Complete(DownloadAttachmentSessionUnavailableException().left()))
        }
    }
}

internal interface KeePassAttachmentSourceLoader {
    fun fileLoader(
        request: DownloadAttachmentRequestData,
        source: DownloadAttachmentRequestData.KeePassSource,
        writer: DownloadWriter,
    ): Flow<DownloadProgress>
}

internal class KeePassAttachmentSourceLoaderImpl internal constructor(
    private val keePassSourceResolver: KeePassAttachmentSourceResolver,
    private val keePassAttachmentReader: KeePassAttachmentReader,
) : KeePassAttachmentSourceLoader {
    // The generic catch converts any load failure into a Complete(left)
    // event; fatal errors and cancellation are rethrown first.
    @Suppress("TooGenericExceptionCaught")
    override fun fileLoader(
        request: DownloadAttachmentRequestData,
        source: DownloadAttachmentRequestData.KeePassSource,
        writer: DownloadWriter,
    ): Flow<DownloadProgress> = channelFlow {
        send(DownloadProgress.Loading())
        val downloadContext = currentCoroutineContext()
        val result = try {
            withContext(Dispatchers.IO) {
                keePassSourceResolver.resolve(request, source).use { resolved ->
                    keePassAttachmentReader.read(
                        token = resolved.token,
                        contentHash = resolved.contentHash,
                        expectedSize = resolved.expectedSize,
                    ).use { staged ->
                        trySend(
                            DownloadProgress.Loading(
                                downloaded = 0L,
                                total = staged.size,
                            ),
                        )
                        staged.source().use { verifiedSource ->
                            writer.writeVerifiedSource(
                                source = verifiedSource,
                                checkCancellation = downloadContext::ensureActive,
                                onProgress = { downloaded ->
                                    trySend(
                                        DownloadProgress.Loading(
                                            downloaded = downloaded,
                                            total = staged.size,
                                        ),
                                    )
                                },
                            )
                        }
                    }
                }
            }
            writer.locationUri().right()
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            e.throwIfFatalOrCancellation()
            e.left()
        }
        send(DownloadProgress.Complete(result))
    }
}
