package com.artemchep.keyguard.feature.attachmentpreview

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AttachmentPreviewException
import com.artemchep.keyguard.common.model.AttachmentPreviewKind
import com.artemchep.keyguard.common.model.AttachmentPreviewLimits
import com.artemchep.keyguard.common.model.AttachmentPreviewPayload
import com.artemchep.keyguard.common.model.AttachmentPreviewPolicy
import com.artemchep.keyguard.common.model.AttachmentPreviewRequest
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.attachmentPreviewKindByFileName
import com.artemchep.keyguard.common.model.attachmentPreviewFileExtension
import com.artemchep.keyguard.common.model.isAttachmentPreviewGzip
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParser
import com.artemchep.keyguard.common.service.crypto.PemParser
import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import com.artemchep.keyguard.common.service.download.DownloadManager
import com.artemchep.keyguard.common.service.download.DownloadProgress
import com.artemchep.keyguard.common.usecase.CanPreviewAttachment
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetAttachmentPreview
import com.artemchep.keyguard.crypto.PrivateTemporaryDirProvider
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.BoldHighlight
import dev.snipme.highlights.model.ColorHighlight
import dev.snipme.highlights.model.SyntaxLanguage
import dev.snipme.highlights.model.SyntaxThemes
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import com.artemchep.keyguard.util.gzip.GzipError
import com.artemchep.keyguard.util.gzip.GzipException
import com.artemchep.keyguard.util.gzip.gunzip
import com.artemchep.keyguard.util.zip.ZipArchive
import com.artemchep.keyguard.util.zip.ZipArchiveException
import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.koin.compose.currentKoinScope

@Composable
fun produceAttachmentPreviewState(
    args: AttachmentPreviewRoute.Args,
): Loadable<AttachmentPreviewState> = with(currentKoinScope()) {
    produceAttachmentPreviewState(
        args = args,
        canPreviewAttachment = get(),
        getAttachmentPreview = get(),
        downloadManager = get(),
        temporaryDirProvider = get(),
        gpgPublicKeyParser = get(),
        pemParser = get(),
        dateFormatter = get(),
    )
}

@Composable
fun produceAttachmentPreviewState(
    args: AttachmentPreviewRoute.Args,
    canPreviewAttachment: CanPreviewAttachment,
    getAttachmentPreview: GetAttachmentPreview,
    downloadManager: DownloadManager,
    temporaryDirProvider: PrivateTemporaryDirProvider,
    gpgPublicKeyParser: GpgPublicKeyParser,
    pemParser: PemParser,
    dateFormatter: DateFormatter,
): Loadable<AttachmentPreviewState> = produceScreenState(
    key = "attachment_preview:${args.localCipherId}:${args.attachmentId}",
    initial = Loadable.Loading,
    args = arrayOf(
        args,
        canPreviewAttachment,
        getAttachmentPreview,
        downloadManager,
        temporaryDirProvider,
        gpgPublicKeyParser,
        pemParser,
        dateFormatter,
    ),
) {
    attachmentPreviewStateProducer(
        args = args,
        canPreviewAttachment = canPreviewAttachment,
        getAttachmentPreview = getAttachmentPreview,
        downloadManager = downloadManager,
        temporaryDirProvider = temporaryDirProvider,
        gpgPublicKeyParser = gpgPublicKeyParser,
        pemParser = pemParser,
        dateFormatter = dateFormatter,
    )
}

