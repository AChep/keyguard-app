package com.artemchep.keyguard.feature.attachmentpreview

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.WrapText
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.LocalPlatformContext
import coil3.compose.SubcomposeAsyncImage
import coil3.compose.SubcomposeAsyncImageContent
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.AttachmentPreviewLimits
import com.artemchep.keyguard.common.model.fold
import com.artemchep.keyguard.feature.attachmentpreview.minimap.AttachmentPreviewCodeMinimap
import com.artemchep.keyguard.feature.attachmentpreview.minimap.AttachmentPreviewMinimapMaxRowPitch
import com.artemchep.keyguard.feature.attachmentpreview.minimap.AttachmentPreviewMinimapMaxWidth
import com.artemchep.keyguard.feature.attachmentpreview.minimap.AttachmentPreviewMinimapMinWidth
import com.artemchep.keyguard.feature.attachmentpreview.minimap.AttachmentPreviewMinimapVisibleMinWidth
import com.artemchep.keyguard.feature.attachmentpreview.minimap.attachmentPreviewMinimapPanelHeightPx
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountBin
import com.artemchep.keyguard.feature.home.vault.component.VaultViewItem
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.DefaultProgressBar
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.MutableOverlayScope
import com.artemchep.keyguard.ui.Placeholder
import com.artemchep.keyguard.ui.markdown.MarkdownText
import com.artemchep.keyguard.ui.scaffoldContentWindowInsets
import com.artemchep.keyguard.ui.surface.LocalSurfaceColor
import com.artemchep.keyguard.ui.tabs.SegmentedButtonGroup
import com.artemchep.keyguard.ui.tabs.TabItem
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.util.HorizontalDivider
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.collections.immutable.persistentListOf
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.max

@Composable
fun AttachmentPreviewScreen(
    args: AttachmentPreviewRoute.Args,
) {
    val loadableState = produceAttachmentPreviewState(args = args)
    AttachmentPreviewScaffold(
        fileName = args.fileName,
        loadableState = loadableState,
    )
}