@Suppress("TooGenericExceptionCaught") // Presentation boundary; fatal errors and cancellation are rethrown.
suspend fun RememberStateFlowScope.attachmentPreviewStateProducer(
    args: AttachmentPreviewRoute.Args,
    canPreviewAttachment: CanPreviewAttachment,
    getAttachmentPreview: GetAttachmentPreview,
    downloadManager: DownloadManager,
    temporaryDirProvider: PrivateTemporaryDirProvider,
    gpgPublicKeyParser: GpgPublicKeyParser,
    pemParser: PemParser,
    dateFormatter: DateFormatter,
): Flow<Loadable<AttachmentPreviewState>> {
    val producerScope = this
    val copyText = copier()
    val gpgKeyDecoder = AttachmentPreviewGpgKeyDecoder(
        parser = gpgPublicKeyParser,
        dateFormatter = dateFormatter,
        translator = producerScope,
    )
    val pemDecoder = AttachmentPreviewPemDecoder(
        parser = pemParser,
        dateFormatter = dateFormatter,
        translator = producerScope,
    )
    return flow {
        val state = createAttachmentPreviewState(
            args = args,
            canPreviewAttachment = canPreviewAttachment,
            getAttachmentPreview = getAttachmentPreview,
            downloadManager = downloadManager,
            copyText = copyText,
            gpgKeyDecoder = gpgKeyDecoder,
            pemDecoder = pemDecoder,
        )
        val isDark = producerScope.appearance
            .map { it.isDark }
            .distinctUntilChanged()
        val archive = state.content as? AttachmentPreviewContent.Archive
        if (archive != null) {
            emitAll(
                producerScope.archivePreviewFlow(
                    state = state,
                    archive = archive,
                    isDark = isDark,
                    copyText = copyText,
                    gpgKeyDecoder = gpgKeyDecoder,
                    pemDecoder = pemDecoder,
                    temporaryDirProvider = temporaryDirProvider,
                ),
            )
        } else {
            emit(Loadable.Ok(state))
            if ((state.content as? AttachmentPreviewContent.TextLike)?.code?.canSyntaxHighlight() == true) {
                emitAll(flowOf(state).withHighlightedCode(isDark))
            }
        }
    }
}

@Suppress("TooGenericExceptionCaught") // Presentation boundary; fatal errors and cancellation are rethrown.
private fun RememberStateFlowScope.archivePreviewFlow(
    state: AttachmentPreviewState,
    archive: AttachmentPreviewContent.Archive,
    isDark: Flow<Boolean>,
    copyText: CopyText,
    gpgKeyDecoder: AttachmentPreviewGpgKeyDecoder,
    pemDecoder: AttachmentPreviewPemDecoder,
    temporaryDirProvider: PrivateTemporaryDirProvider,
): Flow<Loadable<AttachmentPreviewState>> = flow {
    coroutineScope {
        val session = try {
            val tree = withContext(Dispatchers.Default) { archiveTree(archive.source.entries) }
            withContext(Dispatchers.Main.immediate) {
                AttachmentArchiveSession(
                    scope = CoroutineScope(this@coroutineScope.coroutineContext + Dispatchers.Main.immediate),
                    fileName = state.fileName,
                    archive = archive.source,
                    copyText = copyText,
                    gpgKeyDecoder = gpgKeyDecoder,
                    pemDecoder = pemDecoder,
                    onError = ::showArchiveError,
                    temporaryDirProvider = temporaryDirProvider,
                    tree = tree,
                )
            }
        } catch (e: Throwable) {
            archive.source.close()
            e.throwIfFatalOrCancellation()
            emit(Loadable.Ok(state.copy(content = AttachmentPreviewContent.Error(e.toPreviewError()))))
            return@coroutineScope
        }
        val removeBackHandler = interceptBackPress(session.state.map { it.onNavigateBack })
        try {
            emitAll(session.state.withHighlightedCode(isDark))
        } finally {
            removeBackHandler()
            withContext(NonCancellable + Dispatchers.Main.immediate) { session.close() }
        }
    }
}

private suspend fun RememberStateFlowScope.showArchiveError(error: AttachmentPreviewError) {
    val msg = ToastMessage(
        type = ToastMessage.Type.ERROR,
        title = translate(error),
    )
    message(msg)
}