@Composable
private fun rememberAttachmentPreviewTextMode(
    entryKey: String,
    content: AttachmentPreviewContent?,
): Pair<AttachmentPreviewTextMode, (AttachmentPreviewTextMode) -> Unit> {
    var textModeKey by rememberSaveable(entryKey) {
        mutableStateOf(AttachmentPreviewTextMode.Rendered.key)
    }
    // Reset to Preview whenever navigating to a different content item (for
    // example between archive entries) so a Source tab choice on one file cannot
    // open another PEM entry directly onto raw private-key text.
    var lastContent by remember { mutableStateOf<AttachmentPreviewContent?>(null) }
    if (content != null) {
        if (lastContent != null && content !== lastContent) {
            textModeKey = AttachmentPreviewTextMode.Rendered.key
        }
        lastContent = content
    }
    val textMode = remember(textModeKey) {
        AttachmentPreviewTextMode.entries
            .firstOrNull { it.key == textModeKey }
            ?: AttachmentPreviewTextMode.Source
    }
    return textMode to { textModeKey = it.key }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AttachmentPreviewScaffold(
    fileName: String,
    loadableState: Loadable<AttachmentPreviewState>,
) {
    val ready = (loadableState as? Loadable.Ok)?.value
    val activeEntryKey = ready?.fileName ?: fileName
    var wrapLines by rememberSaveable(activeEntryKey) {
        mutableStateOf(false)
    }
    val (textMode, setTextMode) = rememberAttachmentPreviewTextMode(
        entryKey = activeEntryKey,
        content = ready?.content,
    )

    // Archive paths and navigation state belong only to this in-memory preview.
    val archiveScroll = remember { mutableMapOf<String, LazyListState>() }
    val jsonPreview = (ready?.content as? AttachmentPreviewContent.Json)?.preview
    val jsonState = rememberAttachmentPreviewJsonViewState(jsonPreview)
    if (ready != null) AttachmentArchiveEffects(ready)
    Scaffold(
        topBar = {
            LargeToolbar(
                title = {
                    Text(
                        text = loadableState.fold(
                            ifLoading = { fileName },
                            ifOk = { it.fileName },
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    val onBack = ready?.onNavigateBack
                    if (onBack != null) {
                        IconButton(
                            onClick = onBack,
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = stringResource(Res.string.attachment_archive_back),
                            )
                        }
                    } else {
                        NavigationIcon()
                    }
                },
                actions = {
                    if (ready != null) {
                        AttachmentPreviewToolbarActions(
                            state = ready,
                            jsonState = jsonState,
                            textMode = textMode,
                            wrapLines = wrapLines,
                            onWrapLinesChange = { wrapLines = it },
                        )
                    }
                },
            )
        },
        contentWindowInsets = scaffoldContentWindowInsets,
    ) { contentPadding ->
        Box {
            loadableState.fold(
                ifLoading = {
                    AttachmentPreviewLoading(
                        contentPadding = contentPadding,
                    )
                },
                ifOk = { state ->
                    when (val content = state.content) {
                        is AttachmentPreviewContent.Archive -> AttachmentArchiveContent(
                            content = content,
                            busy = state.busy,
                            padding = contentPadding,
                            listState = archiveScroll.getOrPut(content.path) { LazyListState() },
                        )

                        is AttachmentPreviewContent.Image -> AttachmentPreviewImage(
                            bytes = content.bytes,
                            fileName = state.fileName,
                            contentPadding = contentPadding,
                        )

                        is AttachmentPreviewContent.Text -> AttachmentPreviewText(
                            content = content,
                            wrapLines = wrapLines,
                            contentPadding = contentPadding,
                        )

                        is AttachmentPreviewContent.Json -> AttachmentPreviewJsonContent(
                            content = content,
                            state = requireNotNull(jsonState),
                            wrapLines = wrapLines,
                            contentPadding = contentPadding,
                        )

                        is AttachmentPreviewContent.Markdown -> AttachmentPreviewMarkdown(
                            content = content,
                            textMode = textMode,
                            onTextModeChange = setTextMode,
                            wrapLines = wrapLines,
                            contentPadding = contentPadding,
                        )

                        is AttachmentPreviewContent.Table -> AttachmentPreviewTableContent(
                            content = content,
                            textMode = textMode,
                            onTextModeChange = setTextMode,
                            wrapLines = wrapLines,
                            contentPadding = contentPadding,
                        )

                        is AttachmentPreviewContent.Details -> AttachmentPreviewDetailsContent(
                            content = content,
                            textMode = textMode,
                            onTextModeChange = setTextMode,
                            wrapLines = wrapLines,
                            contentPadding = contentPadding,
                        )

                        is AttachmentPreviewContent.Error -> AttachmentPreviewErrorPane(
                            message = content.type.message(),
                            contentPadding = contentPadding,
                        )
                    }
                },
            )

            val contentPaddingState = rememberUpdatedState(contentPadding)
            val overlayScope = remember(contentPaddingState) {
                MutableOverlayScope(
                    contentPadding = contentPaddingState,
                )
            }
            overlayScope.DefaultProgressBar(
                visible = ready?.busy == true,
            )
        }
    }
}

@Composable
private fun AttachmentPreviewToolbarActions(
    state: AttachmentPreviewState,
    jsonState: AttachmentPreviewJsonViewState?,
    textMode: AttachmentPreviewTextMode,
    wrapLines: Boolean,
    onWrapLinesChange: (Boolean) -> Unit,
) {
    state.onSave?.let { onSave ->
        IconButton(onClick = onSave, enabled = !state.busy) {
            Icon(
                imageVector = Icons.Outlined.SaveAlt,
                contentDescription = stringResource(Res.string.attachment_archive_save),
            )
        }
    }
    val showSourceActions = state.content !is AttachmentPreviewContent.Pem ||
        textMode == AttachmentPreviewTextMode.Source
    state.content.onCopy?.takeIf { showSourceActions }?.let { onCopy ->
        IconButton(onClick = onCopy) {
            Icon(
                imageVector = Icons.Outlined.ContentCopy,
                contentDescription = stringResource(Res.string.copy_all),
            )
        }
        val showWrapLines = state.content !is AttachmentPreviewContent.Json ||
            jsonState?.mode == AttachmentPreviewJsonMode.Source
        if (showWrapLines) {
            IconToggleButton(checked = wrapLines, onCheckedChange = onWrapLinesChange) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.WrapText,
                    contentDescription = stringResource(Res.string.attachment_preview_action_wrap_lines),
                    tint = if (wrapLines) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                )
            }
        }
    }
}