/** Highlights code for the theme once per content, not on every other state change. */
private fun Flow<AttachmentPreviewState>.withHighlightedCode(
    isDark: Flow<Boolean>,
): Flow<Loadable<AttachmentPreviewState>> = flow {
    var cache: Triple<AttachmentPreviewContent, Boolean, AttachmentPreviewContent>? = null
    val states = combine(this@withHighlightedCode, isDark) { state, dark ->
        val content = state.content
        val code = (content as? AttachmentPreviewContent.TextLike)?.code
        if (code?.canSyntaxHighlight() != true) {
            cache = null
            return@combine Loadable.Ok(state)
        }
        val highlighted = cache
            ?.takeIf { it.first === content && it.second == dark }
            ?.third
            ?: withContext(Dispatchers.Default) { state.withCode(code.withSyntaxHighlighting(dark)).content }
                .also { cache = Triple(content, dark, it) }
        Loadable.Ok(state.copy(content = highlighted))
    }
    emitAll(states)
}

@Suppress("TooGenericExceptionCaught") // Presentation boundary; fatal errors and cancellation are rethrown.
internal suspend fun createAttachmentPreviewState(
    args: AttachmentPreviewRoute.Args,
    canPreviewAttachment: CanPreviewAttachment,
    getAttachmentPreview: GetAttachmentPreview,
    downloadManager: DownloadManager,
    copyText: CopyText,
    gpgKeyDecoder: AttachmentPreviewGpgKeyDecoder,
    pemDecoder: AttachmentPreviewPemDecoder,
): AttachmentPreviewState {
    canPreviewAttachment(
        fileName = args.fileName,
        encryptedSize = args.encryptedSize,
    ).toPreviewErrorOrNull()?.let { error ->
        return AttachmentPreviewState(
            fileName = args.fileName,
            content = AttachmentPreviewContent.Error(error),
        )
    }

    val localUrl = cachedAttachmentPreviewLocalUrl(
        args = args,
        downloadManager = downloadManager,
    )
    val request = AttachmentPreviewRequest(
        localCipherId = args.localCipherId,
        remoteCipherId = args.remoteCipherId,
        attachmentId = args.attachmentId,
        fileName = args.fileName,
        encryptedSize = args.encryptedSize,
        localUrl = localUrl,
    )
    val result = getAttachmentPreview(request)
        .attempt()
        .bind()

    var fileName = args.fileName
    val content = result.fold(
        ifLeft = { e ->
            AttachmentPreviewContent.Error(
                type = e.toPreviewError(),
            )
        },
        ifRight = { payload ->
            fileName = payload.fileName
            try {
                withContext(Dispatchers.Default) {
                    payload.toPreviewContent(
                        copyText = copyText,
                        gpgKeyDecoder = gpgKeyDecoder,
                        pemDecoder = pemDecoder,
                    )
                }
            } catch (e: Throwable) {
                e.throwIfFatalOrCancellation()
                AttachmentPreviewContent.Error(e.toPreviewError())
            }
        },
    )
    val state = AttachmentPreviewState(
        fileName = fileName,
        content = content,
    )
    return state
}

internal suspend fun cachedAttachmentPreviewLocalUrl(
    args: AttachmentPreviewRoute.Args,
    downloadManager: DownloadManager,
): String? {
    val tag = DownloadInfoEntity.AttachmentDownloadTag(
        localCipherId = args.localCipherId,
        remoteCipherId = args.remoteCipherId,
        attachmentId = args.attachmentId,
    )
    val status = downloadManager
        .statusByTag(tag)
        .first()

    return when (status) {
        is DownloadProgress.Complete -> status.result.fold(
            ifLeft = { null },
            ifRight = { it },
        )

        is DownloadProgress.Loading,
        DownloadProgress.None -> null
    }
}

internal fun Throwable.toPreviewError(): AttachmentPreviewError = when (this) {
    is ZipArchiveException -> reason.toPreviewError()
    is GzipException -> reason.toPreviewError()
    is AttachmentPreviewException.TooLarge -> AttachmentPreviewError.TooLarge
    is AttachmentPreviewException.NetworkFailed -> AttachmentPreviewError.Network
    is AttachmentPreviewException.DecryptionFailed -> AttachmentPreviewError.Decryption
    else -> AttachmentPreviewError.Unknown
}

private fun GzipError.toPreviewError(): AttachmentPreviewError = when (this) {
    GzipError.Invalid -> AttachmentPreviewError.GzipInvalid
    GzipError.TooLarge -> AttachmentPreviewError.GzipTooLarge
}

internal fun AttachmentPreviewPolicy.toPreviewErrorOrNull(): AttachmentPreviewError? = when (this) {
    AttachmentPreviewPolicy.Previewable -> null
    is AttachmentPreviewPolicy.TooLarge -> AttachmentPreviewError.TooLarge
    AttachmentPreviewPolicy.UnsupportedType -> AttachmentPreviewError.UnsupportedFileType
    AttachmentPreviewPolicy.UnsupportedPlatform -> AttachmentPreviewError.UnsupportedPlatform
}

private suspend fun AttachmentPreviewPayload.toPreviewContent(
    copyText: CopyText,
    gpgKeyDecoder: AttachmentPreviewGpgKeyDecoder,
    pemDecoder: AttachmentPreviewPemDecoder,
): AttachmentPreviewContent {
    // Check the kind first, so that an unsupported Gzip file is not inflated.
    val kind = attachmentPreviewKindByFileName(fileName)
        ?: return AttachmentPreviewContent.Error(AttachmentPreviewError.UnsupportedFileType)
    // The payload may share its bytes with the attachment source.
    val previewBytes = unwrapGzipAttachmentPreview(fileName, bytes, clearBytes = false)
    return when (kind) {
        AttachmentPreviewKind.Archive -> AttachmentPreviewContent.Archive(
            ZipArchive(previewBytes, maxEntries = AttachmentPreviewLimits.MAX_ARCHIVE_ENTRIES),
        )
        AttachmentPreviewKind.GpgKey -> gpgKeyDecoder.decode(
            fileName = fileName,
            bytes = previewBytes,
            copyText = copyText,
        )
        AttachmentPreviewKind.Pem -> pemDecoder.decode(
            fileName = fileName,
            bytes = previewBytes,
            copyText = copyText,
        )
        AttachmentPreviewKind.Image -> AttachmentPreviewContent.Image(bytes = previewBytes)
        AttachmentPreviewKind.Markdown,
        AttachmentPreviewKind.Table,
        AttachmentPreviewKind.Text -> decodeTextPreview(
            fileName = fileName,
            bytes = previewBytes,
            copyText = copyText,
            checkCancellation = currentCoroutineContext()::ensureActive,
        )
    }
}

/**
 * Returns the content to preview. A Gzip file is previewed as the
 * file it wraps: [bytes] are inflated, refusing to produce more than
 * [AttachmentPreviewLimits.MAX_ENTRY_PREVIEW_BYTES]. Only the owner
 * of [bytes] may pass [clearBytes] to clear them once they are inflated.
 */
internal suspend fun unwrapGzipAttachmentPreview(
    fileName: String,
    bytes: ByteArray,
    clearBytes: Boolean,
): ByteArray {
    if (!fileName.isAttachmentPreviewGzip()) {
        return bytes
    }
    val context = currentCoroutineContext()
    return try {
        bytes.gunzip(
            maxSize = AttachmentPreviewLimits.MAX_ENTRY_PREVIEW_BYTES,
            checkCancellation = context::ensureActive,
        )
    } finally {
        if (clearBytes) bytes.fill(0)
    }
}

private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

internal fun ByteArray.hasUtf8Bom(): Boolean =
    size >= UTF8_BOM.size && UTF8_BOM.indices.all { this[it] == UTF8_BOM[it] }