@Composable
internal fun AttachmentPreviewJsonSource(
    code: AttachmentPreviewCode,
    state: AttachmentPreviewJsonViewState,
    wrapLines: Boolean,
    modifier: Modifier = Modifier,
) {
    AttachmentPreviewCodeViewer(
        modifier = modifier,
        code = code,
        wrapLines = wrapLines,
        verticalScrollState = state.sourceScrollState,
        horizontalScrollState = state.sourceHorizontalScrollState,
    )
}

@Composable
private fun AttachmentPreviewLoading(
    contentPadding: PaddingValues,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator()
    }
}

@Composable
private fun AttachmentPreviewImage(
    bytes: ByteArray,
    fileName: String,
    contentPadding: PaddingValues,
) {
    val context = LocalPlatformContext.current
    val model = remember(context, bytes) {
        ImageRequest.Builder(context)
            .data(bytes)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.DISABLED)
            .networkCachePolicy(CachePolicy.DISABLED)
            .build()
    }

    var scale by remember(bytes) { mutableFloatStateOf(1f) }
    var offset by remember(bytes) { mutableStateOf(Offset.Zero) }
    var viewportSize by remember(bytes) { mutableStateOf(Size.Zero) }
    var imageSize by remember(bytes) { mutableStateOf(Size.Zero) }

    LaunchedEffect(scale, viewportSize, imageSize) {
        val clampedOffset = clampAttachmentPreviewImageOffset(
            offset = offset,
            viewportSize = viewportSize,
            imageSize = imageSize,
            scale = scale,
        )
        if (offset != clampedOffset) {
            offset = clampedOffset
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .clipToBounds()
            .onSizeChanged {
                viewportSize = Size(
                    width = it.width.toFloat(),
                    height = it.height.toFloat(),
                )
            }
            .pointerInput(bytes, viewportSize, imageSize) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val newScale = (scale * zoom).coerceIn(1f, 5f)
                    scale = newScale
                    val newOffset = if (newScale == 1f) {
                        Offset.Zero
                    } else {
                        offset + pan
                    }
                    offset = clampAttachmentPreviewImageOffset(
                        offset = newOffset,
                        viewportSize = viewportSize,
                        imageSize = imageSize,
                        scale = newScale,
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        SubcomposeAsyncImage(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
            model = model,
            contentDescription = fileName,
            contentScale = ContentScale.Fit,
            onSuccess = { state ->
                val image = state.result.image
                imageSize = if (image.width > 0 && image.height > 0) {
                    Size(
                        width = image.width.toFloat(),
                        height = image.height.toFloat(),
                    )
                } else {
                    Size.Zero
                }
            },
            loading = {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            },
            success = {
                SubcomposeAsyncImageContent()
            },
            error = {
                AttachmentPreviewErrorPane(
                    message = stringResource(Res.string.attachment_preview_error_image_decode),
                    contentPadding = PaddingValues(),
                )
            },
        )
    }
}

internal fun clampAttachmentPreviewImageOffset(
    offset: Offset,
    viewportSize: Size,
    imageSize: Size,
    scale: Float,
): Offset {
    if (scale <= 1f) {
        return Offset.Zero
    }

    val bounds = attachmentPreviewImageOffsetBounds(
        viewportSize = viewportSize,
        imageSize = imageSize,
        scale = scale,
    )
    return Offset(
        x = offset.x.coerceInBounds(bounds.x),
        y = offset.y.coerceInBounds(bounds.y),
    )
}

internal fun attachmentPreviewImageOffsetBounds(
    viewportSize: Size,
    imageSize: Size,
    scale: Float,
): Offset {
    if (!viewportSize.isUsable() || !imageSize.isUsable()) {
        return Offset.Zero
    }

    val fittedSize = attachmentPreviewImageFittedSize(
        viewportSize = viewportSize,
        imageSize = imageSize,
    )
    return Offset(
        x = max(0f, (fittedSize.width * scale - viewportSize.width) / 2f),
        y = max(0f, (fittedSize.height * scale - viewportSize.height) / 2f),
    )
}

internal fun attachmentPreviewImageFittedSize(
    viewportSize: Size,
    imageSize: Size,
): Size {
    if (!viewportSize.isUsable() || !imageSize.isUsable()) {
        return Size.Zero
    }

    val scaleFactor = ContentScale.Fit.computeScaleFactor(
        srcSize = imageSize,
        dstSize = viewportSize,
    )
    return Size(
        width = imageSize.width * scaleFactor.scaleX,
        height = imageSize.height * scaleFactor.scaleY,
    )
}

private fun Size.isUsable(): Boolean =
    isSpecified && width > 0f && height > 0f

private fun Float.coerceInBounds(bound: Float): Float =
    if (bound <= 0f) {
        0f
    } else {
        coerceIn(-bound, bound)
    }

@Composable
private fun AttachmentPreviewText(
    content: AttachmentPreviewContent.Text,
    wrapLines: Boolean,
    contentPadding: PaddingValues,
) {
    AttachmentPreviewCodeViewer(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
        code = content.code,
        wrapLines = wrapLines,
    )
}

@Composable
private fun AttachmentPreviewTextModeTabs(
    textMode: AttachmentPreviewTextMode,
    onTextModeChange: (AttachmentPreviewTextMode) -> Unit,
) {
    val textModeState = rememberUpdatedState(textMode)
    SegmentedButtonGroup(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = Dimens.contentPadding,
                vertical = 8.dp,
            ),
        tabState = textModeState,
        tabs = AttachmentPreviewTextMode.entriesList,
        onClick = onTextModeChange,
        weight = 1f,
    )
}

@Composable
private fun AttachmentPreviewMarkdown(
    content: AttachmentPreviewContent.Markdown,
    textMode: AttachmentPreviewTextMode,
    onTextModeChange: (AttachmentPreviewTextMode) -> Unit,
    wrapLines: Boolean,
    contentPadding: PaddingValues,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        AttachmentPreviewTextModeTabs(
            textMode = textMode,
            onTextModeChange = onTextModeChange,
        )

        when (textMode) {
            AttachmentPreviewTextMode.Source -> AttachmentPreviewCodeViewer(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                code = content.code,
                wrapLines = wrapLines,
            )

            AttachmentPreviewTextMode.Rendered -> AttachmentPreviewMarkdownText(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                text = content.text,
            )
        }
    }
}

@Composable
private fun AttachmentPreviewMarkdownText(
    text: String,
    modifier: Modifier = Modifier,
) {
    val verticalScrollState = rememberScrollState()
    SelectionContainer {
        Box(
            modifier = modifier
                .verticalScroll(verticalScrollState),
        ) {
            MarkdownText(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                markdown = text,
            )
        }
    }
}

@Composable
private fun AttachmentPreviewTableContent(
    content: AttachmentPreviewContent.Table,
    textMode: AttachmentPreviewTextMode,
    onTextModeChange: (AttachmentPreviewTextMode) -> Unit,
    wrapLines: Boolean,
    contentPadding: PaddingValues,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        AttachmentPreviewTextModeTabs(
            textMode = textMode,
            onTextModeChange = onTextModeChange,
        )

        when (textMode) {
            AttachmentPreviewTextMode.Source -> AttachmentPreviewCodeViewer(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                code = content.code,
                wrapLines = wrapLines,
            )

            AttachmentPreviewTextMode.Rendered -> AttachmentPreviewTableViewer(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                table = content.table,
                wrapLines = wrapLines,
            )
        }
    }
}

@Composable
private fun AttachmentPreviewDetailsContent(
    content: AttachmentPreviewContent.Details,
    textMode: AttachmentPreviewTextMode,
    onTextModeChange: (AttachmentPreviewTextMode) -> Unit,
    wrapLines: Boolean,
    contentPadding: PaddingValues,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        val source = content.source
        if (source != null) {
            AttachmentPreviewTextModeTabs(
                textMode = textMode,
                onTextModeChange = onTextModeChange,
            )
        }

        if (source != null && textMode == AttachmentPreviewTextMode.Source) {
            AttachmentPreviewCodeViewer(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                code = source,
                wrapLines = wrapLines,
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                items(
                    items = content.items,
                    key = { item -> item.id },
                ) { item ->
                    VaultViewItem(
                        item = item,
                    )
                }
            }
        }
    }
}