internal fun decodeTextPreview(
    fileName: String,
    bytes: ByteArray,
    copyText: CopyText,
    checkCancellation: () -> Unit = {},
): AttachmentPreviewContent {
    val sampleSize = minOf(bytes.size, 4096)
    for (i in 0 until sampleSize) {
        if (bytes[i] == 0.toByte()) {
            return AttachmentPreviewContent.Error(AttachmentPreviewError.TextDecode)
        }
    }

    val offset = if (bytes.hasUtf8Bom()) UTF8_BOM.size else 0
    val text = bytes
        .decodeToString(
            startIndex = offset,
            endIndex = bytes.size,
            throwOnInvalidSequence = false,
        )
    val isJson = fileName.attachmentPreviewFileExtension() in setOf("json", "jsonld")
    val code = AttachmentPreviewCode(
        text = text,
        lineIndex = AttachmentPreviewLineIndex.of(text),
        syntaxLanguage = attachmentPreviewSyntaxLanguageByFileName(fileName),
        annotatedString = AnnotatedString(text),
    )
    val copyConcealed: (String) -> Unit = { value ->
        copyText.copy(
            text = value,
            hidden = true,
        )
    }
    val onCopy = { copyConcealed(text) }
    val kind = attachmentPreviewKindByFileName(fileName)
    val table = if (kind == AttachmentPreviewKind.Table) {
        val delimiter = attachmentPreviewTableDelimiter(fileName, text)
        parseAttachmentPreviewTable(text, delimiter)
    } else {
        null
    }
    return when {
        isJson -> parseAttachmentPreviewJsonBytes(text, bytes, offset, checkCancellation).let { preview ->
            AttachmentPreviewContent.Json(
                code = code,
                preview = preview,
                onCopy = onCopy,
                onCopyNode = { id -> preview.tree?.copyText(id)?.let(copyConcealed) },
            )
        }

        kind == AttachmentPreviewKind.Markdown -> AttachmentPreviewContent.Markdown(
            code = code,
            onCopy = onCopy,
        )

        table != null -> AttachmentPreviewContent.Table(
            code = code,
            table = table,
            onCopy = onCopy,
        )

        else -> AttachmentPreviewContent.Text(
            code = code,
            onCopy = onCopy,
        )
    }
}

private fun AttachmentPreviewState.withCode(
    code: AttachmentPreviewCode,
): AttachmentPreviewState = copy(
    content = when (val content = content) {
        is AttachmentPreviewContent.Text -> content.copy(code = code)
        is AttachmentPreviewContent.Markdown -> content.copy(code = code)
        is AttachmentPreviewContent.Table -> content.copy(code = code)
        is AttachmentPreviewContent.Json -> content.copy(code = code)
        is AttachmentPreviewContent.Archive,
        is AttachmentPreviewContent.Details,
        is AttachmentPreviewContent.Image,
        is AttachmentPreviewContent.Error -> content
    },
)

private fun AttachmentPreviewCode.canSyntaxHighlight(): Boolean =
    syntaxLanguage != null && text.length <= SYNTAX_HIGHLIGHT_MAX_CHARS

private fun AttachmentPreviewCode.withSyntaxHighlighting(
    isDark: Boolean,
): AttachmentPreviewCode {
    val syntaxLanguage = syntaxLanguage ?: return this
    return copy(
        annotatedString = highlightPreviewText(
            text = text,
            syntaxLanguage = syntaxLanguage,
            isDark = isDark,
        ),
    )
}

private fun highlightPreviewText(
    text: String,
    syntaxLanguage: SyntaxLanguage,
    isDark: Boolean,
): AnnotatedString {
    val codeHighlights = Highlights.Builder()
        .code(text)
        .theme(SyntaxThemes.darcula(darkMode = isDark))
        .language(syntaxLanguage)
        .build()

    return buildAnnotatedString {
        append(text)

        codeHighlights.getHighlights()
            .filterIsInstance<ColorHighlight>()
            .forEach {
                val start = it.location.start.coerceIn(0, text.length)
                val end = it.location.end.coerceIn(start, text.length)
                if (start < end) {
                    addStyle(
                        SpanStyle(color = Color(it.rgb).copy(alpha = 1f)),
                        start = start,
                        end = end,
                    )
                }
            }
        codeHighlights.getHighlights()
            .filterIsInstance<BoldHighlight>()
            .forEach {
                val start = it.location.start.coerceIn(0, text.length)
                val end = it.location.end.coerceIn(start, text.length)
                if (start < end) {
                    addStyle(
                        SpanStyle(fontWeight = FontWeight.Bold),
                        start = start,
                        end = end,
                    )
                }
            }
    }
}

private const val SYNTAX_HIGHLIGHT_MAX_CHARS = 250_000