@Composable
private fun AttachmentPreviewTableViewer(
    table: AttachmentPreviewTable,
    wrapLines: Boolean,
    modifier: Modifier = Modifier,
) {
    val horizontalScrollState = rememberScrollState()
    val rowCount = table.rows.size - 1
    val gutterWidth = remember(rowCount) {
        attachmentPreviewGutterWidth(rowCount)
    }
    val cellStyle = MaterialTheme.typography.bodyMedium.copy(
        fontFamily = FontFamily.Monospace,
    )
    val headerStyle = cellStyle.copy(
        fontWeight = FontWeight.Bold,
    )
    val columnWidths = rememberAttachmentPreviewTableColumnWidths(
        columnLengths = table.columnLengths,
        style = headerStyle,
    )

    SelectionContainer {
        LazyColumn(
            modifier = modifier
                .fillMaxSize(),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            stickyHeader(
                key = "header",
            ) {
                AttachmentPreviewTableHeader {
                    AttachmentPreviewTableRow(
                        rowNumber = null,
                        cells = table.rows.first(),
                        columnWidths = columnWidths,
                        gutterWidth = gutterWidth,
                        horizontalScrollState = horizontalScrollState,
                        wrapLines = wrapLines,
                        style = headerStyle,
                    )
                }
            }
            items(
                count = rowCount,
                key = { it },
            ) { index ->
                if (index > 0) {
                    HorizontalDivider()
                }
                AttachmentPreviewTableRow(
                    rowNumber = index + 1,
                    cells = table.rows[index + 1],
                    columnWidths = columnWidths,
                    gutterWidth = gutterWidth,
                    horizontalScrollState = horizontalScrollState,
                    wrapLines = wrapLines,
                    style = cellStyle,
                )
            }
        }
    }
}

/** The sticky header is opaque, so rows scroll under it. */
@Composable
private fun AttachmentPreviewTableHeader(
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .background(LocalSurfaceColor.current),
    ) {
        content()
        HorizontalDivider()
    }
}

/**
 * Sizes each column to its longest cell, within the min and max widths. Pass
 * the bold header style: it has the widest glyphs.
 */
@Composable
private fun rememberAttachmentPreviewTableColumnWidths(
    columnLengths: List<Int>,
    style: TextStyle,
): List<Dp> {
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(columnLengths, style, textMeasurer, density) {
        // Monospace glyphs share one width, so one measurement sizes every column.
        val sample = "0".repeat(TABLE_COLUMN_MAX_CHARS)
        val charWidthPx = textMeasurer.measure(sample, style).size.width.toFloat() / sample.length
        columnLengths.map { length ->
            val chars = length.coerceIn(TABLE_COLUMN_MIN_CHARS, TABLE_COLUMN_MAX_CHARS)
            with(density) { (charWidthPx * chars).toDp() } + AttachmentPreviewTableCellPadding * 2
        }
    }
}

@Composable
private fun AttachmentPreviewTableRow(
    rowNumber: Int?,
    cells: List<String>,
    columnWidths: List<Dp>,
    gutterWidth: Dp,
    horizontalScrollState: ScrollState,
    wrapLines: Boolean,
    style: TextStyle,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth(),
    ) {
        DisableSelection {
            Text(
                modifier = Modifier
                    .width(gutterWidth)
                    .padding(
                        horizontal = 8.dp,
                        vertical = AttachmentPreviewTableCellVerticalPadding,
                    ),
                text = rowNumber?.toString().orEmpty(),
                textAlign = TextAlign.End,
                color = LocalContentColor.current
                    .combineAlpha(MediumEmphasisAlpha),
                style = style,
            )
        }
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(horizontalScrollState)
                .padding(end = 16.dp),
        ) {
            columnWidths.forEachIndexed { index, width ->
                Text(
                    modifier = Modifier
                        .width(width)
                        .padding(
                            horizontal = AttachmentPreviewTableCellPadding,
                            vertical = AttachmentPreviewTableCellVerticalPadding,
                        ),
                    text = cells.getOrElse(index) { "" },
                    softWrap = wrapLines,
                    maxLines = if (wrapLines) Int.MAX_VALUE else 1,
                    overflow = TextOverflow.Ellipsis,
                    style = style,
                )
            }
        }
    }
}

private val AttachmentPreviewTableCellPadding = 8.dp

private val AttachmentPreviewTableCellVerticalPadding = 6.dp

private const val TABLE_COLUMN_MIN_CHARS = 3

private const val TABLE_COLUMN_MAX_CHARS = 40

private val AttachmentPreviewGutterDigitWidth = 10.dp

private val AttachmentPreviewGutterPadding = 24.dp

private fun attachmentPreviewGutterWidth(
    count: Int,
): Dp {
    val digits = count.toString().length
    return AttachmentPreviewGutterDigitWidth * digits + AttachmentPreviewGutterPadding
}

@Composable
private fun AttachmentPreviewCodeViewer(
    code: AttachmentPreviewCode,
    wrapLines: Boolean,
    modifier: Modifier = Modifier,
    horizontalScrollState: ScrollState = rememberScrollState(),
    verticalScrollState: LazyListState = rememberLazyListState(),
) {
    val lineIndex = code.lineIndex
    val gutterWidth = remember(lineIndex.size) {
        attachmentPreviewGutterWidth(lineIndex.size)
    }
    val codeStyle = MaterialTheme.typography.bodyMedium.copy(
        fontFamily = FontFamily.Monospace,
    )
    val lineNumberColor = LocalContentColor.current
        .combineAlpha(MediumEmphasisAlpha)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds(),
    ) {
        val density = LocalDensity.current

        val showMinimap = maxWidth >= AttachmentPreviewMinimapVisibleMinWidth &&
                lineIndex.size > 1
        val minimapWidth = if (showMinimap) {
            val w = maxWidth / 8
            w.coerceIn(AttachmentPreviewMinimapMinWidth..AttachmentPreviewMinimapMaxWidth)
        } else 0.dp
        val minimapHeight = remember(
            density,
            lineIndex.size,
            maxHeight,
        ) {
            with(density) {
                attachmentPreviewMinimapPanelHeightPx(
                    fullHeightPx = maxHeight.toPx(),
                    lineCount = lineIndex.size,
                    maxRowPitchPx = AttachmentPreviewMinimapMaxRowPitch.toPx(),
                ).toDp()
            }
        }

        val hazeState = rememberHazeState()
        SelectionContainer {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(state = hazeState),
                state = verticalScrollState,
                contentPadding = PaddingValues(vertical = 16.dp),
            ) {
                items(
                    count = lineIndex.size,
                    key = { it },
                ) { index ->
                    AttachmentPreviewCodeLine(
                        lineNumber = index + 1,
                        line = lineIndex.lineAt(code.annotatedString, index),
                        gutterWidth = gutterWidth,
                        minimapWidth = minimapWidth,
                        horizontalScrollState = horizontalScrollState,
                        wrapLines = wrapLines,
                        lineNumberColor = lineNumberColor,
                        codeStyle = codeStyle,
                    )
                }
            }
        }

        if (showMinimap && minimapHeight > 0.dp) {
            val containerColor = LocalSurfaceColor.current
            // Haze compares blur styles by identity, so keep one per color.
            val minimapBlurStyle = remember(containerColor) {
                HazeBlurStyle {
                    blurRadius(24.dp)
                    backgroundColor(containerColor)
                }
            }
            AttachmentPreviewCodeMinimap(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .width(minimapWidth)
                    .hazeBlur(
                        input = HazeInput.Sources(hazeState),
                        style = minimapBlurStyle,
                    )
                    .height(minimapHeight)
                    .padding(vertical = 8.dp),
                lineIndex = lineIndex,
                listState = verticalScrollState,
            )
        }
    }
}

@Composable
private fun AttachmentPreviewCodeLine(
    lineNumber: Int,
    line: AnnotatedString,
    gutterWidth: Dp,
    minimapWidth: Dp,
    horizontalScrollState: ScrollState,
    wrapLines: Boolean,
    lineNumberColor: Color,
    codeStyle: TextStyle,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth(),
    ) {
        DisableSelection {
            Text(
                modifier = Modifier
                    .width(gutterWidth)
                    .padding(horizontal = 8.dp),
                text = lineNumber.toString(),
                textAlign = TextAlign.End,
                color = lineNumberColor,
                style = codeStyle,
            )
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .then(
                    if (wrapLines) {
                        Modifier
                    } else {
                        Modifier.horizontalScroll(horizontalScrollState)
                    },
                ),
        ) {
            Text(
                modifier = Modifier
                    .padding(end = 16.dp + minimapWidth),
                text = line,
                softWrap = wrapLines,
                style = codeStyle,
            )
        }
    }
}

private enum class AttachmentPreviewTextMode(
    override val key: String,
    override val title: TextHolder,
) : TabItem {
    Source(
        key = "source",
        title = Res.string.attachment_preview_action_source.wrap(),
    ),
    Rendered(
        key = "rendered",
        title = Res.string.attachment_preview_action_rendered_preview.wrap(),
    ),
    ;

    companion object {
        val entriesList = persistentListOf(
            Source,
            Rendered,
        )
    }
}

@Composable
private fun AttachmentPreviewErrorPane(
    message: String,
    contentPadding: PaddingValues,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Placeholder(
            icon = Icons.Outlined.ErrorOutline,
            title = message,
        )
    }
}

@Composable
fun AttachmentPreviewError.message(): String {
    val text = text()
    return stringResource(text.res, *text.args)
}

suspend fun TranslatorScope.translate(error: AttachmentPreviewError): String {
    val text = error.text()
    return translate(text.res, *text.args)
}

private class AttachmentPreviewErrorText(
    val res: StringResource,
    vararg val args: Any,
)

@Suppress("CyclomaticComplexMethod") // One branch per error.
private fun AttachmentPreviewError.text(): AttachmentPreviewErrorText = when (this) {
    AttachmentPreviewError.UnsupportedFileType ->
        AttachmentPreviewErrorText(Res.string.attachment_preview_error_unsupported_file)

    AttachmentPreviewError.UnsupportedPlatform ->
        AttachmentPreviewErrorText(Res.string.attachment_preview_error_unsupported_platform)

    AttachmentPreviewError.TooLarge ->
        AttachmentPreviewErrorText(
            Res.string.attachment_preview_error_size_limit,
            humanReadableByteCountBin(AttachmentPreviewLimits.MAX_ENCRYPTED_BYTES),
        )

    AttachmentPreviewError.Network ->
        AttachmentPreviewErrorText(Res.string.attachment_preview_error_network)

    AttachmentPreviewError.Decryption ->
        AttachmentPreviewErrorText(Res.string.attachment_preview_error_decryption)

    AttachmentPreviewError.TextDecode ->
        AttachmentPreviewErrorText(Res.string.attachment_preview_error_text_decode)

    AttachmentPreviewError.GpgKey ->
        AttachmentPreviewErrorText(Res.string.attachment_preview_error_gpg_key)

    AttachmentPreviewError.GzipInvalid ->
        AttachmentPreviewErrorText(Res.string.attachment_preview_error_gzip_invalid)

    AttachmentPreviewError.GzipTooLarge ->
        AttachmentPreviewErrorText(
            Res.string.attachment_preview_error_gzip_size_limit,
            humanReadableByteCountBin(AttachmentPreviewLimits.MAX_ENTRY_PREVIEW_BYTES),
        )

    AttachmentPreviewError.ArchiveInvalid ->
        AttachmentPreviewErrorText(Res.string.attachment_archive_error_invalid)

    AttachmentPreviewError.ArchiveUnsupported ->
        AttachmentPreviewErrorText(Res.string.attachment_archive_error_unsupported)

    AttachmentPreviewError.ArchivePassword ->
        AttachmentPreviewErrorText(Res.string.attachment_archive_error_password)

    AttachmentPreviewError.ArchiveTooManyEntries ->
        AttachmentPreviewErrorText(Res.string.attachment_archive_error_entries)

    AttachmentPreviewError.ArchiveExportTooLarge ->
        AttachmentPreviewErrorText(
            Res.string.attachment_archive_error_export_size,
            humanReadableByteCountBin(AttachmentPreviewLimits.MAX_ENTRY_EXPORT_BYTES),
        )

    AttachmentPreviewError.ArchiveExportFailed ->
        AttachmentPreviewErrorText(Res.string.attachment_archive_error_export)

    AttachmentPreviewError.Unknown ->
        AttachmentPreviewErrorText(Res.string.error_failed_unknown)
}
